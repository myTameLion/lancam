package org.lancam.stream.camera

import org.lancam.stream.AspectRatio
import org.lancam.stream.tier.TierSelector
import kotlin.math.abs

/**
 * 相机输出尺寸选择（纯 Kotlin，可 JVM 单测；F-CAM-06 比例严格优先）。
 *
 * 规则：
 * 1. 目标比例容差内（TierSelector.RATIO_TOLERANCE）的尺寸里选面积最接近目标者——
 *    保证 16:9 档位选出 1920×1080/3840×2160，4:3 选出 1440×1080，杜绝"奇怪比例"；
 * 2. 无比例匹配时兜底：面积差主导 + 比例差重罚（0.5 权重）；
 * 3. 空列表回落目标尺寸本身（后续 createCaptureSession 会失败并走 3002 报错路径）。
 */
object SizeSelector {

    fun choose(sizes: List<CameraSize>, targetW: Int, targetH: Int, ratio: AspectRatio): CameraSize {
        if (sizes.isEmpty()) return CameraSize(targetW, targetH)
        val targetArea = targetW * targetH
        val targetRatioValue = targetW.toDouble() / targetH
        val tolerance = TierSelector.RATIO_TOLERANCE

        sizes
            .filter { abs(it.width.toDouble() / it.height - ratio.sw.toDouble() / ratio.sh) <= tolerance }
            .minByOrNull { abs(it.area - targetArea) }
            ?.let { return it }

        return sizes.minByOrNull { s ->
            val areaDiff = abs(s.area - targetArea)
            val ratioDiff = abs(s.width.toDouble() / s.height - targetRatioValue)
            areaDiff + (ratioDiff * targetArea * 0.5).toInt()
        } ?: sizes.first()
    }
}
