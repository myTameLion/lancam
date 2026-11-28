import { describe, expect, it } from 'vitest'
import { parseServerMessage } from '../messages'
import {
  isControlAck,
  isHello,
  isIceIn,
  isMediaState,
  isOffer,
  isPublisherJoined,
  isPublisherLeft,
  isStats,
  isWelcome,
} from '../messages'

const UUID = '3f2504e0-4f89-41d3-9a0c-0305e82c3301'

describe('parseServerMessage（S→C 消息类型守卫）', () => {
  it('welcome：合法消息解析通过', () => {
    const m = parseServerMessage(
      JSON.stringify({
        type: 'welcome',
        roomId: 'default',
        protoVersion: 1,
        publishers: [{ id: UUID, name: 'Mi 14', connectedAt: '2026-11-28T00:00:00.000Z' }],
        viewerCount: 1,
      }),
    )
    expect(m).not.toBeNull()
    expect(isWelcome(m)).toBe(true)
    if (m && m.type === 'welcome') {
      expect(m.roomId).toBe('default')
      expect(m.publishers).toHaveLength(1)
    }
  })

  it('error：code+message', () => {
    const m = parseServerMessage(JSON.stringify({ type: 'error', code: 1001, message: '配对码错误' }))
    expect(m?.type).toBe('error')
    if (m && m.type === 'error') {
      expect(m.code).toBe(1001)
      expect(m.message).toBe('配对码错误')
    }
  })

  it('publisher-joined / publisher-left', () => {
    const j = parseServerMessage(JSON.stringify({ type: 'publisher-joined', id: UUID, name: 'Mi 14', connectedAt: 'x' }))
    expect(isPublisherJoined(j)).toBe(true)
    const l = parseServerMessage(JSON.stringify({ type: 'publisher-left', id: UUID, reason: 'bye' }))
    expect(isPublisherLeft(l)).toBe(true)
    const badLeft = parseServerMessage(JSON.stringify({ type: 'publisher-left', id: UUID, reason: 'other' }))
    expect(badLeft).toBeNull()
  })

  it('offer：from + sdp', () => {
    const m = parseServerMessage(JSON.stringify({ type: 'offer', from: UUID, sdp: 'v=0...' }))
    expect(isOffer(m)).toBe(true)
    // 缺 sdp → null
    expect(parseServerMessage(JSON.stringify({ type: 'offer', from: UUID }))).toBeNull()
  })

  it('ice：from + candidate（sdpMid 可为 null）', () => {
    const m = parseServerMessage(
      JSON.stringify({
        type: 'ice',
        from: UUID,
        candidate: { candidate: 'candidate:1 udp 1 1.2.3.4 5 typ host', sdpMid: null, sdpMLineIndex: 0 },
      }),
    )
    expect(isIceIn(m)).toBe(true)
    // C→S 形状（带 to）对观众端非法 → null
    expect(
      parseServerMessage(JSON.stringify({ type: 'ice', to: UUID, candidate: { candidate: 'x', sdpMid: '0', sdpMLineIndex: 0 } })),
    ).toBeNull()
  })

  it('control-ack：action 合法、message 可缺省', () => {
    const m = parseServerMessage(JSON.stringify({ type: 'control-ack', from: UUID, action: 'zoom', ok: true }))
    expect(isControlAck(m)).toBe(true)
    const bad = parseServerMessage(JSON.stringify({ type: 'control-ack', from: UUID, action: 'fly', ok: true }))
    expect(bad).toBeNull()
  })

  it('stats：batteryPct 可 null、thermal 枚举', () => {
    const m = parseServerMessage(
      JSON.stringify({ type: 'stats', from: UUID, encFps: 30, bitrateBps: 4000000, encodeMs: 8, batteryPct: null, thermal: 'light' }),
    )
    expect(isStats(m)).toBe(true)
    const bad = parseServerMessage(
      JSON.stringify({ type: 'stats', from: UUID, encFps: 30, bitrateBps: 4000000, encodeMs: 8, batteryPct: null, thermal: 'hot' }),
    )
    expect(bad).toBeNull()
  })

  it('media-state：tier + reason 枚举', () => {
    const m = parseServerMessage(
      JSON.stringify({
        type: 'media-state',
        from: UUID,
        tier: { width: 1920, height: 1080, fps: 30, bitrateBps: 4000000, label: '1080p30' },
        reason: 'set',
      }),
    )
    expect(isMediaState(m)).toBe(true)
    const bad = parseServerMessage(
      JSON.stringify({
        type: 'media-state',
        from: UUID,
        tier: { width: 1920, height: 1080, fps: 30, bitrateBps: 4000000, label: '1080p30' },
        reason: 'magic',
      }),
    )
    expect(bad).toBeNull()
  })

  it('未知 type / 非法 JSON / 非对象 → null（前向兼容静默忽略）', () => {
    expect(parseServerMessage(JSON.stringify({ type: 'future-msg', x: 1 }))).toBeNull()
    expect(parseServerMessage('not-json{')).toBeNull()
    expect(parseServerMessage(null)).toBeNull()
    expect(parseServerMessage(123)).toBeNull()
  })

  it('字段类型错误 → null', () => {
    expect(parseServerMessage(JSON.stringify({ type: 'welcome', roomId: 1, protoVersion: 1, publishers: [], viewerCount: 0 }))).toBeNull()
    expect(parseServerMessage(JSON.stringify({ type: 'welcome', roomId: 'default', protoVersion: 2, publishers: [], viewerCount: 0 }))).toBeNull()
    expect(parseServerMessage(JSON.stringify({ type: 'offer', from: 42, sdp: 'v=0' }))).toBeNull()
  })
})

describe('isHello（C→S hello 守卫）', () => {
  it('合法 viewer hello', () => {
    expect(
      isHello({ type: 'hello', role: 'viewer', code: '123456', id: UUID, name: 'Web 观众', protoVersion: 1 }),
    ).toBe(true)
  })

  it('code 非 6 位数字 / id 非 UUIDv4 / protoVersion ≠ 1 / name 过长 → false', () => {
    expect(isHello({ type: 'hello', role: 'viewer', code: '12345', id: UUID, name: 'n', protoVersion: 1 })).toBe(false)
    expect(isHello({ type: 'hello', role: 'viewer', code: '12a456', id: UUID, name: 'n', protoVersion: 1 })).toBe(false)
    expect(isHello({ type: 'hello', role: 'viewer', code: '123456', id: 'not-a-uuid', name: 'n', protoVersion: 1 })).toBe(false)
    expect(isHello({ type: 'hello', role: 'viewer', code: '123456', id: UUID, name: 'n', protoVersion: 2 })).toBe(false)
    expect(isHello({ type: 'hello', role: 'viewer', code: '123456', id: UUID, name: 'x'.repeat(65), protoVersion: 1 })).toBe(false)
    expect(isHello({ type: 'hello', role: 'publisher', code: '123456', id: UUID, name: 'Mi 14', protoVersion: 1 })).toBe(true)
  })
})
