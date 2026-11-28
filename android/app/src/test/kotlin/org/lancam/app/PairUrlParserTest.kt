package org.lancam.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** lancam://pair 解析契约测试（观众页二维码内容，docs/产品原型.md §7） */
class PairUrlParserTest {

    @Test
    fun `标准二维码内容解析`() {
        val info = PairUrlParser.parse("lancam", "pair", "h=192.168.2.102&p=18080&c=713186")
        assertEquals("192.168.2.102", info!!.host)
        assertEquals(18080, info.port)
        assertEquals("713186", info.code)
    }

    @Test
    fun `缺端口默认8080`() {
        val info = PairUrlParser.parse("lancam", "pair", "h=192.168.1.20&c=123456")
        assertEquals(8080, info!!.port)
        assertEquals("192.168.1.20", info.host)
    }

    @Test
    fun `参数顺序无关且多余参数忽略`() {
        val info = PairUrlParser.parse("lancam", "pair", "c=654321&extra=1&h=10.0.0.2&p=80")
        assertEquals("10.0.0.2", info!!.host)
        assertEquals(80, info.port)
        assertEquals("654321", info.code)
    }

    @Test
    fun `scheme或host不符拒绝`() {
        assertNull(PairUrlParser.parse("https", "pair", "h=x&c=123456"))
        assertNull(PairUrlParser.parse("lancam", "other", "h=x&c=123456"))
        assertNull(PairUrlParser.parse(null, "pair", "h=x&c=123456"))
    }

    @Test
    fun `query缺失或为空拒绝`() {
        assertNull(PairUrlParser.parse("lancam", "pair", null))
        assertNull(PairUrlParser.parse("lancam", "pair", ""))
    }

    @Test
    fun `缺host或缺code拒绝`() {
        assertNull(PairUrlParser.parse("lancam", "pair", "p=8080&c=123456"))
        assertNull(PairUrlParser.parse("lancam", "pair", "h=192.168.1.1&p=8080"))
    }

    @Test
    fun `配对码非6位数字拒绝`() {
        assertNull(PairUrlParser.parse("lancam", "pair", "h=x&c=12345"))
        assertNull(PairUrlParser.parse("lancam", "pair", "h=x&c=1234567"))
        assertNull(PairUrlParser.parse("lancam", "pair", "h=x&c=12a456"))
    }

    @Test
    fun `端口非法拒绝`() {
        assertNull(PairUrlParser.parse("lancam", "pair", "h=x&p=0&c=123456"))
        assertNull(PairUrlParser.parse("lancam", "pair", "h=x&p=65536&c=123456"))
        assertNull(PairUrlParser.parse("lancam", "pair", "h=x&p=abc&c=123456"))
    }

    @Test
    fun `URL编码解码`() {
        // + 为空格；%2E 为点（IP 场景少见，但解析须稳健）
        val info = PairUrlParser.parse("lancam", "pair", "h=my+host%2Elocal&c=123456")
        assertEquals("my host.local", info!!.host)
    }

    @Test
    fun `畸形query不抛异常`() {
        assertNull(PairUrlParser.parse("lancam", "pair", "&&&"))
        assertNull(PairUrlParser.parse("lancam", "pair", "=x&h="))
        // 无键值对的乱码段被跳过，合法的 h/c 照常解析（不抛异常即可）
        val info = PairUrlParser.parse("lancam", "pair", "%zz&h=x&c=123456")
        assertEquals("x", info!!.host)
        assertEquals("123456", info.code)
    }
}
