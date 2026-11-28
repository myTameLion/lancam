import { describe, expect, it } from 'vitest'
import { computeStats } from '../stats'
import type { ReportLike, StatsAccum } from '../stats'

/** 构造与 RTCStatsReport 兼容的 canned 报文（仅 forEach） */
function makeReport(entries: Record<string, unknown>[]): ReportLike {
  return {
    forEach(cb) {
      entries.forEach(cb)
    },
  }
}

const T0 = 1_000
const inbound = (over: Record<string, unknown> = {}): Record<string, unknown> => ({
  type: 'inbound-rtp',
  kind: 'video',
  bytesReceived: 0,
  ...over,
})

describe('computeStats', () => {
  it('首帧采样（无 prev）：码率/差分值为 null，静态字段正常', () => {
    const { stats, acc } = computeStats(
      null,
      makeReport([
        inbound({ bytesReceived: 1000, framesPerSecond: 30, packetsLost: 3, jitter: 0.02, frameWidth: 1920, frameHeight: 1080 }),
      ]),
      T0,
    )
    expect(stats.bitrateBps).toBeNull()
    expect(stats.fps).toBe(30)
    expect(stats.packetsLost).toBe(3)
    expect(stats.jitterMs).toBe(20)
    expect(stats.width).toBe(1920)
    expect(stats.height).toBe(1080)
    expect(acc.now).toBe(T0)
    expect(acc.bytesReceived).toBe(1000)
  })

  it('码率差分：1s 内 1000→2000 字节 = 8000 bps', () => {
    const prev: StatsAccum = { now: T0, bytesReceived: 1000, framesDecoded: null, jitterBufferDelay: null, jitterBufferEmittedCount: null }
    const { stats } = computeStats(
      prev,
      makeReport([inbound({ bytesReceived: 2000 })]),
      T0 + 1000,
    )
    expect(stats.bitrateBps).toBe(8000)
  })

  it('计数回退（流重建）→ 码率为 null', () => {
    const prev: StatsAccum = { now: T0, bytesReceived: 5000, framesDecoded: null, jitterBufferDelay: null, jitterBufferEmittedCount: null }
    const { stats } = computeStats(
      prev,
      makeReport([inbound({ bytesReceived: 100 })]),
      T0 + 1000,
    )
    expect(stats.bitrateBps).toBeNull()
  })

  it('缺 framesPerSecond 时用 framesDecoded 差分求帧率', () => {
    const prev: StatsAccum = { now: T0, bytesReceived: 0, framesDecoded: 60, jitterBufferDelay: null, jitterBufferEmittedCount: null }
    const { stats } = computeStats(
      prev,
      makeReport([inbound({ bytesReceived: 100, framesDecoded: 90 })]),
      T0 + 1000,
    )
    expect(stats.fps).toBe(30)
  })

  it('RTT 取 nominated/succeeded candidate-pair（秒→毫秒）', () => {
    const { stats } = computeStats(
      null,
      makeReport([
        { type: 'candidate-pair', state: 'succeeded', nominated: false, currentRoundTripTime: 0.012 },
        { type: 'candidate-pair', state: 'succeeded', nominated: true, currentRoundTripTime: 0.0035 },
        inbound({}),
      ]),
      T0,
    )
    expect(stats.rttMs).toBe(3.5)
  })

  it('无 candidate-pair 时 rttMs 为 null', () => {
    const { stats } = computeStats(null, makeReport([inbound({})]), T0)
    expect(stats.rttMs).toBeNull()
  })

  it('E2E 估算：优先增量 jitterBufferDelay/jitterBufferEmittedCount', () => {
    const prev: StatsAccum = { now: T0, bytesReceived: 0, framesDecoded: null, jitterBufferDelay: 1.0, jitterBufferEmittedCount: 100 }
    const { stats } = computeStats(
      prev,
      makeReport([inbound({ jitterBufferDelay: 1.5, jitterBufferEmittedCount: 150 })]),
      T0 + 1000,
    )
    // 增量 0.5s / 50 帧 = 10ms
    expect(stats.e2eEstimateMs).toBe(10)
  })

  it('E2E 估算：无可用增量时退回累计值', () => {
    const { stats } = computeStats(
      null,
      makeReport([inbound({ jitterBufferDelay: 0.4, jitterBufferEmittedCount: 40 })]),
      T0,
    )
    expect(stats.e2eEstimateMs).toBe(10)
  })

  it('忽略 audio inbound（V1 纯视频，D-007）', () => {
    const { stats } = computeStats(
      null,
      makeReport([
        inbound({ kind: 'audio', bytesReceived: 99999, frameWidth: 111 }),
        inbound({ bytesReceived: 10 }),
      ]),
      T0,
    )
    expect(stats.width).toBeNull()
    expect(stats.packetsLost).toBeNull()
  })

  it('多条 video inbound：取 bytesReceived 最大（活跃流）', () => {
    const { acc } = computeStats(
      null,
      makeReport([
        inbound({ bytesReceived: 100, frameWidth: 640, frameHeight: 360 }),
        inbound({ bytesReceived: 900, frameWidth: 1920, frameHeight: 1080 }),
      ]),
      T0,
    )
    expect(acc.bytesReceived).toBe(900)
    const { stats } = computeStats(
      null,
      makeReport([
        inbound({ bytesReceived: 900, frameWidth: 1920, frameHeight: 1080 }),
        inbound({ bytesReceived: 100, frameWidth: 640, frameHeight: 360 }),
      ]),
      T0,
    )
    expect(stats.width).toBe(1920)
    expect(stats.height).toBe(1080)
  })

  it('字段缺失/非法时不产生 NaN', () => {
    const prev: StatsAccum = { now: T0, bytesReceived: 100, framesDecoded: 10, jitterBufferDelay: 0.1, jitterBufferEmittedCount: 5 }
    const { stats } = computeStats(
      prev,
      makeReport([inbound({ bytesReceived: 'bad', framesPerSecond: NaN, jitter: 'x', frameWidth: 0 })]),
      T0 + 1000,
    )
    for (const v of Object.values(stats)) {
      if (v !== null) expect(Number.isFinite(v)).toBe(true)
    }
    expect(stats.bitrateBps).toBeNull()
    expect(stats.fps).toBeNull()
    expect(stats.jitterMs).toBeNull()
  })

  it('空报告 → 全 null', () => {
    const { stats } = computeStats(null, makeReport([]), T0)
    expect(stats.bitrateBps).toBeNull()
    expect(stats.fps).toBeNull()
    expect(stats.rttMs).toBeNull()
    expect(stats.packetsLost).toBeNull()
    expect(stats.jitterMs).toBeNull()
    expect(stats.e2eEstimateMs).toBeNull()
    expect(stats.width).toBeNull()
    expect(stats.height).toBeNull()
  })
})
