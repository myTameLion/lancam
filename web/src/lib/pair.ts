/**
 * 配对辅助纯函数（契约 D-016：配对码由观众页生成并 claim）。
 * 二维码内容：lancam://pair?h=<lanHints.ipv4 第一个>&p=<端口>&c=<配对码>
 */

export interface LanHints {
  ipv4: string[]
  httpPort: number
}

/** 端口取 location.port，为空（默认端口）时回退 lanHints.httpPort */
export function buildPairUrl(lanHints: LanHints, code: string, locationPort: string): string {
  const host = lanHints.ipv4[0] ?? ''
  const port = locationPort !== '' ? locationPort : String(lanHints.httpPort)
  return `lancam://pair?h=${encodeURIComponent(host)}&p=${encodeURIComponent(port)}&c=${encodeURIComponent(code)}`
}

/** 生成 6 位数字配对码（/^[0-9]{6}$/，允许前导 0） */
export function randomPairCode(): string {
  const c = globalThis.crypto
  const bytes = new Uint8Array(6)
  if (c && typeof c.getRandomValues === 'function') {
    c.getRandomValues(bytes)
  } else {
    for (let i = 0; i < bytes.length; i++) bytes[i] = Math.floor(Math.random() * 256)
  }
  return Array.from(bytes, (b) => String(b % 10)).join('')
}
