package org.lancam.stream.tier

import org.lancam.stream.AspectRatio
import org.lancam.stream.Tier
import org.lancam.stream.camera.CameraSize

/**
 * 档位选择器（F-SDK-02，D-011）。
 *
 * 纯 Kotlin、零 android 依赖，可 JVM 单测。
 * 输入：相机可用输出尺寸 + 编码器（MediaCodec AVC）最大分辨率 + 支持的最大帧率；
 * 输出：契约 tiers 表裁剪后的支持档位与默认档。
 *
 * 裁剪规则：
 * - 相机：存在输出尺寸 宽≥档位宽 且 高≥档位高（可按档位分辨率捕获）；
 * - 编码器：编码器最大 宽≥档位宽 且 高≥档位高；
 * - 帧率：maxFps ≥ 档位帧率（60 档需要设备支持 60）；
 * - 4K 档（2160p30/2160p60）以上三条全部通过才保留（契约"能力探测通过"）；
 * - 空能力：回落为仅默认 1080p30，保证引擎始终有可推流档位。
 */
object TierSelector {

    /** 探测结果：支持档位（按契约顺序）+ 默认档 */
    data class Selection(
        val supportedTiers: List<Tier>,
        val defaultTier: Tier,
    )

    /**
     * 能力探测主入口。
     *
     * @param cameraSizes 相机（待推流侧）可用的 SurfaceTexture 输出尺寸
     * @param encoderMaxWidth  MediaCodec AVC 编码器最大编码宽度
     * @param encoderMaxHeight MediaCodec AVC 编码器最大编码高度
     * @param maxFps 设备支持的连续最大帧率（相机 AE FPS Range 上限与编码器能力的交集）
     */
    fun select(
        cameraSizes: List<CameraSize>,
        encoderMaxWidth: Int,
        encoderMaxHeight: Int,
        maxFps: Int,
    ): Selection {
        val supported = Tier.entries.filter { tier -> isSupported(tier, cameraSizes, encoderMaxWidth, encoderMaxHeight, maxFps) }
        return if (supported.isEmpty()) {
            // 空能力：只保留默认档（契约兜底语义）
            Selection(listOf(Tier.DEFAULT), Tier.DEFAULT)
        } else {
            Selection(supported, defaultTier(supported))
        }
    }

    /** 单档位判定：相机尺寸 ∩ 编码器上限 ∩ 帧率 */
    fun isSupported(
        tier: Tier,
        cameraSizes: List<CameraSize>,
        encoderMaxWidth: Int,
        encoderMaxHeight: Int,
        maxFps: Int,
    ): Boolean {
        val cameraOk = cameraSizes.any { it.width >= tier.width && it.height >= tier.height }
        val encoderOk = encoderMaxWidth >= tier.width && encoderMaxHeight >= tier.height
        val fpsOk = maxFps >= tier.fps
        return cameraOk && encoderOk && fpsOk
    }

    /**
     * 默认档：契约 default=true 的 1080p30 优先；
     * 极端设备（不支持 1080p30）取支持列表中面积×帧率最小的档。
     */
    fun defaultTier(supported: List<Tier>): Tier {
        supported.firstOrNull { it.isDefault }?.let { return it }
        return supported.minByOrNull { it.width.toLong() * it.height * it.fps } ?: Tier.DEFAULT
    }

    /**
     * 处理 set-tier 控制指令（契约 payload.tier 为 TierLabel）：
     * - "auto" → 默认档（1080p30，回到自适应口径）；
     * - label 命中支持档位 → 该档；
     * - label 未命中支持档位（不支持/未知 label）→ null（调用方报 3001 且不应用）。
     */
    fun resolveSetTier(label: String, supported: List<Tier>): Tier? {
        if (label == AUTO_LABEL) return defaultTier(supported.ifEmpty { listOf(Tier.DEFAULT) })
        val tier = Tier.fromLabel(label) ?: return null
        return if (supported.contains(tier)) tier else null
    }

    /** set-tier 的 auto label（契约 tiers 表：回到默认 1080p30 且允许自适应） */
    const val AUTO_LABEL = "auto"

    // ───────────────────────── 画面比例（D-017，契约 1.1.0） ─────────────────────────

    /** 比例判定容差：相机输出尺寸的宽高比与目标比例差 ≤0.03 视为支持 */
    const val RATIO_TOLERANCE = 0.03

    /**
     * 可用比例：相机输出尺寸中存在该比例（容差内）的才可用。
     * 16:9 与 4:3 绝大多数机型都有；1:1 仅部分机型提供方形输出尺寸。
     */
    fun availableRatios(cameraSizes: List<CameraSize>): List<AspectRatio> {
        return AspectRatio.entries.filter { ratio ->
            val target = ratio.sw.toDouble() / ratio.sh
            cameraSizes.any {
                kotlin.math.abs(it.width.toDouble() / it.height - target) <= RATIO_TOLERANCE
            }
        }.ifEmpty { listOf(AspectRatio.R16_9) }
    }

    /**
     * 档位 × 比例 → 实际采集分辨率（高度保持档位高度，宽度=高×比例，取偶）。
     * 例如 1080p30 + 4:3 → 1440x1080；+ 1:1 → 1080x1080。
     */
    fun resolveRatioTarget(tier: Tier, ratio: AspectRatio): Pair<Int, Int> = ratio.resolve(tier.height)
}
