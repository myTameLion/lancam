package org.lancam.stream.peer

import android.os.Handler
import android.os.Looper
import org.lancam.stream.Tier
import org.lancam.stream.signaling.SignalingClient
import org.lancam.stream.signaling.SignalIceCandidate
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

/**
 * 观众侧 PeerConnection 管理（F-SDK-06，D-004/D-010）。
 *
 * - 每观众一条 PC（mesh 直连，≤4 观众）；
 * - offer 方恒为发布者：watch 到达 → createOffer → offer{to}；
 * - 重复 watch = 重协商请求：销毁旧 PC、新建后重新 offer（观众侧配合关闭旧 PC 应答）；
 * - answer → setRemoteDescription；ice → addIceCandidate（远端描述就绪前排队缓存）；
 * - viewer-left → dispose；
 * - ICE 配置：host-only（无 STUN/TURN，D-004）。
 *
 * 线程纪律：所有公开方法在主线程调用；SdpObserver 回调工作线程，内部切回主线程。
 */
class PeerManager(
    private val factory: PeerConnectionFactory,
    private val videoSource: VideoSource,
    private val videoTrack: VideoTrack,
    private val signaling: SignalingClient,
) {
    /** PC 级事件（主线程回调） */
    interface Listener {
        /** 某观众连接状态变化；STREAMING 判定依据 state == CONNECTED */
        fun onViewerState(viewerId: String, state: PeerConnection.PeerConnectionState)

        /** 媒体协商失败（createOffer/setRemoteDescription 异常）；按契约关闭该 PC 等待观众重新 watch */
        fun onNegotiationFailed(viewerId: String)
    }

    /** 单个观众会话：PC + 挂起的 ICE 候选队列 */
    private class ViewerSession(
        val pc: PeerConnection,
        val sender: org.webrtc.RtpSender,
    ) {
        /** 远端描述设置完成前收到的 ICE 候选（setRemote 后 flush） */
        val pendingIce = mutableListOf<SignalIceCandidate>()

        /** setRemoteDescription(offer 侧的 local answer 流程) 是否完成，决定能否 addIceCandidate */
        var remoteReady: Boolean = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val sessions = mutableMapOf<String, ViewerSession>()
    var listener: Listener? = null

    /** 当前活跃观众 id 列表（有 PC 的） */
    fun activeViewerIds(): List<String> = synchronized(sessions) { sessions.keys.toList() }

    /** 观众数 */
    fun viewerCount(): Int = synchronized(sessions) { sessions.size }

    // ───────────────────────── 协商入口 ─────────────────────────

    /**
     * 观众请求观看：对指定观众建立（或重建）PC 并发送 offer。
     * 重复 watch：先 dispose 旧 PC，再新建重 offer（契约重协商语义）。
     */
    fun handleWatch(viewerId: String, tier: Tier) {
        // 重建：销毁旧会话
        closeViewer(viewerId)

        val rtcConfig = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            // D-004：host-only，无 STUN/TURN；禁 TCP 候选
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        val pc = factory.createPeerConnection(rtcConfig, PcObserver(viewerId))
            ?: run {
                listener?.onNegotiationFailed(viewerId)
                return
            }

        // 仅视频发送（D-007：V1 纯视频）；SENDONLY 收发方向明确，不依赖 offerToReceive 约束
        pc.addTransceiver(videoTrack, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY))

        val sender = pc.senders.firstOrNull()
        if (sender != null) {
            EncoderConfig.configureSender(sender, tier)
        }

        synchronized(sessions) { sessions[viewerId] = ViewerSession(pc, sender ?: error("unreachable")) }

        pc.createOffer(object : SdpObserverAdapter() {
            override fun onCreateSuccess(desc: SessionDescription) {
                runOnMain {
                    val session = synchronized(sessions) { sessions[viewerId] } ?: return@runOnMain
                    session.pc.setLocalDescription(object : SdpObserverAdapter() {
                        override fun onSetSuccess() { /* local desc 就绪，等 answer */ }
                        override fun onSetFailure(error: String?) {
                            runOnMain { failNegotiation(viewerId, "setLocalDescription: $error") }
                        }
                    }, desc)
                    signaling.sendOffer(viewerId, desc.description)
                }
            }

            override fun onCreateFailure(error: String?) {
                runOnMain { failNegotiation(viewerId, "createOffer: $error") }
            }
        }, MediaConstraints())
    }

    /** 观众 answer：设置远端描述 */
    fun handleAnswer(viewerId: String, sdp: String) {
        val session = synchronized(sessions) { sessions[viewerId] } ?: return
        session.pc.setRemoteDescription(object : SdpObserverAdapter() {
            override fun onSetSuccess() {
                runOnMain {
                    val s = synchronized(sessions) { sessions[viewerId] } ?: return@runOnMain
                    s.remoteReady = true
                    // flush 挂起的候选
                    val pending = s.pendingIce.toList()
                    s.pendingIce.clear()
                    pending.forEach { addIceCandidateInternal(s, it) }
                }
            }

            override fun onSetFailure(error: String?) {
                runOnMain { failNegotiation(viewerId, "setRemoteDescription(answer): $error") }
            }
        }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    /** 对端 ICE 候选：远端描述未就绪时先排队 */
    fun handleIce(viewerId: String, candidate: SignalIceCandidate) {
        val session = synchronized(sessions) { sessions[viewerId] } ?: return
        if (session.remoteReady) {
            addIceCandidateInternal(session, candidate)
        } else {
            session.pendingIce.add(candidate)
        }
    }

    private fun addIceCandidateInternal(session: ViewerSession, candidate: SignalIceCandidate) {
        session.pc.addIceCandidate(
            IceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.candidate)
        )
    }

    /** 观众离开（viewer-left /bye）：释放其 PC */
    fun handleViewerLeft(viewerId: String) {
        closeViewer(viewerId)
    }

    /** setTier：对全部活跃观众的 sender 重设编码参数（videoSource.adaptOutputFormat 由引擎统一调用） */
    fun applyTierToAll(tier: Tier) {
        synchronized(sessions) {
            sessions.values.forEach { session ->
                EncoderConfig.configureSender(session.sender, tier)
            }
        }
    }

    /** 信令重连成功：观众会重新 watch 触发重建；此方法清理由 watch 重建覆盖，这里保留钩子便于上层重置状态 */
    fun onSignalingReconnected() {
        // 旧 PC 的信令通道已断；保留 PC 让媒体链路自然失效，
        // 观众凭 publisher-left/publisher-joined 自动重新 watch（契约），届时 handleWatch 会重建。
    }

    // ───────────────────────── 统计 ─────────────────────────

    /** 聚合所有观众 PC 的 outbound-rtp 统计（供 StatsCollector 1Hz 调用，RTCStats 新口径） */
    fun collectStats(callback: (List<org.webrtc.RTCStats>) -> Unit) {
        val pcs = synchronized(sessions) { sessions.values.map { it.pc } }
        if (pcs.isEmpty()) {
            callback(emptyList())
            return
        }
        var remaining = pcs.size
        val all = mutableListOf<org.webrtc.RTCStats>()
        pcs.forEach { pc ->
            pc.getStats { report: org.webrtc.RTCStatsReport ->
                synchronized(all) { all.addAll(report.statsMap.values) }
                remaining--
                if (remaining == 0) main.post { callback(all.toList()) }
            }
        }
    }

    // ───────────────────────── 释放 ─────────────────────────

    /** 关闭所有 PC（stopStreaming / release 时调用），不移除 videoTrack 所有权 */
    fun closeAll() {
        synchronized(sessions) {
            sessions.values.forEach { it.pc.dispose() }
            sessions.clear()
        }
    }

    private fun closeViewer(viewerId: String) {
        synchronized(sessions) {
            sessions.remove(viewerId)?.pc?.dispose()
        }
    }

    private fun failNegotiation(viewerId: String, detail: String) {
        // 契约 2001 处置（发布者侧）：关闭该 PC，等待观众重新 watch（观众端自动重试一次）
        closeViewer(viewerId)
        listener?.onNegotiationFailed(viewerId)
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    // ───────────────────────── 观察者 ─────────────────────────

    private inner class PcObserver(private val viewerId: String) : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate) {
            runOnMain {
                signaling.sendIceCandidate(
                    viewerId,
                    SignalIceCandidate(
                        candidate = candidate.sdp,
                        sdpMid = candidate.sdpMid,
                        sdpMLineIndex = candidate.sdpMLineIndex,
                    )
                )
            }
        }

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
            runOnMain { listener?.onViewerState(viewerId, newState) }
        }

        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
        override fun onSignalingChange(state: PeerConnection.SignalingState) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
        override fun onAddStream(stream: org.webrtc.MediaStream) {}
        override fun onRemoveStream(stream: org.webrtc.MediaStream) {}
        override fun onDataChannel(channel: org.webrtc.DataChannel) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: org.webrtc.RtpReceiver, streams: Array<out org.webrtc.MediaStream>) {}
        override fun onTrack(transceiver: org.webrtc.RtpTransceiver) {}
    }
}

/**
 * SdpObserver 基类：默认空实现，子类覆写关心的回调。
 * 注意：onCreateSuccess/onSetSuccess 的回调发生在 WebRTC 信令线程。
 */
abstract class SdpObserverAdapter : SdpObserver {
    override fun onCreateSuccess(desc: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String?) {}
    override fun onSetFailure(error: String?) {}
}
