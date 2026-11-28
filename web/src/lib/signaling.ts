/**
 * 类型化 WebSocket 信令客户端（契约 api.yaml ws）：
 * - 连接后立即发 hello（5s 窗口内），viewer 角色
 * - 断线自动重连：指数退避 0.5s→2s 封顶，持续重试（F-NET-04，D-015 客户端凭 close 事件自恢复）
 * - 重连成功（hello→welcome）后由上层按本地机位列表重新 watch
 * - close code 4401/4403/4404 对应契约错误 1001/1003/1004：不自动重试（error-codes.md 处置）
 */
import type { ClientMessage, HelloMsg, ServerMessage } from './messages'
import { parseServerMessage } from './messages'

export type SignalStatus = 'connecting' | 'online' | 'reconnecting' | 'fatal'

export interface FatalInfo {
  closeCode: number
  text: string
}

export interface SignalingHandlers {
  /** 每次连接建立后发送 hello（回调式：便于 code/viewerId 动态变化） */
  hello: () => HelloMsg
  onMessage: (msg: ServerMessage) => void
  onStatus: (status: SignalStatus, info?: FatalInfo) => void
}

export const BASE_BACKOFF_MS = 500
export const MAX_BACKOFF_MS = 2000

/** 指数退避：第 n 次重连延迟 = 500ms * 2^(n-1)，封顶 2s（0.5s → 1s → 2s → 2s …） */
export function computeBackoffMs(attempt: number): number {
  const n = Math.max(1, Math.floor(attempt))
  return Math.min(BASE_BACKOFF_MS * 2 ** (n - 1), MAX_BACKOFF_MS)
}

/** 致命 close code：契约规定不自动重试（1001 配对码错 / 1003 版本不匹配 / 1004 容量满） */
export const FATAL_CLOSE_CODES: readonly number[] = [4401, 4403, 4404]

export function fatalCloseText(code: number): string {
  switch (code) {
    case 4401:
      return '配对码错误（可能已被其他观众覆盖）'
    case 4403:
      return '协议版本不匹配'
    case 4404:
      return '房间容量已满（观众上限 4）'
    default:
      return '连接被服务器关闭'
  }
}

/** 信令 WS 地址：与页面同源 /ws（dev 由 vite 代理，prod 由 server 托管） */
export function signalingUrl(): string {
  const proto = location.protocol === 'https:' ? 'wss:' : 'ws:'
  return `${proto}//${location.host}/ws`
}

/** 观众端 hello 构造（契约：随机 UUIDv4 + claim 得到的 code + name 默认 "Web 观众" + protoVersion:1） */
export function buildViewerHello(code: string, id: string, name = 'Web 观众'): HelloMsg {
  return { type: 'hello', role: 'viewer', code, id, name, protoVersion: 1 }
}

export class SignalingClient {
  private ws: WebSocket | null = null
  private attempt = 0
  private reconnectTimer: ReturnType<typeof setTimeout> | null = null
  private stopped = false

  constructor(
    private readonly url: string,
    private readonly handlers: SignalingHandlers,
  ) {}

  connect(): void {
    this.stopped = false
    this.attempt = 0
    this.open()
  }

  /** 主动关闭（页面卸载）：停止重连 */
  close(): void {
    this.stopped = true
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer)
      this.reconnectTimer = null
    }
    const ws = this.ws
    this.ws = null
    if (ws) {
      // 先摘掉 onclose，避免触发重连逻辑
      ws.onclose = null
      ws.onerror = null
      ws.onmessage = null
      try {
        ws.close()
      } catch {
        // 已关闭
      }
    }
  }

  /** 发送 C→S 消息；连接未就绪时返回 false（调用方决定是否提示） */
  send(msg: ClientMessage): boolean {
    const ws = this.ws
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify(msg))
      return true
    }
    return false
  }

  private open(): void {
    this.handlers.onStatus(this.attempt === 0 ? 'connecting' : 'reconnecting')
    let ws: WebSocket
    try {
      ws = new WebSocket(this.url)
    } catch {
      this.scheduleReconnect()
      return
    }
    this.ws = ws
    ws.onopen = () => {
      this.attempt = 0
      this.handlers.onStatus('online')
      // 契约：连接后 5s 内必须发 hello，否则 4400 关闭
      ws.send(JSON.stringify(this.handlers.hello()))
    }
    ws.onmessage = (ev: MessageEvent) => {
      const msg = parseServerMessage(typeof ev.data === 'string' ? ev.data : null)
      if (msg) this.handlers.onMessage(msg)
    }
    ws.onclose = (ev: CloseEvent) => {
      this.ws = null
      if (this.stopped) return
      if (FATAL_CLOSE_CODES.includes(ev.code)) {
        // 契约 error-codes.md：1001/1003/1004 不自动重试
        this.handlers.onStatus('fatal', { closeCode: ev.code, text: fatalCloseText(ev.code) })
        return
      }
      this.scheduleReconnect()
    }
    ws.onerror = () => {
      // close 事件必然跟随，统一交给 onclose 处理
    }
  }

  private scheduleReconnect(): void {
    if (this.stopped || this.reconnectTimer) return
    this.attempt++
    const delay = computeBackoffMs(this.attempt)
    this.handlers.onStatus('reconnecting')
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null
      this.open()
    }, delay)
  }
}
