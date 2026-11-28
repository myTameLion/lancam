import { describe, expect, it } from 'vitest'
import { formatTimer, fmtBitrate, fmtNum } from '../format'
import { niceMax } from '../chart'

describe('formatTimer（/timer 页显示）', () => {
  it('格式 MM:SS.mmm', () => {
    expect(formatTimer(0)).toBe('00:00.000')
    expect(formatTimer(1)).toBe('00:00.001')
    expect(formatTimer(999)).toBe('00:00.999')
    expect(formatTimer(61_234)).toBe('01:01.234')
    expect(formatTimer(3_600_000 + 61_234)).toBe('61:01.234')
  })

  it('负数钳制为 0', () => {
    expect(formatTimer(-5)).toBe('00:00.000')
  })
})

describe('fmtBitrate / fmtNum', () => {
  it('码率单位自适应', () => {
    expect(fmtBitrate(null)).toBe('—')
    expect(fmtBitrate(500)).toBe('500 bps')
    expect(fmtBitrate(4000)).toBe('4.0 kbps')
    expect(fmtBitrate(4_000_000)).toBe('4.00 Mbps')
  })

  it('数值缺省显示 —', () => {
    expect(fmtNum(null, 'ms')).toBe('—')
    expect(fmtNum(Number.NaN)).toBe('—')
    expect(fmtNum(12.34, 'ms')).toBe('12.3 ms')
    expect(fmtNum(30, 'fps')).toBe('30 fps')
  })
})

describe('niceMax（曲线纵轴归整）', () => {
  it('归整到 1/2/5×10^n', () => {
    expect(niceMax(0)).toBe(1)
    expect(niceMax(0.8)).toBe(1)
    expect(niceMax(1.5)).toBe(2)
    expect(niceMax(3.7)).toBe(5)
    expect(niceMax(9)).toBe(10)
    expect(niceMax(12_000)).toBe(20_000)
    expect(niceMax(35_000_000)).toBe(50_000_000)
    expect(niceMax(Number.NaN)).toBe(1)
  })
})
