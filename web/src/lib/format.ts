/**
 * 展示格式化纯函数（数值 → UI 文本）。
 */

export function fmtBitrate(bps: number | null): string {
  if (bps == null || !Number.isFinite(bps)) return '—'
  if (bps >= 1_000_000) return `${(bps / 1e6).toFixed(2)} Mbps`
  if (bps >= 1000) return `${(bps / 1e3).toFixed(1)} kbps`
  return `${Math.round(bps)} bps`
}

export function fmtNum(v: number | null, unit = ''): string {
  if (v == null || !Number.isFinite(v)) return '—'
  const s = Number.isInteger(v) ? String(v) : v.toFixed(1)
  return unit ? `${s} ${unit}` : s
}

/** 毫秒计时器显示：MM:SS.mmm（/timer 页，F-STAT-02） */
export function formatTimer(ms: number): string {
  const clamped = Math.max(0, ms)
  const m = Math.floor(clamped / 60000)
  const s = Math.floor((clamped % 60000) / 1000)
  const milli = Math.floor(clamped % 1000)
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}.${String(milli).padStart(3, '0')}`
}

export const THERMAL_TEXT: Record<string, string> = {
  none: '正常',
  light: '轻微发热',
  moderate: '中等发热',
  severe: '严重发热',
}

export const TIER_REASON_TEXT: Record<string, string> = {
  set: '手动设置',
  'abr-degrade': '自适应降档',
  'abr-recover': '自适应恢复',
  'camera-switch': '切换相机',
  reconnect: '重连',
}
