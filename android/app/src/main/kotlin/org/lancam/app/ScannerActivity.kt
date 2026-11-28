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
import android.os.Looper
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
 * - Y 平面 → [YuvLuminanceSampler]（正确处理 rowStride/pixelStride）→ ZXing QRCodeReader；
 * - 解码节流（200ms 一次）；
 * - 识别成功：解析 lancam://pair → setResult(dataUri) 返回。
 *
 * 崩溃防护要点（v1.0 鲁棒性加固）：
 * - Handler 用 Looper.getMainLooper()（Context.mainLooper 在字段初始化器里是 NPE 陷阱）；
 * - 相机线程/Handler 延迟到 onCreate 创建，onDestroy 退出；
 * - openCamera 捕获 CameraAccessException/IllegalArgument/Security（相机被占用/禁用不再闪退）；
 * - Surface 回调全部判空，防止 onPause 已关相机后的竞态。
 */
class ScannerActivity : Activity() {

    private lateinit var textureView: TextureView
    private lateinit var hintText: TextView

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private val main = Handler(Looper.getMainLooper())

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
        cameraThread = HandlerThread("lancam-scanner").apply { start() }
        cameraHandler = Handler(cameraThread!!.looper)
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing || isDestroyed) return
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
        closeCamera()
        cameraThread?.quitSafely()
        cameraThread = null
        cameraHandler = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (isFinishing || isDestroyed) return
        if (requestCode == REQ_PERM && grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            openCamera()
        } else {
            Toast.makeText(this, "需要相机权限才能扫码", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    // ───────────────────────── 相机 ─────────────────────────

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        val handler = cameraHandler ?: return
        val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager

        val cameraId = try {
            manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull()
        } catch (_: Exception) {
            null
        }
        if (cameraId == null) {
            Toast.makeText(this, "无可用相机", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val analyzeSize = try {
            val map = manager.getCameraCharacteristics(cameraId)
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray()
            // 分析流选中小尺寸（省 CPU），预览流用 TextureView Surface
            sizes.filter { it.width <= 1280 }.maxByOrNull { it.width * it.height } ?: Size(640, 480)
        } catch (_: Exception) {
            Size(640, 480)
        }

        val reader = ImageReader.newInstance(analyzeSize.width, analyzeSize.height, ImageFormat.YUV_420_888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            // 节流：200ms 一次解码
            val now = System.currentTimeMillis()
            if (now - lastDecodeMs < 200) {
                r.acquireLatestImage()?.close()
                return@setOnImageAvailableListener
            }
            lastDecodeMs = now
            val image = r.acquireLatestImage()
            if (image != null) {
                try {
                    decodeFrame(image)
                } catch (_: Exception) {
                    // 单帧解码失败不致命：关帧继续
                } finally {
                    image.close()
                }
            }
        }, handler)

        val surfaces = mutableListOf<Surface>()
        if (textureView.isAvailable) {
            surfaces.add(Surface(textureView.surfaceTexture))
        }
        surfaces.add(reader.surface)

        try {
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (isFinishing || isDestroyed) {
                        device.close()
                        return
                    }
                    cameraDevice = device
                    createSession(device, surfaces, analyzeSize)
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    if (device === cameraDevice) cameraDevice = null
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    Toast.makeText(this@ScannerActivity, "相机错误（$error）", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }, handler)
        } catch (e: SecurityException) {
            toastAndFinish("相机权限缺失")
            return
        } catch (e: android.hardware.camera2.CameraAccessException) {
            // 相机被占用（如正在预览/推流）、被策略禁用、达到上限——给可操作的提示而不是闪退
            toastAndFinish(
                when (e.reason) {
                    android.hardware.camera2.CameraAccessException.MAX_CAMERAS_IN_USE ->
                        "相机被占用：若正在预览/推流，请先停止后再扫码"
                    android.hardware.camera2.CameraAccessException.CAMERA_DISABLED ->
                        "相机被系统策略禁用"
                    else -> "相机不可用（${e.reason}）"
                },
            )
            return
        } catch (e: IllegalArgumentException) {
            toastAndFinish("相机已断开，请重试")
            return
        } catch (e: Exception) {
            toastAndFinish("相机启动失败：${e.javaClass.simpleName}")
            return
        }

        if (!textureView.isAvailable) {
            textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    // 预览面就绪：重开会话补上预览 Surface（ onPause 竞态下 reader/device 可能已释放）
                    val device = cameraDevice ?: return
                    val imgReader = imageReader ?: return
                    val handler2 = cameraHandler ?: return
                    closeSessionOnly()
                    if (!isFinishing && !isDestroyed) {
                        createSession(device, listOf(Surface(st), imgReader.surface), analyzeSize, handler2)
                    }
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }
    }

    private fun createSession(device: CameraDevice, surfaces: List<Surface>, analyzeSize: Size, handler: Handler? = cameraHandler) {
        val h = handler ?: return
        try {
            device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (isFinishing || isDestroyed || device !== cameraDevice) {
                        try { session.close() } catch (_: Exception) {}
                        return
                    }
                    captureSession = session
                    try {
                        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                        surfaces.forEach { builder.addTarget(it) }
                        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                        session.setRepeatingRequest(builder.build(), null, h)
                    } catch (_: Exception) {
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    Toast.makeText(this@ScannerActivity, "会话配置失败", Toast.LENGTH_SHORT).show()
                }
            }, h)
        } catch (_: Exception) {
            // device 已关闭等竞态：由 onDisconnected/onError 或重进处理
        }
    }

    private fun toastAndFinish(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        finish()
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
     * YUV_420_888 → luminance：Y 平面逐行取样（stride 细节在 [YuvLuminanceSampler]，可单测），
     * 送 ZXing PlanarYUVLuminanceSource（横竖两向）解码。
     */
    private fun decodeFrame(image: android.media.Image) {
        val plane = image.planes[0] // Y 平面
        val width = image.width
        val height = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        val buffer = plane.buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        buffer.rewind()
        val data = YuvLuminanceSampler.sample(bytes, width, height, rowStride, pixelStride)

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
                        if (isFinishing || isDestroyed) return@post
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
