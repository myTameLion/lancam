package org.lancam.stream

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.util.Range
import android.view.View
import android.view.ViewGroup
import org.lancam.stream.camera.LanCamCapturer
import org.lancam.stream.peer.PeerManager
import org.lancam.stream.signaling.ControlCommand
import org.lancam.stream.signaling.SignalingClient
import org.lancam.stream.signaling.SignalIceCandidate
import org.lancam.stream.signaling.WelcomeInfo
import org.lancam.stream.stats.StatsCollector
import org.lancam.stream.tier.TierSelector
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RendererCommon
import org.webrtc.SurfaceTextureHelper
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoSource

/**
 * LanCam 推流引擎（F-SDK-01）：SDK 唯一公开入口。
 *
 * 生命周期：IDLE --prepare--> PREVIEWING --startStreaming--> CONNECTING/STREAMING
 *          --stopStreaming--> PREVIEWING --release--> CLOSED。
 * 全部公开方法要求主线程调用；listener 回调保证主线程。
 */
class LanCamEngine(private val appContext: Context) {

    // ───────────────────────── 配置与状态 ─────────────────────────

    private val main = Handler(Looper.getMainLooper())
    private var config: LanCamConfig? = null
    private var state: EngineState = EngineState.IDLE
    private var listener: EngineListener? = null

    /** 信令断开期间的状态记忆：true 表示正处于推流模式（startStreaming 已调用） */
    private var streamingActive = false

    /** 信令是否曾握手成功（区分首次连接与重连，media-state reason 口径） */
    private var everWelcomed = false

    // ───────────────────────── WebRTC 组件 ─────────────────────────

    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: org.webrtc.VideoTrack? = null
    private var surfaceHelper: SurfaceTextureHelper? = null
    private var capturer: LanCamCapturer? = null
    private var peerManager: PeerManager? = null
    private var signaling: SignalingClient? = null
    private var statsCollector: StatsCollector? = null

    private val previewRenderers = mutableListOf<SurfaceViewRenderer>()

    // ───────────────────────── 档位能力 ─────────────────────────

    /** 探测通过的支持档位（prepare 时由 TierSelector 裁剪得出） */
    var supportedTiers: List<Tier> = listOf(Tier.DEFAULT)
        private set

    /** 探测通过的可用画面比例（D-017：相机输出尺寸裁剪） */
    var availableRatios: List<AspectRatio> = listOf(AspectRatio.R16_9)
        private set

    /** 当前生效档位 */
    var currentTier: Tier = Tier.DEFAULT
        private set

    /** 当前生效画面比例（D-017） */
    var currentRatio: AspectRatio = AspectRatio.R16_9
        private set

    /** 实际采集分辨率（档位×比例解析结果；media-state 口径） */
    var captureSize: Pair<Int, Int> = 1920 to 1080
        private set

    // publisherId：UUID 持久化到 SharedPreferences，重连复用（契约 id 规则）
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    val publisherId: String by lazy {
        prefs.getString(PREF_PUBLISHER_ID, null)?.takeIf { it.isNotEmpty() } ?: run {
            val id = java.util.UUID.randomUUID().toString()
            prefs.edit().putString(PREF_PUBLISHER_ID, id).apply()
            id
        }
    }

    // ───────────────────────── 公开 API（F-SDK-01） ─────────────────────────

    /** 注册事件监听（回调主线程） */
    fun setListener(l: EngineListener) {
        listener = l
    }

    /**
     * 初始化：WebRTC 工厂 + 相机预览 + 档位探测 + 信令连接。
     * 成功后进入 PREVIEWING；相机失败报 3002 并进入 ERROR。
     */
    fun prepare(config: LanCamConfig) {
        check(state == EngineState.IDLE) { "prepare 仅可在 IDLE 调用，当前 $state" }
        this.config = config
        currentTier = config.tier

        // WebRTC 初始化
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(appContext)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )
        val egl = EglBase.create()
        eglBase = egl
        // H.264 High Profile（D-003/D-011）：enableH264HighProfile=true；Intel VP8 开启无碍
        val encoderFactory = DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)
        val decoderFactory = DefaultVideoDecoderFactory(egl.eglBaseContext)
        val factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()
        this.factory = factory

        // 相机 capturer（Camera2）
        val capturer = LanCamCapturer(appContext) { err -> onCameraError(err) }
        this.capturer = capturer

        val source = factory.createVideoSource(capturer.isScreencast())
        videoSource = source
        val helper = SurfaceTextureHelper.create("lancam-capture", egl.eglBaseContext)
        surfaceHelper = helper
        capturer.initialize(helper, appContext, source.capturerObserver)

        // 档位探测：相机尺寸 ∩ AVC 编码器上限 ∩ 帧率（D-011）
        val cameraSizes = capturer.enumerateCameras()
            .firstOrNull { it.facing == android.hardware.camera2.CameraMetadata.LENS_FACING_BACK }
            ?.sizes ?: capturer.enumerateCameras().firstOrNull()?.sizes ?: emptyList()
        val (encW, encH) = probeAvcEncoderMax()
        val maxFps = probeCameraMaxFps()
        val selection = TierSelector.select(cameraSizes, encW, encH, maxFps)
        supportedTiers = selection.supportedTiers
        if (!supportedTiers.contains(currentTier)) {
            // 配置档位不被支持：报 3001 并回落默认档（error-codes.md 3001 处置）
            notifyError(LanCamError(LanCamError.CODE_TIER_UNSUPPORTED, "配置档位 ${currentTier.label} 不被设备支持，回落默认"))
            currentTier = selection.defaultTier
        }

        // 比例探测（D-017）：配置比例不可用时报 3001 并回落 16:9
        availableRatios = TierSelector.availableRatios(cameraSizes)
        currentRatio = config.ratio
        if (!availableRatios.contains(currentRatio)) {
            notifyError(LanCamError(LanCamError.CODE_TIER_UNSUPPORTED, "画面比例 ${currentRatio.label} 不被设备支持，回落 16:9"))
            currentRatio = AspectRatio.R16_9
        }
        captureSize = TierSelector.resolveRatioTarget(currentTier, currentRatio)

        // 开启相机捕获（预览；尺寸=档位×比例解析结果）
        capturer.startCapture(captureSize.first, captureSize.second, currentTier.fps)
        videoTrack = factory.createVideoTrack("lancam_video_0", source)

        // 信令
        val signaling = SignalingClient(signalingListener)
        this.signaling = signaling
        signaling.connect(config, publisherId)

        // Peer 管理
        val pm = PeerManager(factory, source, videoTrack!!, signaling)
        pm.listener = peerListener
        peerManager = pm

        // 统计（1Hz）
        statsCollector = StatsCollector(appContext, pm, capturer) { snapshot ->
            listener?.onStats(snapshot)
            if (streamingActive && everWelcomed) signaling.sendStats(snapshot)
        }
        statsCollector?.start()

        setState(EngineState.PREVIEWING)
    }

    /**
     * 附加预览：创建 SurfaceViewRenderer 加入 [parent] 并喂本地帧。
     * 可多次调用（旋转重建）；返回渲染器视图。
     */
    fun attachPreview(parent: ViewGroup): View {
        val egl = eglBase ?: error("prepare 未调用")
        val renderer = SurfaceViewRenderer(parent.context)
        renderer.init(egl.eglBaseContext, null)
        renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        renderer.setZOrderMediaOverlay(false)
        videoTrack?.addSink(renderer)
        previewRenderers.add(renderer)
        parent.addView(
            renderer,
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        return renderer
    }

    /**
     * 开始推流：进入 CONNECTING；首个观众 answer 完成（PC CONNECTED）后转 STREAMING。
     * 若信令断开（如 stopStreaming 后重启）会自动重连。
     */
    fun startStreaming() {
        check(state != EngineState.IDLE && state != EngineState.CLOSED) { "须先 prepare，当前 $state" }
        streamingActive = true
        val s = signaling
        if (s != null && !s.isConnected()) {
            s.connect(config!!, publisherId)
        }
        if ((peerManager?.viewerCount() ?: 0) > 0) {
            setState(EngineState.STREAMING)
        } else {
            setState(EngineState.CONNECTING)
        }
    }

    /** 停止推流：bye + 关闭全部 PC，回 PREVIEWING（信令断开，预览保留） */
    fun stopStreaming() {
        streamingActive = false
        signaling?.sendByeAndClose()
        peerManager?.closeAll()
        setState(EngineState.PREVIEWING)
    }

    /** 前后相机切换（[onDone] 主线程回调，false=无对面相机） */
    fun switchCamera(onDone: (Boolean) -> Unit = {}) {
        capturer?.switchCamera { ok ->
            if (ok) sendMediaStateCurrent("camera-switch")
            onDone(ok)
        }
    }

    /** 补光；返回能力判定（false=设备不支持，调用方据此回 control-ack ok=false） */
    fun setTorch(on: Boolean): Boolean = capturer?.setTorch(on) ?: false

    /** 变焦 1.0~10.0（超范围夹紧） */
    fun setZoom(ratio: Float): Boolean = capturer?.setZoom(ratio) ?: false

    /**
     * 切换档位（D-011/D-014）：探测通过则应用，否则报 3001 且不应用。
     * 应用链：capturer.changeCaptureFormat + videoSource.adaptOutputFormat + 全部 sender 参数重设。
     */
    fun setTier(tier: Tier) {
        setTier(tier, currentRatio)
    }

    /**
     * 切换档位与画面比例（D-017）：档位须在 supportedTiers、比例须在 availableRatios，
     * 否则报 3001 且不应用。采集分辨率 = 档位高度 × 比例（TierSelector.resolveRatioTarget）。
     */
    fun setTier(tier: Tier, ratio: AspectRatio) {
        if (state == EngineState.CLOSED || state == EngineState.IDLE) return
        if (!supportedTiers.contains(tier)) {
            notifyError(LanCamError(LanCamError.CODE_TIER_UNSUPPORTED, "档位 ${tier.label} 不被设备支持"))
            return
        }
        if (!availableRatios.contains(ratio)) {
            notifyError(LanCamError(LanCamError.CODE_TIER_UNSUPPORTED, "画面比例 ${ratio.label} 不被设备支持"))
            return
        }
        currentTier = tier
        currentRatio = ratio
        captureSize = TierSelector.resolveRatioTarget(tier, ratio)
        capturer?.changeCaptureFormat(captureSize.first, captureSize.second, tier.fps)
        videoSource?.let { source ->
            source.adaptOutputFormat(captureSize.first, captureSize.second, tier.fps)
        }
        peerManager?.applyTierToAll(tier)
        listener?.onMediaState(tier, "set")
        sendMediaStateCurrent("set")
    }

    /** 以当前 档位×比例 广播 media-state（契约 1.1.0：实际采集分辨率口径） */
    private fun sendMediaStateCurrent(reason: String) {
        val (w, h) = captureSize
        signaling?.sendMediaState(
            w, h, currentTier.fps, currentTier.bitrateBps,
            currentTier.label, currentRatio.label, reason,
        )
    }

    /** 全量释放：相机/PC/信令/工厂/渲染器，进入 CLOSED（不可复用） */
    fun release() {
        if (state == EngineState.CLOSED) return
        streamingActive = false
        statsCollector?.stop()
        signaling?.close()
        peerManager?.closeAll()
        capturer?.dispose()
        previewRenderers.forEach { r ->
            videoTrack?.removeSink(r)
            r.release()
        }
        previewRenderers.clear()
        videoTrack?.dispose()
        videoSource?.dispose()
        surfaceHelper?.dispose()
        factory?.dispose()
        eglBase?.release()
        factory = null; videoTrack = null; videoSource = null
        surfaceHelper = null; capturer = null; peerManager = null
        signaling = null; statsCollector = null; eglBase = null
        setState(EngineState.CLOSED)
    }

    // ───────────────────────── 内部：状态与事件 ─────────────────────────

    private fun setState(s: EngineState) {
        if (state == s) return
        state = s
        listener?.onState(s)
    }

    private fun notifyError(err: LanCamError) {
        listener?.onError(err)
    }

    /** 相机错误（3002）：预览链路致命，进入 ERROR 态 */
    private fun onCameraError(err: LanCamError) {
        notifyError(err)
        setState(EngineState.ERROR)
    }

    // ───────────────────────── 内部：信令事件 ─────────────────────────

    private val signalingListener = object : SignalingClient.Listener {
        override fun onSocketConnected() {
            // hello 已在 onOpen 同步发出；这里仅保留状态钩子
        }

        override fun onWelcome(info: WelcomeInfo) {
            val wasReconnect = everWelcomed
            everWelcomed = true
            // 重连后对新 viewer 重新 offer：观众凭 joined 事件自动重新 watch（契约）
            peerManager?.onSignalingReconnected()
            // 档位广播：重连用 reconnect，首次用 set
            sendMediaStateCurrent(if (wasReconnect) "reconnect" else "set")
            // 恢复状态机
            val viewerCount = peerManager?.viewerCount() ?: 0
            when {
                streamingActive && viewerCount > 0 -> setState(EngineState.STREAMING)
                streamingActive -> setState(EngineState.CONNECTING)
                else -> setState(EngineState.PREVIEWING)
            }
        }

        override fun onServerError(code: Int, message: String) {
            // 服务端 error 码（1001~1005，error-codes.md）经 onError 透传给宿主
            notifyError(LanCamError(code, "服务端错误：$message"))
        }

        override fun onViewerJoined(viewerId: String) {
            // watch 到达才协商；joined 仅日志
        }

        override fun onViewerLeft(viewerId: String) {
            peerManager?.handleViewerLeft(viewerId)
        }

        override fun onWatch(viewerId: String) {
            // 重复 watch = 重协商请求：PeerManager.handleWatch 内部先销毁旧 PC 再重新 offer
            peerManager?.handleWatch(viewerId, currentTier)
        }

        override fun onAnswer(viewerId: String, sdp: String) {
            peerManager?.handleAnswer(viewerId, sdp)
        }

        override fun onIceCandidate(viewerId: String, candidate: org.lancam.stream.signaling.SignalIceCandidate) {
            peerManager?.handleIce(viewerId, candidate)
        }

        override fun onControl(command: org.lancam.stream.signaling.ControlCommand) {
            handleRemoteControl(command)
        }

        override fun onDisconnected() {
            if (config?.autoReconnect != true || state == EngineState.CLOSED) return
            setState(EngineState.RECONNECTING)
            // 实际重连由 SignalingClient 的指数退避驱动
        }
    }

    /** 反向控制（契约 control：switch-camera|torch|zoom|set-tier）→ control-ack */
    private fun handleRemoteControl(command: org.lancam.stream.signaling.ControlCommand) {
        val signaling = signaling ?: return
        when (command.action) {
            "switch-camera" -> switchCamera { ok ->
                signaling.sendControlAck(
                    command.fromViewerId, command.action, ok,
                    if (ok) null else "无可用对面相机",
                )
            }
            "torch" -> {
                val on = command.payload.optBoolean("on", false)
                val ok = setTorch(on)
                signaling.sendControlAck(
                    command.fromViewerId, command.action, ok,
                    if (ok) null else "设备无闪光灯或为前置相机",
                )
            }
            "zoom" -> {
                val ratio = command.payload.optDouble("ratio", 1.0).toFloat()
                setZoom(ratio)
                signaling.sendControlAck(command.fromViewerId, command.action, true)
            }
            "set-tier" -> {
                val label = command.payload.optString("tier")
                // D-017：ratio 可选，缺省保持当前比例
                val ratioLabel = command.payload.optString("ratio", "").ifEmpty { null }
                val requestedRatio = if (ratioLabel == null) currentRatio else AspectRatio.fromLabel(ratioLabel)
                val resolved = TierSelector.resolveSetTier(label, supportedTiers)
                when {
                    resolved == null -> {
                        // 3001：档位不支持，回落默认档并 ack 失败（error-codes.md 3001 处置）
                        notifyError(LanCamError(LanCamError.CODE_TIER_UNSUPPORTED, "请求档位 $label 不被设备支持"))
                        signaling.sendControlAck(command.fromViewerId, command.action, false, "档位不支持，已保持 ${currentTier.label}")
                    }
                    requestedRatio == null || !availableRatios.contains(requestedRatio) -> {
                        notifyError(LanCamError(LanCamError.CODE_TIER_UNSUPPORTED, "请求比例 ${ratioLabel ?: "?"} 不被设备支持"))
                        signaling.sendControlAck(command.fromViewerId, command.action, false, "比例不支持，已保持 ${currentRatio.label}")
                    }
                    else -> {
                        setTier(resolved, requestedRatio)
                        signaling.sendControlAck(command.fromViewerId, command.action, true)
                    }
                }
            }
            else -> {
                // 未知 action：ack 失败（未知 type 静默忽略的口径同样适用于 action）
                signaling.sendControlAck(command.fromViewerId, command.action, false, "未知控制指令")
            }
        }
    }

    // ───────────────────────── 内部：Peer 事件 ─────────────────────────

    private val peerListener = object : PeerManager.Listener {
        override fun onViewerState(viewerId: String, pcState: PeerConnection.PeerConnectionState) {
            val pm = peerManager ?: return
            when (pcState) {
                PeerConnection.PeerConnectionState.CONNECTED -> {
                    if (streamingActive) setState(EngineState.STREAMING)
                }
                PeerConnection.PeerConnectionState.FAILED,
                PeerConnection.PeerConnectionState.CLOSED,
                PeerConnection.PeerConnectionState.DISCONNECTED -> {
                    // 契约 2001（发布者侧补充口径）：协商失败/断开的 PC 已在 PeerManager 关闭，
                    // 等待观众重新 watch；全部观众掉线且推流模式 → 回 CONNECTING
                    if (streamingActive && pm.viewerCount() == 0) {
                        setState(EngineState.CONNECTING)
                    }
                }
                else -> Unit
            }
        }

        override fun onNegotiationFailed(viewerId: String) {
            // 契约 2001 处置：已关闭该 PC，等待观众自动重新 watch 一次
        }
    }

    // ───────────────────────── 内部：能力探测 ─────────────────────────

    /** AVC（H.264）编码器最大支持分辨率（D-003：默认编码 H.264） */
    private fun probeAvcEncoderMax(): Pair<Int, Int> {
        var maxW = 0
        var maxH = 0
        try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            for (info in list.codecInfos) {
                if (!info.isEncoder) continue
                for (type in info.supportedTypes) {
                    if (type != MediaFormat.MIMETYPE_VIDEO_AVC) continue
                    val caps = info.getCapabilitiesForType(type).videoCapabilities ?: continue
                    // 显式收窄平台类型，规避数组 iterator() 歧义
                    @Suppress("UNCHECKED_CAST")
                    val widths = caps.supportedWidths as Array<Range<Int>>
                    @Suppress("UNCHECKED_CAST")
                    val heights = caps.supportedHeights as Array<Range<Int>>
                    for (r in widths) maxW = maxOf(maxW, r.upper)
                    for (r in heights) maxH = maxOf(maxH, r.upper)
                }
            }
        } catch (_: Exception) {
        }
        return maxW to maxH
    }

    /** 相机 AE FPS Range 上限的最大值（60 档探测依据） */
    private fun probeCameraMaxFps(): Int {
        var max = 0
        try {
            val manager = appContext.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
            for (id in manager.cameraIdList) {
                val chars = manager.getCameraCharacteristics(id)
                val ranges = chars.get(android.hardware.camera2.CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                for (r in ranges ?: emptyArray()) max = maxOf(max, r.upper)
            }
        } catch (_: Exception) {
        }
        return max
    }

    companion object {
        private const val PREFS_NAME = "lancam_sdk"
        private const val PREF_PUBLISHER_ID = "lancam_publisher_id"
    }
}
