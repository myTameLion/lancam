package org.lancam.stream.camera

import kotlin.math.abs

/**
 * AE FPS Range 选择（纯 Kotlin，可 JVM 单测）。
 *
 * Camera2 的 CONTROL_AE_TARGET_FPS_RANGES 是若干 [下限,上限] 区间；
 * 固定档（lo==hi）能精确控帧率，在同等距离下优先——这是推流帧率稳定性的关键。
 */
object FpsRangePicker {

    /** 选择最接近 [targetFps] 的区间；[ranges] 为 (下限,上限) 对，空列表返回 null */
    fun pick(ranges: List<Pair<Int, Int>>, targetFps: Int): Pair<Int, Int>? {
        if (ranges.isEmpty()) return null
        return ranges.minByOrNull { (lo, hi) ->
            val dLo = abs(lo.coerceAtLeast(1) - targetFps)
            val dHi = abs(hi - targetFps)
            val fixedBonus = if (lo == hi) 0 else 1
            (dLo + dHi) * 10 + fixedBonus
        }
    }
}
