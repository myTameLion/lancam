package org.lancam.stream

/**
 * 推流档位（契约 api.yaml tiers 表，D-011）。
 *
 * label 全局唯一口径，与契约 tiers 表完全一致；
 * [Tier.AUTO] 仅用于 set-tier 控制指令（回到默认 1080p30 并允许 SDK 自适应），不参与能力探测。
 */
enum class Tier(
    /** 契约 tiers 表中的 label */
    val label: String,
    /** 编码宽度（px） */
    val width: Int,
    /** 编码高度（px） */
    val height: Int,
    /** 目标帧率（fps） */
    val fps: Int,
    /** 目标码率（bps） */
    val bitrateBps: Int,
    /** 是否为默认档（契约 default: true） */
    val isDefault: Boolean = false,
) {
    TIER_1080P30("1080p30", 1920, 1080, 30, 4_000_000, isDefault = true),
    TIER_1080P60("1080p60", 1920, 1080, 60, 8_000_000),
    TIER_1440P30("1440p30", 2560, 1440, 30, 10_000_000),
    TIER_2160P30("2160p30", 3840, 2160, 30, 20_000_000),
    TIER_2160P60("2160p60", 3840, 2160, 60, 35_000_000);

    companion object {
        /** 契约默认档：1080p30 */
        val DEFAULT: Tier = TIER_1080P30

        /** 按 label 查找档位；找不到返回 null（"auto" 亦无对应枚举项） */
        fun fromLabel(label: String): Tier? = entries.firstOrNull { it.label == label }
    }
}
