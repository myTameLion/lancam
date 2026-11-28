package org.lancam.stream.signaling

import org.json.JSONArray
import org.json.JSONObject
import org.lancam.stream.StatsSnapshot
import org.lancam.stream.Tier

/**
 * 信令消息构造/解析（契约 api.yaml messages，严格字段名）。
 *
 * 口径说明：
 * - 发布者发出的 offer/stats/media-state 均不带 from，由服务端转发时附加（契约 validation 末条）；
 * - 接收侧 from 由服务端附加，直接读取；
 * - 未知 type 静默忽略（契约 framing），由解析层返回 null 表达。
 */

/** 协议版本（契约 meta.protocolVersion） */
const val PROTOCOL_VERSION = 1

/** 房间 id（契约 meta.roomId，v1.0 每进程一个房间） */
const val ROOM_ID = "default"

/** ICE 候选结构（契约 candidate:{candidate,sdpMid,sdpMLineIndex}） */
data class SignalIceCandidate(
    val candidate: String,
    val sdpMid: String?,
    val sdpMLineIndex: Int,
)

/** welcome 消息内容 */
data class WelcomeInfo(
    val roomId: String,
    val protoVersion: Int,
    val viewerCount: Int,
)

/** control 指令内容 */
data class ControlCommand(
    val fromViewerId: String,
    val action: String,
    val payload: JSONObject,
)

object SignalMessages {

    // ───────────────────────── 发送侧构造 ─────────────────────────

    /** hello（契约握手：连接后 5s 内必须发出） */
    fun hello(role: String, code: String, id: String, name: String): String = JSONObject().apply {
        put("type", "hello")
        put("role", role)
        put("code", code)
        put("id", id)
        put("name", name)
        put("protoVersion", PROTOCOL_VERSION)
    }.toString()

    /** offer：{type:"offer", to, sdp}（offer 方恒为发布者，D-004） */
    fun offer(toViewerId: String, sdp: String): String = JSONObject().apply {
        put("type", "offer")
        put("to", toViewerId)
        put("sdp", sdp)
    }.toString()

    /** ice 出站：{type:"ice", to, candidate:{candidate,sdpMid,sdpMLineIndex}} */
    fun iceTo(to: String, c: SignalIceCandidate): String = JSONObject().apply {
        put("type", "ice")
        put("to", to)
        put("candidate", JSONObject().apply {
            put("candidate", c.candidate)
            put("sdpMid", c.sdpMid ?: JSONObject.NULL)
            put("sdpMLineIndex", c.sdpMLineIndex)
        })
    }.toString()

    /** control-ack：{type:"control-ack", to, action, ok, message?} */
    fun controlAck(toViewerId: String, action: String, ok: Boolean, message: String? = null): String =
        JSONObject().apply {
            put("type", "control-ack")
            put("to", toViewerId)
            put("action", action)
            put("ok", ok)
            if (message != null) put("message", message)
        }.toString()

    /** stats：{type:"stats", encFps, bitrateBps, encodeMs, batteryPct, thermal}（from 由服务端附加） */
    fun stats(s: StatsSnapshot): String = JSONObject().apply {
        put("type", "stats")
        put("encFps", s.encFps)
        put("bitrateBps", s.bitrateBps)
        put("encodeMs", s.encodeMs)
        put("batteryPct", s.batteryPct ?: JSONObject.NULL)
        put("thermal", s.thermal)
    }.toString()

    /**
     * media-state：{type:"media-state", tier:{width,height,fps,bitrateBps,label,ratio}, reason}（契约 1.1.0，D-017）
     * width/height 为实际采集分辨率（档位×比例，如 1080p30+4:3 → 1440x1080）；ratio 为比例标签。
     */
    fun mediaState(width: Int, height: Int, fps: Int, bitrateBps: Int, label: String, ratioLabel: String, reason: String): String = JSONObject().apply {
        put("type", "media-state")
        put("tier", JSONObject().apply {
            put("width", width)
            put("height", height)
            put("fps", fps)
            put("bitrateBps", bitrateBps)
            put("label", label)
            put("ratio", ratioLabel)
        })
        put("reason", reason)
    }.toString()

    /** bye：{type:"bye"}（服务端广播 left 并关闭连接） */
    fun bye(): String = JSONObject().put("type", "bye").toString()

    // ───────────────────────── 接收侧解析 ─────────────────────────

    /**
     * 解析 S→C 消息。未知 type 返回 null（契约：静默忽略，前向兼容）。
     * 仅解析发布者角色关心的消息全集。
     */
    fun parse(text: String): InboundMessage? {
        val obj = try { JSONObject(text) } catch (_: Exception) { return null }
        return when (obj.optString("type")) {
            "welcome" -> InboundMessage.Welcome(
                WelcomeInfo(
                    roomId = obj.optString("roomId"),
                    protoVersion = obj.optInt("protoVersion", -1),
                    viewerCount = obj.optInt("viewerCount", 0),
                )
            )
            "error" -> InboundMessage.ServerError(
                code = obj.optInt("code", -1),
                message = obj.optString("message"),
            )
            "viewer-joined" -> InboundMessage.ViewerJoined(obj.optString("id"))
            "viewer-left" -> InboundMessage.ViewerLeft(obj.optString("id"))
            "watch" -> InboundMessage.Watch(obj.optString("viewerId"))
            "answer" -> InboundMessage.Answer(
                from = obj.optString("from"),
                sdp = obj.optString("sdp"),
            )
            "ice" -> {
                val c = obj.optJSONObject("candidate") ?: return null
                InboundMessage.Ice(
                    from = obj.optString("from"),
                    candidate = SignalIceCandidate(
                        candidate = c.optString("candidate"),
                        sdpMid = if (c.isNull("sdpMid")) null else c.optString("sdpMid"),
                        sdpMLineIndex = c.optInt("sdpMLineIndex", 0),
                    )
                )
            }
            "control" -> InboundMessage.Control(
                ControlCommand(
                    fromViewerId = obj.optString("from"),
                    action = obj.optString("action"),
                    payload = obj.optJSONObject("payload") ?: JSONObject(),
                )
            )
            else -> null // 未知类型静默忽略
        }
    }

    /** 解析 welcome.publishers 数组为 (id,name) 列表（发布者端仅日志用途） */
    fun parsePublisherList(publishers: JSONArray): List<Pair<String, String>> {
        val list = mutableListOf<Pair<String, String>>()
        for (i in 0 until publishers.length()) {
            val o = publishers.optJSONObject(i) ?: continue
            list.add(o.optString("id") to o.optString("name"))
        }
        return list
    }
}

/** S→C 入站消息的封闭建模 */
sealed class InboundMessage {
    data class Welcome(val info: WelcomeInfo) : InboundMessage()
    data class ServerError(val code: Int, val message: String) : InboundMessage()
    data class ViewerJoined(val viewerId: String) : InboundMessage()
    data class ViewerLeft(val viewerId: String) : InboundMessage()

    /** 观众请求观看（= 请求重协商：发布者重新 offer） */
    data class Watch(val viewerId: String) : InboundMessage()
    data class Answer(val from: String, val sdp: String) : InboundMessage()
    data class Ice(val from: String, val candidate: SignalIceCandidate) : InboundMessage()
    data class Control(val command: ControlCommand) : InboundMessage()
}
