package org.lancam.stream

/**
 * 引擎事件监听（F-SDK-01）。
 *
 * 全部回调在主线程执行；实现方不得在回调内做阻塞操作。
 */
interface EngineListener {
    /** 状态变化（EngineState 全量流转） */
    fun onState(state: EngineState)

    /**
     * 1Hz 统计回调（预览阶段也会上报相机帧率；推流后含编码/码率）。
     */
    fun onStats(stats: StatsSnapshot)

    /**
     * 档位生效回调：手动 setTier 或降级/恢复后触发，
     * [reason] 取值契约 media-state.reason：set|abr-degrade|abr-recover|camera-switch|reconnect
     */
    fun onMediaState(tier: Tier, reason: String)

    /** 端内错误（3001~3003）；非致命错误后引擎可能自动回落，致命错误进入 ERROR 态 */
    fun onError(error: LanCamError)
}

/** 空实现，便于按需覆写 */
abstract class EngineListenerAdapter : EngineListener {
    override fun onState(state: EngineState) {}
    override fun onStats(stats: StatsSnapshot) {}
    override fun onMediaState(tier: Tier, reason: String) {}
    override fun onError(error: LanCamError) {}
}
