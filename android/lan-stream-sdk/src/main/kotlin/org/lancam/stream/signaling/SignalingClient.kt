package org.lancam.stream.signaling

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.lancam.stream.LanCamConfig
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 信令客户端（F-SDK-04）：OkHttp WebSocket，JSON 文本帧（契约 ws.*）。
 *
 * 职责：
 * - 连接后立即发 hello（契约：连接后 5s 内必须发 hello）；
 * - 断线自动重连：指数退避 1s→2s→4s→5s（封顶 5s），重连成功后以同一 publisherId 重新 hello；
 * - 发布者角色出站消息：offer / ice / control-ack / stats / media-state / bye；
 * - 入站消息解析后回调 [listener]（主线程）；
 * - [close] 为最终关闭：取消重连并发送 bye。
 *
 * 线程纪律：OkHttp 回调在工作线程，所有 listener 回调统一切主线程。
 */
class SignalingClient(
    private val listener: Listener,
) {
    /** 信令事件（全部主线程回调） */
    interface Listener {
        /** WS 已连接（尚未握手），用于状态流转 */
        fun onSocketConnected()

        /** welcome 握手完成，信令就绪 */
        fun onWelcome(info: WelcomeInfo)

        /** 服务端 error 消息（1001~1005） */
        fun onServerError(code: Int, message: String)

        fun onViewerJoined(viewerId: String)
        fun onViewerLeft(viewerId: String)

        /** 观众请求观看（重复 watch = 重协商请求） */
        fun onWatch(viewerId: String)

        /** 观众 answer 应答 */
        fun onAnswer(viewerId: String, sdp: String)

        /** 对端 ICE 候选 */
        fun onIceCandidate(viewerId: String, candidate: SignalIceCandidate)

        /** 反向控制指令 */
        fun onControl(command: ControlCommand)

        /** 连接断开（将触发重连，除非已 close） */
        fun onDisconnected()
    }

    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)

    // 握手材料：同一 publisherId 跨重连复用（契约 id 规则）
    private var publisherId: String = ""
    private var config: LanCamConfig? = null

    private var socket: WebSocket? = null

    /** 当前退避等待（ms），1s 起步、每次翻倍、封顶 5s */
    private var backoffMs = 1000L

    // 测试可注入的调度/时间依赖；生产用真实实现
    var scheduler: (Runnable, Long) -> Unit = { r, delay -> main.postDelayed(r, delay) }
    var cancelScheduler: (Runnable) -> Unit = { r -> main.removeCallbacks(r) }

    // 单例 OkHttp：连接超时 10s（LAN 环境足够），禁用协议 ping（D-015：无应用层保活，服务端负责协议 ping）
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS) // WS 长连接不设读超时
            .writeTimeout(10, TimeUnit.SECONDS)
            .pingInterval(0, TimeUnit.MILLISECONDS)
            .build()
    }

    private val reconnectTask = Runnable { connectInternal() }

    /** 发起连接（幂等：已连接时忽略）。[pubId] 为持久化的 publisherId。 */
    fun connect(cfg: LanCamConfig, pubId: String) {
        config = cfg
        publisherId = pubId
        closed.set(false)
        if (socket != null) return
        connectInternal()
    }

    private fun connectInternal() {
        val cfg = config ?: return
        if (closed.get()) return
        val request = Request.Builder()
            .url(LanCamConfig.normalizeUrl(cfg.serverUrl))
            .build()
        socket = client.newWebSocket(request, WsListener())
    }

    /** 是否已有活跃 WS（握手完成的判定由 welcome 决定，此处仅指 socket 存活） */
    fun isConnected(): Boolean = socket != null && !closed.get()

    // ───────────────────────── 出站 ─────────────────────────

    private fun send(text: String): Boolean {
        val ws = socket ?: return false
        return ws.send(text)
    }

    /** hello 握手（连接建立后立即调用；重连复用同一 publisherId） */
    fun sendHello() {
        val cfg = config ?: return
        send(SignalMessages.hello("publisher", cfg.pairCode, publisherId, cfg.deviceName))
    }

    fun sendOffer(toViewerId: String, sdp: String) {
        send(SignalMessages.offer(toViewerId, sdp))
    }

    fun sendIceCandidate(toViewerId: String, candidate: SignalIceCandidate) {
        send(SignalMessages.iceTo(toViewerId, candidate))
    }

    fun sendControlAck(toViewerId: String, action: String, ok: Boolean, message: String? = null) {
        send(SignalMessages.controlAck(toViewerId, action, ok, message))
    }

    fun sendStats(s: org.lancam.stream.StatsSnapshot) {
        send(SignalMessages.stats(s))
    }

    /** media-state（契约 1.1.0，D-017）：width/height 为实际采集分辨率，ratioLabel 为比例标签 */
    fun sendMediaState(width: Int, height: Int, fps: Int, bitrateBps: Int, label: String, ratioLabel: String, reason: String) {
        send(SignalMessages.mediaState(width, height, fps, bitrateBps, label, ratioLabel, reason))
    }

    /**
     * 主动断开并停止重连：发送 bye（契约：服务端广播 left 并关闭连接），
     * 随后以 1000 正常码关闭 WS。
     */
    fun sendByeAndClose() {
        send(SignalMessages.bye())
        close()
    }

    /** 最终关闭：停止重连、取消 WS、释放 OkHttp 资源 */
    fun close() {
        closed.set(true)
        cancelScheduler(reconnectTask)
        socket?.close(1000, "bye")
        socket = null
    }

    // ───────────────────────── WS 监听 ─────────────────────────

    private inner class WsListener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            socket = webSocket
            // 连接建立立即 hello（契约 5s 时限）；重连时复用同一 publisherId
            sendHello()
            backoffMs = 1000L // 连接成功，重置退避
            main.post { listener.onSocketConnected() }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = SignalMessages.parse(text) ?: return // 未知 type 静默忽略
            main.post {
                when (msg) {
                    is InboundMessage.Welcome -> listener.onWelcome(msg.info)
                    is InboundMessage.ServerError -> listener.onServerError(msg.code, msg.message)
                    is InboundMessage.ViewerJoined -> listener.onViewerJoined(msg.viewerId)
                    is InboundMessage.ViewerLeft -> listener.onViewerLeft(msg.viewerId)
                    is InboundMessage.Watch -> listener.onWatch(msg.viewerId)
                    is InboundMessage.Answer -> listener.onAnswer(msg.from, msg.sdp)
                    is InboundMessage.Ice -> listener.onIceCandidate(msg.from, msg.candidate)
                    is InboundMessage.Control -> listener.onControl(msg.command)
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            handleDown(webSocket)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            handleDown(webSocket)
        }

        private fun handleDown(webSocket: WebSocket) {
            if (socket !== webSocket) return // 旧 socket 的迟到事件
            socket = null
            main.post { listener.onDisconnected() }
            scheduleReconnect()
        }
    }

    /** 指数退避重连：1s→2s→4s→5s 封顶；[autoReconnect]=false 或已 close 时不重连 */
    private fun scheduleReconnect() {
        val cfg = config ?: return
        if (closed.get() || !cfg.autoReconnect) return
        scheduler(reconnectTask, backoffMs)
        backoffMs = minOf(backoffMs * 2, 5000L)
    }
}
