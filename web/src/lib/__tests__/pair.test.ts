import { describe, expect, it } from 'vitest'
import { buildPairUrl, randomPairCode } from '../pair'
import { randomUuid, isUuidV4 } from '../uuid'

describe('buildPairUrl（F-SIG-02 二维码内容）', () => {
  const hints = { ipv4: ['192.168.1.20', '10.0.0.5'], httpPort: 8080 }

  it('location.port 优先', () => {
    expect(buildPairUrl(hints, '123456', '8080')).toBe('lancam://pair?h=192.168.1.20&p=8080&c=123456')
  })

  it('location.port 为空（默认端口）时回退 lanHints.httpPort', () => {
    expect(buildPairUrl(hints, '654321', '')).toBe('lancam://pair?h=192.168.1.20&p=8080&c=654321')
  })

  it('取 ipv4 第一个', () => {
    expect(buildPairUrl(hints, '000001', '9000')).toBe('lancam://pair?h=192.168.1.20&p=9000&c=000001')
  })

  it('ipv4 为空时 host 为空串（不抛异常）', () => {
    expect(buildPairUrl({ ipv4: [], httpPort: 8080 }, '111111', '')).toBe('lancam://pair?h=&p=8080&c=111111')
  })
})

describe('randomPairCode（D-016 配对码）', () => {
  it('始终为 6 位数字字符串', () => {
    for (let i = 0; i < 200; i++) {
      const c = randomPairCode()
      expect(c).toMatch(/^[0-9]{6}$/)
    }
  })
})

describe('randomUuid（观众会话 id）', () => {
  it('生成 UUIDv4 形式且互不相同', () => {
    const a = randomUuid()
    const b = randomUuid()
    expect(isUuidV4(a)).toBe(true)
    expect(isUuidV4(b)).toBe(true)
    expect(a).not.toBe(b)
  })
})
