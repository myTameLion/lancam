package org.lancam.stream.signaling

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lancam.stream.StatsSnapshot

/**
 * 信令消息契约符合性测试（shared/contracts/api.yaml messages 表，逐字段比对）。
 * 真 org.json 实现来自 test classpath（org.json:json），绕开 android.jar stub。
 */
class SignalMessagesTest {

    // ───────────────────────── 发送侧：逐字段比对契约 ─────────────────────────

    @Test
    fun `hello字段名与契约一致`() {
        val o = JSONObject(SignalMessages.hello("publisher", "123456", "uuid-1", "Mi 14"))
        assertEquals("hello", o.getString("type"))
        assertEquals("publisher", o.getString("role"))
        assertEquals("123456", o.getString("code"))
        assertEquals("uuid-1", o.getString("id"))
        assertEquals("Mi 14", o.getString("name"))
        assertEquals(1, o.getInt("protoVersion"))
    }

    @Test
    fun `offer不带from字段由服务端附加`() {
        val o = JSONObject(SignalMessages.offer("viewer-1", "v=0 SDP"))
        assertEquals("offer", o.getString("type"))
        assertEquals("viewer-1", o.getString("to"))
        assertEquals("v=0 SDP", o.getString("sdp"))
        assertFalse("出站 offer 不得携带 from（契约 validation）", o.has("from"))
    }

    @Test
    fun `ice出站结构完整且支持sdpMid为null`() {
        val withMid = JSONObject(SignalMessages.iceTo("v1", SignalIceCandidate("candidate:1", "0", 0)))
        assertEquals("ice", withMid.getString("type"))
        assertEquals("v1", withMid.getString("to"))
        val c1 = withMid.getJSONObject("candidate")
        assertEquals("candidate:1", c1.getString("candidate"))
        assertEquals("0", c1.getString("sdpMid"))
        assertEquals(0, c1.getInt("sdpMLineIndex"))

        val nullMid = JSONObject(SignalMessages.iceTo("v1", SignalIceCandidate("candidate:2", null, 1)))
        assertTrue("sdpMid 缺失时必须为 JSON null（契约）", nullMid.getJSONObject("candidate").isNull("sdpMid"))
    }

    @Test
    fun `controlAck字段完整且message可选`() {
        val ok = JSONObject(SignalMessages.controlAck("v1", "torch", true))
        assertEquals("control-ack", ok.getString("type"))
        assertEquals("v1", ok.getString("to"))
        assertEquals("torch", ok.getString("action"))
        assertEquals(true, ok.getBoolean("ok"))
        assertFalse(ok.has("message"))

        val fail = JSONObject(SignalMessages.controlAck("v1", "set-tier", false, "档位不支持"))
        assertEquals(false, fail.getBoolean("ok"))
        assertEquals("档位不支持", fail.getString("message"))
    }

    @Test
    fun `stats字段完整且batteryPct可为null`() {
        val s = JSONObject(SignalMessages.stats(StatsSnapshot(encFps = 30.0, bitrateBps = 4_000_000.0, encodeMs = 9.0, batteryPct = null, thermal = "none")))
        assertEquals("stats", s.getString("type"))
        assertEquals(30.0, s.getDouble("encFps"), 0.0)
        assertEquals(4_000_000, s.getInt("bitrateBps"))
        assertEquals(9, s.getInt("encodeMs"))
        assertTrue("电量缺失时为 JSON null", s.isNull("batteryPct"))
        assertEquals("none", s.getString("thermal"))
        assertFalse("出站 stats 不得携带 from（服务端附加）", s.has("from"))
    }

    @Test
    fun `mediaState含tier完整结构含ratio`() {
        val m = JSONObject(SignalMessages.mediaState(1440, 1080, 30, 4_000_000, "1080p30", "4:3", "set"))
        assertEquals("media-state", m.getString("type"))
        val tier = m.getJSONObject("tier")
        assertEquals(1440, tier.getInt("width"))
        assertEquals(1080, tier.getInt("height"))
        assertEquals(30, tier.getInt("fps"))
        assertEquals(4_000_000, tier.getInt("bitrateBps"))
        assertEquals("1080p30", tier.getString("label"))
        assertEquals("4:3", tier.getString("ratio"))
        assertEquals("set", m.getString("reason"))
    }

    @Test
    fun `bye仅type字段`() {
        assertEquals("bye", JSONObject(SignalMessages.bye()).getString("type"))
    }

    // ───────────────────────── 接收侧：解析与静默忽略 ─────────────────────────

    @Test
    fun `welcome解析`() {
        val m = SignalMessages.parse("""{"type":"welcome","roomId":"default","protoVersion":1,"viewerCount":2,"publishers":[]}""")
        val w = m as InboundMessage.Welcome
        assertEquals("default", w.info.roomId)
        assertEquals(1, w.info.protoVersion)
        assertEquals(2, w.info.viewerCount)
    }

    @Test
    fun `error解析`() {
        val m = SignalMessages.parse("""{"type":"error","code":1001,"message":"配对码错误"}""") as InboundMessage.ServerError
        assertEquals(1001, m.code)
        assertEquals("配对码错误", m.message)
    }

    @Test
    fun `watch与viewer事件解析`() {
        assertEquals("v-1", (SignalMessages.parse("""{"type":"watch","viewerId":"v-1"}""") as InboundMessage.Watch).viewerId)
        assertEquals("v-2", (SignalMessages.parse("""{"type":"viewer-joined","id":"v-2"}""") as InboundMessage.ViewerJoined).viewerId)
        assertEquals("v-3", (SignalMessages.parse("""{"type":"viewer-left","id":"v-3"}""") as InboundMessage.ViewerLeft).viewerId)
    }

    @Test
    fun `answer解析`() {
        val m = SignalMessages.parse("""{"type":"answer","from":"p-1","sdp":"v=0"}""") as InboundMessage.Answer
        assertEquals("p-1", m.from)
        assertEquals("v=0", m.sdp)
    }

    @Test
    fun `ice解析含sdpMid缺失兜底`() {
        val m = SignalMessages.parse("""{"type":"ice","from":"v-1","candidate":{"candidate":"c:1","sdpMid":null,"sdpMLineIndex":0}}""") as InboundMessage.Ice
        assertEquals("v-1", m.from)
        assertNull(m.candidate.sdpMid)
        assertEquals(0, m.candidate.sdpMLineIndex)

        // 无 candidate 对象 → 返回 null（防御畸形帧）
        assertNull(SignalMessages.parse("""{"type":"ice","from":"v-1"}"""))
    }

    @Test
    fun `control解析payload保留ratio字段`() {
        val m = SignalMessages.parse("""{"type":"control","from":"v-1","action":"set-tier","payload":{"tier":"2160p30","ratio":"4:3"}}""") as InboundMessage.Control
        assertEquals("v-1", m.command.fromViewerId)
        assertEquals("set-tier", m.command.action)
        assertEquals("2160p30", m.command.payload.getString("tier"))
        assertEquals("4:3", m.command.payload.getString("ratio"))
    }

    @Test
    fun `control缺payload时给空对象`() {
        val m = SignalMessages.parse("""{"type":"control","from":"v-1","action":"switch-camera"}""") as InboundMessage.Control
        assertEquals("switch-camera", m.command.action)
        assertEquals(0, m.command.payload.length())
    }

    @Test
    fun `未知type与畸形JSON静默忽略返回null`() {
        assertNull(SignalMessages.parse("""{"type":"future-thing","x":1}"""))
        assertNull(SignalMessages.parse("not-json"))
        assertNull(SignalMessages.parse("[1,2,3]"))
        assertNull(SignalMessages.parse(""))
    }

    @Test
    fun `publishers列表解析`() {
        // 混入非对象元素（字符串/数字）被跳过，对象元素照常解析
        val arr = org.json.JSONArray("""[{"id":"p1","name":"A"},"junk",42,{"id":"p2","name":"B"}]""")
        val list = SignalMessages.parsePublisherList(arr)
        assertEquals(listOf("p1" to "A", "p2" to "B"), list)
    }
}
