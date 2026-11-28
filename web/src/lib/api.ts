/**
 * HTTP 接口封装（契约 api.yaml http.endpoints）：
 * - GET /api/health   服务器健康
 * - GET /api/info     房间信息（不含配对码，D-016；lanHints 用于二维码）
 * - POST /api/room    claim 配对码（覆盖式）
 */

export interface HealthResp {
  ok: boolean
  uptimeSec: number
  pubCount: number
  viewerCount: number
  version: string
}

export interface InfoPublisher {
  id: string
  name: string
  connectedAt: string
}

export interface InfoResp {
  roomId: string
  protocolVersion: number
  startedAt: string
  publishers: InfoPublisher[]
  lanHints: { ipv4: string[]; httpPort: number }
}

export interface ClaimResp {
  ok: boolean
  code: string
}

async function getJson<T>(url: string): Promise<T> {
  const res = await fetch(url)
  if (!res.ok) throw new Error(`HTTP ${res.status}`)
  return (await res.json()) as T
}

export function fetchHealth(base = ''): Promise<HealthResp> {
  return getJson<HealthResp>(`${base}/api/health`)
}

export function fetchInfo(base = ''): Promise<InfoResp> {
  return getJson<InfoResp>(`${base}/api/info`)
}

export async function claimCode(code: string, base = ''): Promise<ClaimResp> {
  const res = await fetch(`${base}/api/room`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ action: 'claim', code }),
  })
  if (!res.ok) throw new Error(`HTTP ${res.status}`)
  return (await res.json()) as ClaimResp
}
