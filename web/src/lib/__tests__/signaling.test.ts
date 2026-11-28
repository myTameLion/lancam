import { describe, expect, it } from 'vitest'
import { buildViewerHello, computeBackoffMs, FATAL_CLOSE_CODES } from '../signaling'
import { isHello } from '../messages'

describe('computeBackoffMs（F-NET-04 指数退避：0.5s 起、2s 封顶）', () => {
  it('序列 500 → 1000 → 2000 → 2000 → …', () => {
    expect(computeBackoffMs(1)).toBe(500)
    expect(computeBackoffMs(2)).toBe(1000)
    expect(computeBackoffMs(3)).toBe(2000)
    expect(computeBackoffMs(4)).toBe(2000)
    expect(computeBackoffMs(50)).toBe(2000)
  })

  it('非法输入归一到第 1 次', () => {
    expect(computeBackoffMs(0)).toBe(500)
    expect(computeBackoffMs(-3)).toBe(500)
    expect(computeBackoffMs(1.9)).toBe(500)
  })
})

describe('buildViewerHello（viewer 角色握手）', () => {
  it('符合契约并通过 isHello 守卫', () => {
    const hello = buildViewerHello('123456', '3f2504e0-4f89-41d3-9a0c-0305e82c3301')
    expect(hello).toEqual({
      type: 'hello',
      role: 'viewer',
      code: '123456',
      id: '3f2504e0-4f89-41d3-9a0c-0305e82c3301',
      name: 'Web 观众',
      protoVersion: 1,
    })
    expect(isHello(hello)).toBe(true)
  })

  it('name 可覆盖且 ≤64 字符', () => {
    const hello = buildViewerHello('000000', '3f2504e0-4f89-41d3-9a0c-0305e82c3301', '会议室 A')
    expect(hello.name).toBe('会议室 A')
    expect(isHello(hello)).toBe(true)
  })
})

describe('致命 close code（契约：1001/1003/1004 不自动重试）', () => {
  it('包含 4401/4403/4404，不含 4400 与常规关闭', () => {
    expect(FATAL_CLOSE_CODES).toContain(4401)
    expect(FATAL_CLOSE_CODES).toContain(4403)
    expect(FATAL_CLOSE_CODES).toContain(4404)
    expect(FATAL_CLOSE_CODES).not.toContain(4400)
    expect(FATAL_CLOSE_CODES).not.toContain(1006)
  })
})
