/**
 * 统计提取纯函数（F-PLAY-03 / F-STAT-01）。
 * 从 RTCStatsReport 提取并跨采样差分：码率/帧率/RTT/丢包/jitter/E2E 估算/分辨率。
 * 设计为无浏览器依赖：入参是结构化对象（ReportLike 与 RTCStatsReport 的 forEach 兼容），Node 环境可单测。
 *
 * 口径（契约 api.yaml validation / 功能清单 F-PLAY-03）：
 * - inbound-rtp: bytesReceived / framesPerSecond / frameWidth / frameHeight / packetsLost / jitter /
 *                jitterBufferDelay + jitterBufferEmittedCount（E2E 估算 = 延迟 / 出帧数）
 * - candidate-pair: currentRoundTripTime
 */

export interface StatsSnapshot {
  bitrateBps: number | null
  fps: number | null
  rttMs: number | null
  packetsLost: number | null
  jitterMs: number | null
  e2eEstimateMs: number | null
  width: number | null
  height: number | null
}

/** 上一次采样的累计量（用于差分），由本函数返回并在下次调用时回传 */
export interface StatsAccum {
  now: number
  bytesReceived: number
  framesDecoded: number | null
  jitterBufferDelay: number | null
  jitterBufferEmittedCount: number | null
}

/** 与 RTCStatsReport 兼容的最小结构 */
export interface ReportLike {
  forEach(callback: (entry: any) => void): void
}

export interface ComputeStatsResult {
  stats: StatsSnapshot
  acc: StatsAccum
}

const EMPTY_STATS: StatsSnapshot = {
  bitrateBps: null,
  fps: null,
  rttMs: null,
  packetsLost: null,
  jitterMs: null,
  e2eEstimateMs: null,
  width: null,
  height: null,
}

export function computeStats(prev: StatsAccum | null, report: ReportLike, now: number): ComputeStatsResult {
  let inbound: any = null
  let pair: any = null
  let pairScore = -1

  report.forEach((entry: any) => {
    if (!entry || typeof entry !== 'object') return
    if (entry.type === 'inbound-rtp' && !entry.isRemote) {
      const kind = entry.kind ?? entry.mediaType ?? 'video'
      if (kind === 'audio') return // V1 纯视频（D-007）
      // 重协商后可能出现多条 inbound-rtp：取 bytesReceived 最大（活跃流）
      if (!inbound || (entry.bytesReceived ?? 0) > (inbound.bytesReceived ?? 0)) inbound = entry
    }
    if (entry.type === 'candidate-pair' && typeof entry.currentRoundTripTime === 'number') {
      // 优先 nominated / succeeded 的配对
      const score = (entry.nominated ? 2 : 0) + (entry.state === 'succeeded' ? 1 : 0)
      if (score > pairScore) {
        pairScore = score
        pair = entry
      }
    }
  })

  const dtSec = prev && now > prev.now ? (now - prev.now) / 1000 : 0

  // 码率：bytesReceived 差分；计数回退（流重建）时不计算
  let bitrateBps: number | null = null
  if (inbound && prev && dtSec > 0 && typeof inbound.bytesReceived === 'number') {
    if (inbound.bytesReceived >= prev.bytesReceived) {
      bitrateBps = Math.round(((inbound.bytesReceived - prev.bytesReceived) * 8) / dtSec)
    }
  }

  // 帧率：优先 framesPerSecond；缺失时用 framesDecoded 差分
  let fps: number | null = null
  if (inbound && typeof inbound.framesPerSecond === 'number' && Number.isFinite(inbound.framesPerSecond)) {
    fps = Math.round(inbound.framesPerSecond * 10) / 10
  } else if (
    inbound &&
    prev &&
    prev.framesDecoded !== null &&
    dtSec > 0 &&
    typeof inbound.framesDecoded === 'number' &&
    inbound.framesDecoded >= prev.framesDecoded
  ) {
    fps = Math.round(((inbound.framesDecoded - prev.framesDecoded) / dtSec) * 10) / 10
  }

  const rttMs =
    pair && typeof pair.currentRoundTripTime === 'number'
      ? Math.round(pair.currentRoundTripTime * 1000 * 10) / 10
      : null

  const packetsLost =
    inbound && typeof inbound.packetsLost === 'number' && Number.isFinite(inbound.packetsLost)
      ? inbound.packetsLost
      : null

  const jitterMs =
    inbound && typeof inbound.jitter === 'number' && Number.isFinite(inbound.jitter)
      ? Math.round(inbound.jitter * 1000 * 10) / 10
      : null

  // E2E 估算：jitterBufferDelay / jitterBufferEmittedCount；优先增量（更贴近当前网络），退回累计
  let e2eEstimateMs: number | null = null
  const jbd = inbound && typeof inbound.jitterBufferDelay === 'number' ? inbound.jitterBufferDelay : null
  const jbec =
    inbound && typeof inbound.jitterBufferEmittedCount === 'number' ? inbound.jitterBufferEmittedCount : null
  if (jbd !== null && jbec !== null) {
    if (
      prev &&
      prev.jitterBufferDelay !== null &&
      prev.jitterBufferEmittedCount !== null &&
      jbd > prev.jitterBufferDelay &&
      jbec > prev.jitterBufferEmittedCount
    ) {
      e2eEstimateMs = Math.round(((jbd - prev.jitterBufferDelay) / (jbec - prev.jitterBufferEmittedCount)) * 1000 * 10) / 10
    }
    if (e2eEstimateMs === null && jbec > 0) {
      e2eEstimateMs = Math.round((jbd / jbec) * 1000 * 10) / 10
    }
  }

  const width = inbound && typeof inbound.frameWidth === 'number' ? inbound.frameWidth : null
  const height = inbound && typeof inbound.frameHeight === 'number' ? inbound.frameHeight : null

  const acc: StatsAccum = {
    now,
    bytesReceived:
      inbound && typeof inbound.bytesReceived === 'number' ? inbound.bytesReceived : (prev?.bytesReceived ?? 0),
    framesDecoded:
      inbound && typeof inbound.framesDecoded === 'number' ? inbound.framesDecoded : (prev?.framesDecoded ?? null),
    jitterBufferDelay: jbd ?? prev?.jitterBufferDelay ?? null,
    jitterBufferEmittedCount: jbec ?? prev?.jitterBufferEmittedCount ?? null,
  }

  return {
    stats: { ...EMPTY_STATS, bitrateBps, fps, rttMs, packetsLost, jitterMs, e2eEstimateMs, width, height },
    acc,
  }
}
