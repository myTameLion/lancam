package org.lancam.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 二维码扫描（纯 Camera2，零 AndroidX）：
 * - TextureView 预览 + ImageReader(YUV_420_888) 同流捕获；
 * - Y 平面 → luminance（正确处理 rowStride/pixelStride）→ ZXing QRCodeReader；
 * - 解码节流（200ms 一次）；
 * - 识别成功：解析 lancam://pair → setResult(dataUri) 返回。
 */
class ScannerActivity : Activity() {

    private lateinit var textureView: TextureView
    private lateinit var hintText: TextView

    private val cameraThread = HandlerThread("lancam-scanner").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val main = Handler(mainLooper)

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null

    /** 解码节流时间戳（ms） */
    private var lastDecodeMs = 0L
    private val finished = AtomicBoolean(false)

    private val zxingReader = QRCodeReader()
    private val zxingHints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)

    // ───────────────────────── 生命周期 ─────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_scanner)
        textureView = findViewById(R.id.texture_view)
        hintText = findViewById(R.id.scanner_hint)
    }

    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            openCamera()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_PERM)
        }
    }

    override fun onPause() {
        closeCamera()
        super.onPause()
    }

    override fun onDestroy() {
        cameraThread.quitSafely()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERM && grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            openCamera()
        } else {
            Toast.makeText(this, "需要相机权限", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    // ───────────────────────── 相机 ─────────────────────────

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        // 后摄
        val cameraId = manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_BACK
        } ?: manager.cameraIdList.firstOrNull() ?: run {
            Toast.makeText(this, "无可用相机", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val map = manager.getCameraCharacteristics(cameraId)
            .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return
        val sizes = map.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray()
        // 分析流选中小尺寸（省 CPU），预览流用 TextureView Surface
        val analyzeSize = sizes.filter { it.width <= 1280 }.maxByOrNull { it.width * it.height } ?: Size(640, 480)

        imageReader = ImageReader.newInstance(analyzeSize.width, analyzeSize.height, ImageFormat.YUV_420_888, 2).apply {
            setOnImageAvailableListener({ reader ->
                // 节流：200ms 一次解码
                val now = System.currentTimeMillis()
                if (now - lastDecodeMs < 200) {
                    reader.acquireLatestImage()?.close()
                    return@setOnImageAvailableListener
                }
                lastDecodeMs = now
                val image = reader.acquireLatestImage()
                if (image != null) {
                    try {
                        decodeFrame(image)
                    } finally {
                        image.close()
                    }
                }
            }, cameraHandler)
        }

        val surfaces = mutableListOf<Surface>()
        if (textureView.isAvailable) {
            surfaces.add(Surface(textureView.surfaceTexture))
        }
        surfaces.add(imageReader!!.surface)

        try {
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    cameraDevice = device
                    createSession(device, surfaces, analyzeSize)
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                }

                override fun onError(device: CameraDevice, error: Int) {
                    Toast.makeText(this@ScannerActivity, "相机错误（$error）", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }, cameraHandler)
        } catch (e: SecurityException) {
            Toast.makeText(this, "相机权限缺失", Toast.LENGTH_SHORT).show()
            finish()
        }

        if (!textureView.isAvailable) {
            textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    // 预览面就绪：重开会话补上预览 Surface
                    closeSessionOnly()
                    if (cameraDevice != null) createSession(cameraDevice!!, mutableListOf(Surface(st), imageReader!!.surface), analyzeSize)
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }
    }

    private fun createSession(device: CameraDevice, surfaces: List<Surface>, analyzeSize: Size) {
        device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                captureSession = session
                try {
                    val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                    surfaces.forEach { builder.addTarget(it) }
                    builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                    session.setRepeatingRequest(builder.build(), null, cameraHandler)
                } catch (_: Exception) {
                }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                Toast.makeText(this@ScannerActivity, "会话配置失败", Toast.LENGTH_SHORT).show()
            }
        }, cameraHandler)
    }

    private fun closeSessionOnly() {
        try {
            captureSession?.close()
        } catch (_: Exception) {
        }
        captureSession = null
    }

    private fun closeCamera() {
        closeSessionOnly()
        try {
            cameraDevice?.close()
        } catch (_: Exception) {
        }
        cameraDevice = null
        try {
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null
    }

    // ───────────────────────── YUV → ZXing ─────────────────────────

    /**
     * YUV_420_888 → luminance：
     * Y 平面逐行拷贝时按 rowStride 跳步、pixelStride 取样（不同机型 stride 与 width 不等），
     * 送 ZXing PlanarYUVLuminanceSource（竖屏旋转 90°）解码。
     */
    private fun decodeFrame(image: android.media.Image) {
        val plane = image.planes[0] // Y 平面
        val width = image.width
        val height = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        val buffer = plane.buffer
        val data = ByteArray(width * height)
        var pos = 0
        var rowStart = 0
        for (row in 0 until height) {
            if (rowStart + (width - 1) * pixelStride >= buffer.capacity()) break // 防御越界
            if (pixelStride == 1) {
                buffer.position(rowStart)
                buffer.get(data, pos, width)
            } else {
                for (col in 0 until width) {
                    data[pos + col] = buffer.get(rowStart + col * pixelStride)
                }
            }
            pos += width
            rowStart += rowStride
        }
        buffer.rewind()

        // 构建亮度源：先按传感器横向解码，失败再逆时针旋转 90°（竖屏持机）
        val source = PlanarYUVLuminanceSource(
            data, width, height,
            0, 0, width, height,
            false,
        )
        val rotated = if (source.isRotateSupported) source.rotateCounterClockwise() else null

        val candidates = listOfNotNull(BinaryBitmap(HybridBinarizer(source)), rotated?.let { BinaryBitmap(HybridBinarizer(it)) })
        try {
            for (bitmap in candidates) {
                val result = try {
                    zxingReader.decode(bitmap, zxingHints)
                } catch (_: Exception) {
                    zxingReader.reset()
                    continue
                }
                val text = result.text
                if (text.startsWith("lancam://pair") && finished.compareAndSet(false, true)) {
                    main.post {
                        val uri = Uri.parse(text)
                        val dataIntent = Intent().setData(uri)
                        setResult(RESULT_OK, dataIntent)
                        Toast.makeText(this, "已识别配对信息", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                }
                break
            }
        } finally {
            zxingReader.reset()
        }
    }

    companion object {
        private const val REQ_PERM = 200
    }
}
