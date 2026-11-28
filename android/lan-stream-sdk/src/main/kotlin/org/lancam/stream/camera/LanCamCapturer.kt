package org.lancam.stream.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Range
import android.view.Surface
import org.lancam.stream.LanCamError
import org.webrtc.CapturerObserver
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/**
 * 自研 Camera2 VideoCapturer（F-SDK-03）。
 *
 * 设计参照 libwebrtc Camera2Session 模式：
 * - SurfaceTextureHelper 的 OES 纹理作为相机输出 Surface，经 startListening(VideoSink)
 *   收到已包装好的 VideoFrame（rotation 经 setFrameRotation = sensorOrientation）喂给 CapturerObserver；
 * - 相机枚举/会话操作全部在单 HandlerThread，错误统一回调主线程 [onCameraError]；
 * - 后摄优先；输出尺寸选最接近目标档位（优先 16:9）的 SurfaceTexture 尺寸；
 * - 补光：FLASH_MODE_TORCH（仅后摄且有闪光灯）；
 * - 变焦：API≥33 用 CONTROL_ZOOM_RATIO，否则 SCALER_CROP_REGION 按 maxZoom 映射（1.0~10.0 夹紧）；
 * - switchCamera：关闭会话重开对面相机，observer/helper/listener 状态保持。
 */
class LanCamCapturer(
    context: Context,
    private val onCameraError: (LanCamError) -> Unit, // 主线程回调
) : VideoCapturer {

    // ───────────────────────── 基础设施 ─────────────────────────

    private val appContext = context.applicationContext
    private val cameraManager =
        appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val main = Handler(Looper.getMainLooper())

    /** 相机专用线程：所有 CameraManager/会话操作串行于此 */
    private val cameraThread = HandlerThread("lancam-camera2").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)

    // ───────────────────────── 状态 ─────────────────────────

    private var surfaceHelper: SurfaceTextureHelper? = null
    private var observer: CapturerObserver? = null
    private var disposed = false

    private var targetWidth = 1920
    private var targetHeight = 1080
    private var targetFps = 30

    /** 目标画面比例（D-017）：输出尺寸优先选该比例（容差内），避免选出"奇怪比例" */
    @Volatile
    var targetRatio: org.lancam.stream.AspectRatio = org.lancam.stream.AspectRatio.R16_9
        private set

    private var cameraId: String? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var repeatingRequest: CaptureRequest.Builder? = null

    // 相机静态能力（打开后从 characteristics 填充）
    private var sensorOrientation = 0
    private var maxZoom = 1.0f
    private var hasFlash = false
    private var activeArraySize: android.graphics.Rect? = null
    private var fpsRanges: List<Range<Int>> = emptyList()

    // 用户控制状态（会话重建后重新应用）
    private var torchOn = false
    private var zoomRatio = 1.0f

    /** 当前朝向（true=后摄优先策略的当前值） */
    @Volatile
    var facingBack: Boolean = true
        private set

    // 相机帧率统计（1Hz 由 StatsCollector 读取）
    private var frameCount = 0L
    private var fpsWindowStartNs = 0L
    private var cameraFps = 0.0

    // ───────────────────────── VideoCapturer 接口 ─────────────────────────

    override fun initialize(
        helper: SurfaceTextureHelper,
        applicationContext: Context,
        capturerObserver: CapturerObserver,
    ) {
        surfaceHelper = helper
        observer = capturerObserver
    }

    override fun isScreencast(): Boolean = false

    override fun startCapture(width: Int, height: Int, framerate: Int) {
        targetWidth = width
        targetHeight = height
        targetFps = framerate
        cameraHandler.post {
            openCameraAndSession(facingBack)
        }
    }

    /** 档位切换：尺寸变化时整会话重配，仅帧率变化时更新 repeating request */
    override fun changeCaptureFormat(width: Int, height: Int, framerate: Int) {
        if (width == targetWidth && height == targetHeight) {
            targetFps = framerate
            cameraHandler.post { applyCaptureParameters() }
        } else {
            targetWidth = width
            targetHeight = height
            targetFps = framerate
            cameraHandler.post {
                surfaceHelper?.stopListening()
                closeSessionAndDevice(silent = true)
                cameraHandler.postDelayed({ openCameraAndSession(facingBack) }, CAMERA_REOPEN_DELAY_MS)
            }
        }
    }

    /**
     * 停止捕获（同步语义，参照 webrtc：阻塞直至会话关闭）。
     * 相机线程自我 post+wait，避免竞态。
     */
    override fun stopCapture() {
        val latch = java.util.concurrent.CountDownLatch(1)
        cameraHandler.post {
            try {
                closeSessionAndDevice()
            } finally {
                latch.countDown()
            }
        }
        try {
            latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
        }
    }

    override fun dispose() {
        if (disposed) return
        disposed = true
        stopCapture()
        cameraThread.quitSafely()
        observer?.onCapturerStopped()
    }

    // ───────────────────────── 相机能力（供引擎/层级探测） ─────────────────────────

    /** 枚举全部相机（后摄优先排序）；在相机线程执行后返回 */
    fun enumerateCameras(): List<CameraDeviceInfo> {
        val latch = java.util.concurrent.CountDownLatch(1)
        val result = mutableListOf<CameraDeviceInfo>()
        cameraHandler.post {
            try {
                result.addAll(enumCamerasInternal())
            } finally {
                latch.countDown()
            }
        }
        try {
            latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
        }
        return result
    }

    /** 当前相机信息（未打开时返回 null） */
    fun currentCameraInfo(): CameraDeviceInfo? {
        val id = cameraId ?: return null
        return enumCamerasInternal().firstOrNull { it.id == id }
    }

    /** 选择输出尺寸：先按目标比例严格过滤（容差内），取面积最接近者；无比例匹配时按"面积差主导+比例差重罚"兜底，杜绝选出比例明显不符的尺寸 */
    private fun chooseOutputSize(sizes: List<CameraSize>, targetW: Int, targetH: Int, ratio: org.lancam.stream.AspectRatio): CameraSize {
        if (sizes.isEmpty()) return CameraSize(targetW, targetH)
        val targetArea = targetW * targetH
        val targetRatioValue = targetW.toDouble() / targetH
        val ratioTolerance = org.lancam.stream.tier.TierSelector.RATIO_TOLERANCE

        // 1) 比例严格匹配（如 16:9 → 1920×1080/3840×2160；4:3 → 1440×1080；1:1 → 1080×1080）
        sizes.filter {
            kotlin.math.abs(it.width.toDouble() / it.height - ratio.sw.toDouble() / ratio.sh) <= ratioTolerance
        }.minByOrNull { kotlin.math.abs(it.area - targetArea) }?.let { return it }

        // 2) 无该比例输出：退回旧策略，但比例差权重提高（0.5），显著偏离目标比例的尺寸基本不会被选中
        return sizes.minByOrNull { s ->
            val areaDiff = kotlin.math.abs(s.area - targetArea)
            val ratioDiff = kotlin.math.abs(s.width.toDouble() / s.height - targetRatioValue)
            areaDiff + (ratioDiff * targetArea * 0.5).toInt()
        } ?: sizes.first()
    }

    private fun enumCamerasInternal(): List<CameraDeviceInfo> {
        val list = mutableListOf<CameraDeviceInfo>()
        for (id in cameraManager.cameraIdList) {
            val chars = cameraManager.getCameraCharacteristics(id)
            val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: continue
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: continue
            val sizes = (map.getOutputSizes(SurfaceTexture::class.java) ?: emptyArray())
                .map { CameraSize(it.width, it.height) }
                .sortedByDescending { it.area }
            // 最大数字变焦：优先 CONTROL_ZOOM_RATIO_RANGE（API 30+），回退 SCALER_AVAILABLE_MAX_DIGITAL_ZOOM
            val maxZoomKey = if (Build.VERSION.SDK_INT >= 30) {
                chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.upper ?: 1.0f
            } else {
                chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1.0f
            }
            val flash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val sensor = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            list.add(
                CameraDeviceInfo(
                    id = id,
                    facing = facing,
                    sizes = sizes,
                    sensorOrientation = sensor,
                    maxZoom = maxOf(1.0f, maxZoomKey),
                    hasFlash = flash,
                )
            )
        }
        // 后摄优先：BACK < EXTERNAL < FRONT
        return list.sortedBy {
            when (it.facing) {
                CameraMetadata.LENS_FACING_BACK -> 0
                CameraMetadata.LENS_FACING_EXTERNAL -> 1
                else -> 2
            }
        }
    }

    // ───────────────────────── 控制：翻转/补光/变焦 ─────────────────────────

    /**
     * 切换前后相机：关闭当前会话后延迟重开对面相机。
     * observer/helper/listener 状态保持；[onSwitched] 主线程回调（false=无对面相机）。
     *
     * 竞态修复：CameraDevice.close() 是异步的，立即重开在多数机型触发
     * CameraAccessException(MAX_CAMERAS_IN_USE)——表现为"点翻转报错"。
     * 处理：停帧回调 + 静默关会话 + 延迟重开；残余占用由 openCameraAndSession 内重试兜底。
     */
    fun switchCamera(onSwitched: (Boolean) -> Unit) {
        cameraHandler.post {
            val targetFacingBack = !facingBack
            val target = enumCamerasInternal().firstOrNull {
                if (targetFacingBack) it.facing == CameraMetadata.LENS_FACING_BACK
                else it.facing == CameraMetadata.LENS_FACING_FRONT
            }
            if (target == null) {
                main.post { onSwitched(false) }
                return@post
            }
            surfaceHelper?.stopListening()
            closeSessionAndDevice(silent = true)
            facingBack = targetFacingBack
            cameraHandler.postDelayed({ openCameraAndSession(facingBack) }, CAMERA_REOPEN_DELAY_MS)
            main.post { onSwitched(true) }
        }
    }

    /** 切换画面比例（D-017）：输出尺寸选择随之变化，重开会话（延迟，规避关闭竞态） */
    fun setTargetRatio(ratio: org.lancam.stream.AspectRatio) {
        if (ratio == targetRatio) return
        targetRatio = ratio
        cameraHandler.post {
            surfaceHelper?.stopListening()
            closeSessionAndDevice(silent = true)
            cameraHandler.postDelayed({ openCameraAndSession(facingBack) }, CAMERA_REOPEN_DELAY_MS)
        }
    }

    /**
     * 补光（手电筒）。仅后摄且有闪光灯有效。
     * 返回能力判定（同步）；实际应用异步，失败经 onCameraError 上报。
     */
    fun setTorch(on: Boolean): Boolean {
        if (!hasFlash || !facingBack) return false
        torchOn = on
        cameraHandler.post { applyCaptureParameters() }
        return true
    }

    /**
     * 变焦，ratio 夹紧到 1.0~10.0 且不超过相机上限。
     * 返回能力判定（同步，始终 true——变焦人人都有）。
     */
    fun setZoom(ratio: Float): Boolean {
        val clamped = ratio.coerceIn(1.0f, 10.0f).coerceAtMost(maxZoom)
        zoomRatio = clamped
        cameraHandler.post { applyCaptureParameters() }
        return true
    }

    /** 当前相机帧率（1Hz 统计窗口） */
    fun currentFps(): Double = cameraFps

    // ───────────────────────── 内部：会话生命周期 ─────────────────────────

    @SuppressLint("MissingPermission") // 权限由宿主 App 保障，缺失走 SecurityException → 3002
    private fun openCameraAndSession(backFacing: Boolean, retryCount: Int = 0) {
        if (disposed) return
        try {
            val candidates = enumCamerasInternal()
            val info = candidates.firstOrNull {
                if (backFacing) it.facing == CameraMetadata.LENS_FACING_BACK
                else it.facing == CameraMetadata.LENS_FACING_FRONT
            } ?: candidates.firstOrNull()
            if (info == null) {
                reportError("设备无可用相机")
                return
            }

            val chars = cameraManager.getCameraCharacteristics(info.id)
            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            maxZoom = if (Build.VERSION.SDK_INT >= 30) {
                maxOf(1.0f, chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.upper ?: 1.0f)
            } else {
                maxOf(1.0f, chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1.0f)
            }
            hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            activeArraySize = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            fpsRanges = (chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?: emptyArray()).toList()

            val chosen = chooseOutputSize(info.sizes, targetWidth, targetHeight, targetRatio)
            cameraId = info.id

            val helper = surfaceHelper ?: run { reportError("SurfaceTextureHelper 未初始化"); return }
            helper.setTextureSize(chosen.width, chosen.height)
            // 旋转角取传感器方向（竖屏推流标准口径；横屏偏差记入待真机验证）
            helper.setFrameRotation(sensorOrientation)

            // 帧回调：helper 已包好 VideoFrame（含 rotation），这里做帧率统计后转交 observer（helper 线程）
            helper.startListening(VideoSink { frame: VideoFrame ->
                onFrameDelivered(frame)
            })

            val texture = helper.surfaceTexture
            texture.setDefaultBufferSize(chosen.width, chosen.height)
            val surface = Surface(texture)

            cameraManager.openCamera(
                info.id,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        cameraDevice = device
                        createSession(device, surface)
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        reportError("相机被系统断开（可能被其他 App 抢占）")
                        closeSessionAndDevice(device)
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        reportError("相机打开失败（CameraDevice error=$error）")
                        closeSessionAndDevice(device)
                    }
                },
                cameraHandler
            )
        } catch (e: SecurityException) {
            reportError("相机权限缺失：${e.message}")
        } catch (e: android.hardware.camera2.CameraAccessException) {
            // 相机被占用/禁用：占用态重试一次（关闭到释放存在驱动级延迟），仍失败才报错
            if (e.reason == android.hardware.camera2.CameraAccessException.MAX_CAMERAS_IN_USE && retryCount < 2) {
                cameraHandler.postDelayed({ openCameraAndSession(backFacing, retryCount + 1) }, CAMERA_REOPEN_DELAY_MS)
            } else {
                reportError("相机不可用（CameraAccessException reason=${e.reason}）")
            }
        } catch (e: Exception) {
            reportError("相机打开异常：${e.message}")
        }
    }

    private fun createSession(device: CameraDevice, surface: Surface) {
        try {
            device.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (disposed || cameraDevice !== device) {
                        session.close()
                        return
                    }
                    captureSession = session
                    startRepeating(session, surface)
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    reportError("相机会话配置失败")
                }
            }, cameraHandler)
        } catch (e: Exception) {
            reportError("创建相机会话失败：${e.message}")
        }
    }

    private fun startRepeating(session: CameraCaptureSession, surface: Surface) {
        try {
            val builder = cameraDevice?.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW) ?: return
            builder.addTarget(surface)
            applyControls(builder)
            // 自动曝光：CONTROL_MODE = AUTO（含 3A 联动）
            builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            chooseFpsRange()?.let { builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            repeatingRequest = builder
            session.setRepeatingRequest(builder.build(), null, cameraHandler)
            observer?.onCapturerStarted(true)
        } catch (e: Exception) {
            reportError("启动预览请求失败：${e.message}")
        }
    }

    /** 会话已在跑时，重新应用控制参数（补光/变焦/帧率变化） */
    private fun applyCaptureParameters() {
        val session = captureSession ?: return
        val builder = repeatingRequest ?: return
        applyControls(builder)
        chooseFpsRange()?.let { builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        try {
            session.setRepeatingRequest(builder.build(), null, cameraHandler)
        } catch (e: Exception) {
            reportError("更新预览参数失败：${e.message}")
        }
    }

    /** 应用补光与变焦到请求 */
    private fun applyControls(builder: CaptureRequest.Builder) {
        // 补光：仅后摄且有闪光灯
        if (facingBack && hasFlash) {
            builder.set(
                CaptureRequest.FLASH_MODE,
                if (torchOn) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF
            )
        }
        // 变焦
        val clamped = zoomRatio.coerceIn(1.0f, 10.0f).coerceAtMost(maxZoom)
        if (Build.VERSION.SDK_INT >= 33) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, clamped)
        } else {
            activeArraySize?.let { rect ->
                if (clamped > 1.0f) {
                    val cropW = (rect.width() / clamped).toInt().coerceAtLeast(1)
                    val cropH = (rect.height() / clamped).toInt().coerceAtLeast(1)
                    val dx = (rect.width() - cropW) / 2
                    val dy = (rect.height() - cropH) / 2
                    builder.set(
                        CaptureRequest.SCALER_CROP_REGION,
                        android.graphics.Rect(rect.left + dx, rect.top + dy, rect.left + dx + cropW, rect.top + dy + cropH)
                    )
                } else {
                    builder.set(CaptureRequest.SCALER_CROP_REGION, rect)
                }
            }
        }
    }

    /** 选择最接近目标帧率的 AE FPS Range（含目标值优先，否则取上限最接近的） */
    private fun chooseFpsRange(): Range<Int>? {
        if (fpsRanges.isEmpty()) return null
        return fpsRanges.minByOrNull {
            val lo = it.lower.coerceAtLeast(1)
            val hi = it.upper
            val dLo = kotlin.math.abs(lo - targetFps)
            val dHi = kotlin.math.abs(hi - targetFps)
            // 固定档（lo==hi）能精确控帧率，优先
            val fixedBonus = if (lo == hi) 0 else 1
            (dLo + dHi) * 10 + fixedBonus
        }
    }

    // ───────────────────────── 帧 → VideoFrame ─────────────────────────

    /**
     * SurfaceTextureHelper 交付的帧（rotation 已按 setFrameRotation 应用）。
     * 所有权移交：转交 CapturerObserver（其内部处理完释放）；
     * 观察者缺失或已销毁时由本地释放归还纹理。
     */
    private fun onFrameDelivered(frame: VideoFrame) {
        val obs = observer
        if (disposed || obs == null) {
            frame.release()
            return
        }
        // 相机帧率统计（1Hz 滑窗，基于帧时间戳）
        frameCount++
        val tsNs = frame.timestampNs
        if (fpsWindowStartNs == 0L) {
            fpsWindowStartNs = tsNs
        } else {
            val elapsed = tsNs - fpsWindowStartNs
            if (elapsed >= 1_000_000_000L) {
                cameraFps = frameCount * 1_000_000_000.0 / elapsed
                frameCount = 0
                fpsWindowStartNs = tsNs
            }
        }
        obs.onFrameCaptured(frame)
    }

    // ───────────────────────── 释放与错误 ─────────────────────────

    private fun closeSessionAndDevice(device: CameraDevice? = null, silent: Boolean = false) {
        try {
            captureSession?.close()
        } catch (_: Exception) {
        }
        captureSession = null
        val dev = device ?: cameraDevice
        try {
            dev?.close()
        } catch (_: Exception) {
        }
        if (cameraDevice === dev) cameraDevice = null
        repeatingRequest = null
        // silent=true：翻转/比例/档位切换等"马上重开"的场景；仅在真正停止时通知 observer
        if (!silent) observer?.onCapturerStopped()
    }

    private fun reportError(detail: String) {
        val err = LanCamError(LanCamError.CODE_CAMERA_UNAVAILABLE, detail)
        main.post {
            if (!disposed) onCameraError(err)
        }
    }

    companion object {
        /** 关闭→重开的延迟：规避 CameraDevice.close() 异步释放竞态（翻转/比例/档位切换共用） */
        private const val CAMERA_REOPEN_DELAY_MS = 250L
    }
}
