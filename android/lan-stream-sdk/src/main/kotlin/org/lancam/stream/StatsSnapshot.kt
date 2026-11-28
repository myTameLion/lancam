package org.lancam.stream

/**
 * 推流统计快照（1Hz 采样，StatsCollector 产出；契约 stats 消息字段一致）。
 */
data class StatsSnapshot(
    /** 编码输出帧率（fps），取 outbound-rtp framesPerSecond，无数据时为 0 */
    val encFps: Double,

    /** 发送码率（bps），取 outbound-rtp bytesSent 差分 */
    val bitrateBps: Double,

    /** 平均编码耗时（ms），取 outbound-rtp totalEncodeTime 差分 / 帧数差分 */
    val encodeMs: Double,

    /** 电池电量百分比（0~100），系统不可用时为 null（契约 batteryPct: number|null） */
    val batteryPct: Int?,

    /** 温度状态：none/light/moderate/severe（契约 thermal 枚举） */
    val thermal: String,

    /** 相机侧帧率（捕获帧率，与 encFps 对照排查掉帧） */
    val cameraFps: Double = 0.0,

    /** 采样时刻（毫秒，System.currentTimeMillis，便于调用方排序） */
    val timestampMs: Long = 0L,
)
