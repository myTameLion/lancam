package org.lancam.stream.camera

import org.junit.Assert.assertEquals
import org.junit.Test

/** 输出尺寸选择测试：比例严格优先，杜绝"奇怪比例"（F-CAM-06） */
class SizeSelectorTest {

    /** 典型机型输出尺寸表（含 4:3 的 1600×1200 这个"面积陷阱"） */
    private val typical = listOf(
        CameraSize(3840, 2160),
        CameraSize(1920, 1080),
        CameraSize(1600, 1200), // 4:3，面积 1.92M（接近 1080p 的 2.07M！）
        CameraSize(1440, 1080), // 4:3
        CameraSize(1280, 720),
        CameraSize(640, 480),
    )

    @Test
    fun `16比9档位选标准16比9尺寸`() {
        val r = SizeSelector.choose(typical, 1920, 1080, org.lancam.stream.AspectRatio.R16_9)
        assertEquals(1920, r.width)
        assertEquals(1080, r.height)
    }

    @Test
    fun `4比3目标选1440x1080而非面积更近的1600x1200`() {
        // 1600×1200 与 1440×1080 同为 4:3，面积差分别是 36.5 万与 0——必须选精确者
        val r = SizeSelector.choose(typical, 1440, 1080, org.lancam.stream.AspectRatio.R4_3)
        assertEquals(1440, r.width)
        assertEquals(1080, r.height)
    }

    @Test
    fun `1比1目标在无方形尺寸时按重罚兜底选比例最接近者`() {
        // 无方形输出：16:9 的 1280×720（比例差 0.278）与 4:3 的 640×480（比例差 0.333）→ 选 16:9 侧
        val r = SizeSelector.choose(listOf(CameraSize(1280, 720), CameraSize(640, 480)), 1080, 1080, org.lancam.stream.AspectRatio.R1_1)
        assertEquals(1280, r.width)
        assertEquals(720, r.height)
    }

    @Test
    fun `4K目标选3840x2160`() {
        val r = SizeSelector.choose(typical, 3840, 2160, org.lancam.stream.AspectRatio.R16_9)
        assertEquals(3840, r.width)
        assertEquals(2160, r.height)
    }

    @Test
    fun `空列表回落目标尺寸`() {
        val r = SizeSelector.choose(emptyList(), 1920, 1080, org.lancam.stream.AspectRatio.R16_9)
        assertEquals(1920, r.width)
        assertEquals(1080, r.height)
    }

    @Test
    fun `多档16比9时选面积最接近者`() {
        val r = SizeSelector.choose(typical, 1280, 720, org.lancam.stream.AspectRatio.R16_9)
        assertEquals(1280, r.width)
        assertEquals(720, r.height)
    }

    @Test
    fun `容差内近似比例视为匹配`() {
        // 1924×1082 的比例 ≈1.778（容差 0.03 内视为 16:9），应被选中而非兜底
        val odd = listOf(CameraSize(1924, 1082), CameraSize(1600, 1200))
        val r = SizeSelector.choose(odd, 1920, 1080, org.lancam.stream.AspectRatio.R16_9)
        assertEquals(1924, r.width)
        assertEquals(1082, r.height)
    }
}
