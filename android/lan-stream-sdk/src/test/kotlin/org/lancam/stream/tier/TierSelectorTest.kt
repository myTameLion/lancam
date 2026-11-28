package org.lancam.stream.tier

import org.lancam.stream.Tier
import org.lancam.stream.camera.CameraSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TierSelector 纯 JVM 单测（F-SDK-02）。
 * 覆盖：4K 设备 / 编码器上限裁剪 / fps 裁剪 / 空能力兜底 / 默认档与 label 一致性 / set-tier 解析。
 */
class TierSelectorTest {

    // ───────────────────────── 常用能力组合 ─────────────────────────

    /** 4K 相机 + 4K 编码器 + 60fps：全档支持 */
    private val full4K = Triple(
        listOf(CameraSize(3840, 2160), CameraSize(1920, 1080), CameraSize(1280, 720)),
        3840, 2160
    )

    private fun size(w: Int, h: Int) = CameraSize(w, h)

    // ───────────────────────── 用例 ─────────────────────────

    @Test
    fun `4K相机加4K编码器应包含2160p30`() {
        val (sizes, encW, encH) = full4K
        val sel = TierSelector.select(sizes, encW, encH, maxFps = 60)
        assertTrue("4K 设备应支持 2160p30", sel.supportedTiers.contains(Tier.TIER_2160P30))
        // 实验档 2160p60 在 60fps 能力下也应支持
        assertTrue(sel.supportedTiers.contains(Tier.TIER_2160P60))
        // 低档不因高档裁剪：1080p30/1080p60/1440p30 均在
        assertEquals(5, sel.supportedTiers.size)
    }

    @Test
    fun `编码器上限1080p应裁掉1440p与2160p`() {
        val sel = TierSelector.select(
            cameraSizes = listOf(size(3840, 2160), size(1920, 1080)), // 相机能拍 4K
            encoderMaxWidth = 1920,
            encoderMaxHeight = 1080, // 但编码器只到 1080p
            maxFps = 60,
        )
        assertFalse("1440p 应被裁剪", sel.supportedTiers.contains(Tier.TIER_1440P30))
        assertFalse("2160p30 应被裁剪", sel.supportedTiers.contains(Tier.TIER_2160P30))
        assertFalse("2160p60 应被裁剪", sel.supportedTiers.contains(Tier.TIER_2160P60))
        assertTrue(sel.supportedTiers.contains(Tier.TIER_1080P30))
        assertTrue(sel.supportedTiers.contains(Tier.TIER_1080P60))
    }

    @Test
    fun `相机不支持4K时高档被裁`() {
        val sel = TierSelector.select(
            cameraSizes = listOf(size(1920, 1080), size(1280, 720)),
            encoderMaxWidth = 3840, // 编码器够 4K
            encoderMaxHeight = 2160,
            maxFps = 60,
        )
        assertFalse("相机不支持 4K → 2160p30 裁剪", sel.supportedTiers.contains(Tier.TIER_2160P30))
        assertTrue(sel.supportedTiers.contains(Tier.TIER_1440P30).not())
        assertTrue(sel.supportedTiers.contains(Tier.TIER_1080P30))
    }

    @Test
    fun `fps范围不支持60应裁掉60档`() {
        val (sizes, encW, encH) = full4K
        val sel = TierSelector.select(sizes, encW, encH, maxFps = 30)
        assertFalse("应裁 1080p60", sel.supportedTiers.contains(Tier.TIER_1080P60))
        assertFalse("应裁 2160p60", sel.supportedTiers.contains(Tier.TIER_2160P60))
        assertTrue(sel.supportedTiers.contains(Tier.TIER_1080P30))
        assertTrue(sel.supportedTiers.contains(Tier.TIER_2160P30))
        assertEquals(3, sel.supportedTiers.size)
    }

    @Test
    fun `空能力应只剩默认1080p30`() {
        val sel = TierSelector.select(emptyList(), encoderMaxWidth = 0, encoderMaxHeight = 0, maxFps = 0)
        assertEquals(listOf(Tier.TIER_1080P30), sel.supportedTiers)
        assertEquals(Tier.TIER_1080P30, sel.defaultTier)
    }

    @Test
    fun `默认档为1080p30且label一致`() {
        val (sizes, encW, encH) = full4K
        val sel = TierSelector.select(sizes, encW, encH, maxFps = 60)
        assertEquals("默认档必须是契约 default=true 的档", Tier.TIER_1080P30, sel.defaultTier)
        assertEquals("默认档 label 与契约一致", "1080p30", sel.defaultTier.label)
        // 裁剪后含 >= 语义：2560x1440 设备同样覆盖 1080p30，默认档仍为契约默认
        val mid = TierSelector.select(listOf(size(2560, 1440)), 2560, 1440, maxFps = 30)
        assertEquals(Tier.TIER_1080P30, mid.defaultTier)
        // defaultTier 兜底分支：支持列表缺失契约默认档时取面积×帧率最小档
        assertEquals(Tier.TIER_1440P30, TierSelector.defaultTier(listOf(Tier.TIER_1440P30)))
    }

    @Test
    fun `档位元数据与契约tiers表一致`() {
        // 契约：1080p30/1080p60/1440p30/2160p30/2160p60 → 4/8/10/20/35 Mbps
        val expected = listOf(
            Triple("1080p30", 1920 to 1080, 4_000_000),
            Triple("1080p60", 1920 to 1080, 8_000_000),
            Triple("1440p30", 2560 to 1440, 10_000_000),
            Triple("2160p30", 3840 to 2160, 20_000_000),
            Triple("2160p60", 3840 to 2160, 35_000_000),
        )
        Tier.entries.zip(expected).forEach { (tier, exp) ->
            assertEquals(exp.first, tier.label)
            assertEquals(exp.second.first, tier.width)
            assertEquals(exp.second.second, tier.height)
            assertEquals(exp.third, tier.bitrateBps)
        }
        assertTrue(Tier.TIER_1080P30.isDefault)
        assertFalse(Tier.TIER_1080P60.isDefault)
    }

    @Test
    fun `setTier解析auto回到默认档`() {
        val sel = TierSelector.select(
            listOf(size(3840, 2160), size(1920, 1080)), 3840, 2160, 60
        )
        assertEquals(Tier.TIER_1080P30, TierSelector.resolveSetTier("auto", sel.supportedTiers))
    }

    @Test
    fun `setTier不支持档位返回null`() {
        val sel = TierSelector.select(
            listOf(size(1920, 1080)), 1920, 1080, 30 // 仅 1080p30
        )
        assertEquals(Tier.TIER_1080P30, TierSelector.resolveSetTier("1080p30", sel.supportedTiers))
        assertNull("2160p30 未通过探测 → 3001", TierSelector.resolveSetTier("2160p30", sel.supportedTiers))
        assertNull("未知 label → 3001", TierSelector.resolveSetTier("720p", sel.supportedTiers))
    }

    @Test
    fun `fromLabel与契约label一致`() {
        assertEquals(Tier.TIER_2160P60, Tier.fromLabel("2160p60"))
        assertNull(Tier.fromLabel("auto"))
    }

    // ───────────────────────── 画面比例（D-017，契约 1.1.0） ─────────────────────────

    @Test
    fun `resolveRatioTarget高度保持宽度取偶`() {
        // 1080p 基准：16:9→1920x1080，4:3→1440x1080，1:1→1080x1080
        assertEquals(1920 to 1080, TierSelector.resolveRatioTarget(Tier.TIER_1080P30, org.lancam.stream.AspectRatio.R16_9))
        assertEquals(1440 to 1080, TierSelector.resolveRatioTarget(Tier.TIER_1080P30, org.lancam.stream.AspectRatio.R4_3))
        assertEquals(1080 to 1080, TierSelector.resolveRatioTarget(Tier.TIER_1080P30, org.lancam.stream.AspectRatio.R1_1))
        // 4K 基准：4:3→2880x2160，1:1→2160x2160
        assertEquals(2880 to 2160, TierSelector.resolveRatioTarget(Tier.TIER_2160P30, org.lancam.stream.AspectRatio.R4_3))
        assertEquals(2160 to 2160, TierSelector.resolveRatioTarget(Tier.TIER_2160P30, org.lancam.stream.AspectRatio.R1_1))
    }

    @Test
    fun `availableRatios按相机能力裁剪`() {
        // 典型双比例机型：16:9 与 4:3 都有、无方形
        val typical = listOf(CameraSize(3840, 2160), CameraSize(1920, 1080), CameraSize(1440, 1080), CameraSize(1280, 720), CameraSize(640, 480))
        val r = TierSelector.availableRatios(typical)
        assertTrue(r.contains(org.lancam.stream.AspectRatio.R16_9))
        assertTrue(r.contains(org.lancam.stream.AspectRatio.R4_3))
        assertFalse(r.contains(org.lancam.stream.AspectRatio.R1_1))

        // 支持方形输出的机型（1:1 在容差内）
        val withSquare = typical + CameraSize(1080, 1080)
        assertTrue(TierSelector.availableRatios(withSquare).contains(org.lancam.stream.AspectRatio.R1_1))

        // 全部尺寸都不落在标准比例容差内的极端相机：兜底返回 16:9（引擎始终有可用比例）
        val oddOnly = listOf(CameraSize(1024, 600), CameraSize(768, 600))
        assertEquals(listOf(org.lancam.stream.AspectRatio.R16_9), TierSelector.availableRatios(oddOnly))
    }
}
