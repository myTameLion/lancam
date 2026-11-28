package org.lancam.stream.stats

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import org.lancam.stream.StatsSnapshot
import org.lancam.stream.camera.LanCamCapturer
import org.lancam.stream.peer.PeerManager

/**
 * 统计采集器（F-SDK-07）：1Hz。
 *
 * - PC.getStats：outbound-rtp 的 framesEncoded / framesPerSecond / bytesSent / targetBitrate /
 *   totalEncodeTime（聚合多观众 mesh：码率求和，帧率/编码耗时取首个活跃源）；
 * - 相机帧率：capturer 侧 1Hz 滑窗；
 * - 电量：BatteryManager BATTERY_PROPERTY_CAPACITY（不可用为 null，契约 batteryPct: number|null）；
 * - 温度：PowerManager.currentThermalStatus（API 29+）→ none|light|moderate|severe。
 *
 * 结果主线程回调 [onSnapshot]；推流中由引擎另行转发信令 stats 消息。
 */
class StatsCollector(
    context: Context,
    private val peerManager: PeerManager,
    private val capturer: LanCamCapturer,
    private val onSnapshot: (StatsSnapshot) -> Unit,
) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    private var running = false

    // 上一采样点的累计字节/时间（差分算码率）
    private var lastBytes = 0L
    private var lastBytesMs = 0L

    // 上一点累计编码时间与帧数（差分算平均编码耗时）
    private var lastEncodeTimeSec = 0.0
    private var lastFramesEncoded = 0L

    private val tick = Runnable { sample() }

    fun start() {
        if (running) return
        running = true
        main.post(tick)
    }

    fun stop() {
        running = false
        main.removeCallbacks(tick)
        lastBytes = 0; lastBytesMs = 0; lastEncodeTimeSec = 0.0; lastFramesEncoded = 0
    }

    private fun sample() {
        if (!running) return
        peerManager.collectStats { reports ->
            if (!running) return@collectStats
            val snapshot = buildSnapshot(reports)
            onSnapshot(snapshot)
            main.postDelayed(tick, 1000L)
        }
    }

    /** 从 getStats 报表（RTCStats）聚合出快照（主线程） */
    private fun buildSnapshot(stats: List<org.webrtc.RTCStats>): StatsSnapshot {
        var encFps = 0.0
        var bytesSentSum = 0L
        var encodeTimeSumSec = 0.0
        var framesEncodedSum = 0L
        var foundOutbound = false

        for (stat in stats) {
            if (stat.type != "outbound-rtp") continue
            val v = stat.members
            // 仅视频轨（跳过音频/聚合行）
            val kind = v["kind"] as? String
            if (kind != null && kind != "video") continue
            if (!foundOutbound) {
                encFps = (v["framesPerSecond"] as? Number)?.toDouble() ?: 0.0
                foundOutbound = true
            }
            bytesSentSum += (v["bytesSent"] as? Number)?.toLong() ?: 0L
            encodeTimeSumSec += (v["totalEncodeTime"] as? Number)?.toDouble() ?: 0.0
            framesEncodedSum += (v["framesEncoded"] as? Number)?.toLong() ?: 0L
        }

        // 码率差分
        val nowMs = System.currentTimeMillis()
        var bitrateBps = 0.0
        if (lastBytesMs > 0 && nowMs > lastBytesMs && bytesSentSum >= lastBytes) {
            bitrateBps = (bytesSentSum - lastBytes) * 1000.0 / (nowMs - lastBytesMs)
        }
        lastBytes = bytesSentSum
        lastBytesMs = nowMs

        // 平均编码耗时差分（ms/帧）
        var encodeMs = 0.0
        if (framesEncodedSum > lastFramesEncoded) {
            val dtSec = encodeTimeSumSec - lastEncodeTimeSec
            val dFrames = framesEncodedSum - lastFramesEncoded
            if (dtSec > 0 && dFrames > 0) encodeMs = dtSec * 1000.0 / dFrames
        }
        lastEncodeTimeSec = encodeTimeSumSec
        lastFramesEncoded = framesEncodedSum

        return StatsSnapshot(
            encFps = encFps,
            bitrateBps = bitrateBps,
            encodeMs = encodeMs,
            batteryPct = readBatteryPct(),
            thermal = readThermal(),
            cameraFps = capturer.currentFps(),
            timestampMs = nowMs,
        )
    }

    /** 电池百分比（0~100）；系统不可用/非法值返回 null */
    private fun readBatteryPct(): Int? {
        return try {
            val bm = appContext.getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
            val pct = bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            if (pct in 1..100) pct else null
        } catch (_: Exception) {
            null
        }
    }

    /** 温度状态映射（契约 thermal: none|light|moderate|severe） */
    private fun readThermal(): String {
        if (Build.VERSION.SDK_INT < 29) return "none"
        return try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return "none"
            when (pm.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "none"
                PowerManager.THERMAL_STATUS_LIGHT -> "light"
                PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
                else -> "severe" // SEVERE / CRITICAL / EMERGENCY
            }
        } catch (_: Exception) {
            "none"
        }
    }
}
