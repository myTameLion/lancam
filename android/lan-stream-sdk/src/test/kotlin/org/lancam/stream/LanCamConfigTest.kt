package org.lancam.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** LanCamConfig 校验与 URL 规整测试（纯 JVM；契约 hello/data-file 相关口径） */
class LanCamConfigTest {

    private fun config(pairCode: String = "123456", deviceName: String = "Mi 14") = LanCamConfig(
        serverUrl = "http://192.168.1.20:8080",
        pairCode = pairCode,
        deviceName = deviceName,
    )

    // ───────────────────────── normalizeUrl ─────────────────────────

    @Test
    fun `http转换为ws并追加ws路径`() {
        assertEquals("ws://192.168.1.20:8080/ws", LanCamConfig.normalizeUrl("http://192.168.1.20:8080"))
    }

    @Test
    fun `https转换为wss`() {
        assertEquals("wss://example.com/ws", LanCamConfig.normalizeUrl("https://example.com"))
    }

    @Test
    fun `ws直传不二次转换`() {
        assertEquals("ws://192.168.1.20:8080/ws", LanCamConfig.normalizeUrl("ws://192.168.1.20:8080/ws"))
        assertEquals("ws://192.168.1.20:8080/ws", LanCamConfig.normalizeUrl("ws://192.168.1.20:8080"))
    }

    @Test
    fun `尾斜杠与空白剥离`() {
        assertEquals("ws://192.168.1.20:8080/ws", LanCamConfig.normalizeUrl(" http://192.168.1.20:8080/ "))
    }

    @Test
    fun `裸主机地址补默认`() {
        assertEquals("ws://192.168.1.5/ws", LanCamConfig.normalizeUrl("192.168.1.5"))
    }

    // ───────────────────────── 参数校验（契约：code /^[0-9]{6}$/、name ≤64） ─────────────────────────

    @Test
    fun `配对码非6位数字抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { config(pairCode = "12345") }
        assertThrows(IllegalArgumentException::class.java) { config(pairCode = "1234567") }
        assertThrows(IllegalArgumentException::class.java) { config(pairCode = "12a456") }
        assertThrows(IllegalArgumentException::class.java) { config(pairCode = "") }
    }

    @Test
    fun `设备名超64字符抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { config(deviceName = "x".repeat(65)) }
    }

    @Test
    fun `合法配置构造成功且默认值符合契约`() {
        val c = config()
        assertEquals(6, c.pairCode.length)
        assertEquals(Tier.DEFAULT, c.tier)
        assertEquals(AspectRatio.R16_9, c.ratio)
        assertEquals(true, c.autoReconnect)
        assertEquals("ws://192.168.1.20:8080/ws", LanCamConfig.normalizeUrl(c.serverUrl))
    }
}
