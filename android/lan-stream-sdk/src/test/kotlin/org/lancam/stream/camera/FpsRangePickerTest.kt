package org.lancam.stream.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** AE FPS Range 选择测试：固定档优先（帧率稳定性关键路径） */
class FpsRangePickerTest {

    @Test
    fun `目标帧率存在固定档时选固定档`() {
        val ranges = listOf(30 to 30, 15 to 30, 8 to 30)
        assertEquals(30 to 30, FpsRangePicker.pick(ranges, 30))
    }

    @Test
    fun `60fps目标选精确固定档`() {
        val ranges = listOf(30 to 30, 15 to 30, 30 to 60, 60 to 60)
        assertEquals(60 to 60, FpsRangePicker.pick(ranges, 60))
    }

    @Test
    fun `无精确档时选包含目标或距离最近的区间`() {
        val ranges = listOf(15 to 30, 30 to 60)
        // 目标 24：(15,30) dLo=9,dHi=6 → 151；(30,60) dLo=6,dHi=36 → 421 → (15,30) 胜（区间包含 24 才能真跑 24fps）
        assertEquals(15 to 30, FpsRangePicker.pick(ranges, 24))
    }

    @Test
    fun `区间包含目标值时优于仅有上限接近的`() {
        val ranges = listOf(25 to 25, 20 to 30)
        // 目标 25：(25,25) 距离 0 固定档；(20,30) 距离 0+0=0 但 +1 非固定惩罚 → 固定档胜
        assertEquals(25 to 25, FpsRangePicker.pick(ranges, 25))
    }

    @Test
    fun `空列表返回null`() {
        assertNull(FpsRangePicker.pick(emptyList(), 30))
    }

    @Test
    fun `单区间直接返回`() {
        assertEquals(15 to 30, FpsRangePicker.pick(listOf(15 to 30), 30))
    }

    @Test
    fun `0下限按1计算避免负距离`() {
        val ranges = listOf(0 to 30, 30 to 30)
        // 目标 1：(0,30) 的 dLo = |max(0,1)-1| = 0，dHi = 29 → 290+1；(30,30) → 29+29 → 580+1 → (0,30) 胜
        assertEquals(0 to 30, FpsRangePicker.pick(ranges, 1))
    }
}
