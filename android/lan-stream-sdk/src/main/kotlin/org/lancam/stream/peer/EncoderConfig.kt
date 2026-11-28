package org.lancam.stream.peer

import org.lancam.stream.Tier
import org.webrtc.RtpParameters
import org.webrtc.RtpSender
import org.webrtc.VideoSource

/**
 * 视频发送端编码参数（F-SDK-05，D-014）。
 *
 * - encodings[0].maxBitrateBps = 档位码率；
 * - degradationPreference = MAINTAIN_FRAMERATE（D-014：拥塞时保帧率降分辨率，帧率最后降）；
 * - minBitrateBps 为低水位（档位码率的 1/4），避免弱网下画质骤降；
 * - setTier → videoSource.adaptOutputFormat(w,h,fps) + 重设 sender 参数。
 */
object EncoderConfig {

    /** 最低码率水位系数：min = maxBitrate * 0.25，且不低于 200kbps */
    private const val MIN_BITRATE_RATIO = 0.25
    private const val MIN_BITRATE_FLOOR_BPS = 200_000

    /**
     * 对 [sender]（视频轨）应用档位编码参数。
     * 必须基于 getParameters() 返回值修改后回写（WebRTC Java API 约定）；
     * encodings 为 final 列表（底层可变），无编码项时补建一条（rid=null, active=true）。
     */
    fun configureSender(sender: RtpSender, tier: Tier) {
        val params = sender.parameters
        if (params.encodings.isEmpty()) {
            params.encodings.add(RtpParameters.Encoding(null, true, null))
        }
        val encoding = params.encodings[0]
        encoding.active = true
        encoding.maxBitrateBps = tier.bitrateBps
        encoding.minBitrateBps = minBitrateFor(tier)
        encoding.maxFramerate = tier.fps
        params.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
        sender.setParameters(params)
    }

    /** 档位对应的最小码率（低水位） */
    fun minBitrateFor(tier: Tier): Int =
        maxOf(MIN_BITRATE_FLOOR_BPS, (tier.bitrateBps * MIN_BITRATE_RATIO).toInt())

    /**
     * setTier 全量应用：
     * 1) 视频源 adaptOutputFormat（控制编码器输出 w×h@fps）；
     * 2) 重设 sender 编码参数（码率/帧率/降级偏好）。
     */
    fun applyTier(videoSource: VideoSource, sender: RtpSender?, tier: Tier) {
        videoSource.adaptOutputFormat(tier.width, tier.height, tier.fps)
        sender?.let { configureSender(it, tier) }
    }
}
