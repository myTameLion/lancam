package org.lancam.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Y 平面取样测试：机型 stride 差异是扫码兼容性的关键路径 */
class YuvLuminanceSamplerTest {

    /** 构造 rowStride*width+padding 的行主序 buffer，第 (row,col) 采样点值为 row*100+col */
    private fun makeBuffer(width: Int, height: Int, rowStride: Int, pixelStride: Int): ByteArray {
        val maxIdx = (height - 1) * rowStride + (width - 1) * pixelStride
        val buf = ByteArray(maxIdx + 1)
        for (row in 0 until height) {
            for (col in 0 until width) {
                buf[row * rowStride + col * pixelStride] = (row * 100 + col).toByte()
            }
        }
        return buf
    }

    @Test
    fun `连续布局 rowStride等于width`() {
        val w = 4; val h = 3
        val buf = makeBuffer(w, h, w, 1)
        val out = YuvLuminanceSampler.sample(buf, w, h, w, 1)
        assertEquals(w * h, out.size)
        // 采样值公式 = row*100+col，行主序下 out[i] = (i/w)*100 + i%w
        for (i in out.indices) assertEquals(((i / w) * 100 + (i % w)).toByte(), out[i])
    }

    @Test
    fun `rowStride大于width行尾padding被跳过`() {
        val w = 4; val h = 3; val rowStride = 8
        val buf = makeBuffer(w, h, rowStride, 1)
        val out = YuvLuminanceSampler.sample(buf, w, h, rowStride, 1)
        assertEquals(12, out.size)
        // 第2行首样本 = 200
        assertEquals(200.toByte(), out[2 * w])
        // padding 位置（row*rowStride + w）不得混入输出
        assertTrue(out[1 * w + 3] == 103.toByte())
    }

    @Test
    fun `pixelStride为2隔点取样`() {
        val w = 4; val h = 2; val pixelStride = 2
        val buf = makeBuffer(w, h, w * pixelStride, pixelStride)
        val out = YuvLuminanceSampler.sample(buf, w, h, w * pixelStride, pixelStride)
        assertEquals(8, out.size)
        assertEquals(0.toByte(), out[0])
        assertEquals(2.toByte(), out[2]) // col=2 → 0*100+2
        assertEquals(102.toByte(), out[4 + 2]) // row=1,col=2
    }

    @Test
    fun `末行截断不越界并补零`() {
        val w = 4; val h = 3; val rowStride = 8
        // 只给到第三行中段的数据容量（第三行 lastIdx=19 >= cap=18 → 截断）
        val truncated = makeBuffer(w, h, rowStride, 1).copyOf(2 * rowStride + 2)
        val out = YuvLuminanceSampler.sample(truncated, w, h, rowStride, 1)
        assertEquals(12, out.size) // 总长不变
        // 前两行完整
        assertEquals(0.toByte(), out[0])
        assertEquals(100.toByte(), out[1 * w])
        assertEquals(103.toByte(), out[1 * w + 3])
        // 截断行整体补零（数据不可信）
        assertEquals(0.toByte(), out[2 * w])
        assertEquals(0.toByte(), out[2 * w + 3])
    }

    @Test
    fun `非法尺寸抛异常`() {
        val e1 = try {
            YuvLuminanceSampler.sample(ByteArray(10), 0, 3, 0, 1); null
        } catch (e: IllegalArgumentException) { e }
        assertTrue(e1 != null)
        val e2 = try {
            YuvLuminanceSampler.sample(ByteArray(10), 4, 3, 2, 1); null
        } catch (e: IllegalArgumentException) { e }
        assertTrue(e2 != null)
    }
}
