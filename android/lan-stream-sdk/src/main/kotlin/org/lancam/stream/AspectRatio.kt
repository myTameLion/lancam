package org.lancam.stream

/**
 * 画面比例（D-017，契约 api.yaml ratios 表）。
 *
 * 采集分辨率解析规则（高度保持档位高度，宽度=高×比例）：
 * - 16:9 → 档位原生（1920×1080 / 3840×2160）；
 * - 4:3  → 1440×1080 / 2880×2160；
 * - 1:1  → 1080×1080 / 2160×2160。
 * 宽高取偶（编码器对齐要求）。可用性由相机输出尺寸能力探测（TierSelector.availableRatios）。
 */
enum class AspectRatio(val label: String, val sw: Int, val sh: Int) {
    R16_9("16:9", 16, 9),
    R4_3("4:3", 4, 3),
    R1_1("1:1", 1, 1);

    /** 按目标高度解析该比例的采集分辨率（宽高取偶） */
    fun resolve(targetHeight: Int): Pair<Int, Int> {
        val w = targetHeight * sw / sh
        return (w - w % 2) to (targetHeight - targetHeight % 2)
    }

    companion object {
        fun fromLabel(label: String?): AspectRatio? = entries.firstOrNull { it.label == label }
    }
}
