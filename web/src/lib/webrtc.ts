/**
 * 观众端 WebRTC 连接管理器：每发布者一条 PeerConnection（mesh 直连，D-010）。
 * 契约要点：
 * - offer 方恒为发布者（D-004）；iceServers: []（局域网 host-only，无 STUN/TURN）
 * - 已知 publisher 的重复 offer = 重协商 → 关闭旧 PC、新建 PC 应答
 * - 接收端 receiver.playoutDelayHint = 0（D-005，属性不存在时静默跳过）
 * - connectionState failed/disconnected → 自动重新 watch 该机位（发布者将重新 offer）
 * - 连续 ICE_FAIL_THRESHOLD 次失败 → 上报错误 2002（疑似 AP 隔离/UDP 被拦截）
 * - 2001 协商失败：关闭 PC 自动重新 watch 一次；再失败停止并报错（error-codes.md）
 */
import type { IceCandidatePayload } from './messages'

export type PcConnState = RTCPeerConnection['connectionState']

export interface ViewerNet {
  sendWatch(publisherId: string): void
  sendAnswer(publisherId: string, sdp: string): void
  sendIce(publisherId: string, candidate: IceCandidatePayload): void
}

export interface ViewerEvents {
  onStream(publisherId: string, stream: MediaStream): void
  onConnState(publisherId: string, state: PcConnState): void
  /** 连续失败达到阈值：2002 */
  onIceFailure(publisherId: string): void
  /** 2001：协商失败且自动重试一次后仍失败 → 停止 */
  onNegotiationFailure(publisherId: string): void
}

interface Conn {
  pc: RTCPeerConnection | null
  /** PC 就绪前到达的远端 candidate 队列 */
  pendingIce: IceCandidatePayload[]
  failCount: number
  answerFailCount: number
  renegotiateTimer: ReturnType<typeof setTimeout> | null
  statsTimer: ReturnType<typeof setInterval> | null
  sink: ((report: RTCStatsReport) => void) | null
}

export const ICE_FAIL_THRESHOLD = 3
export const RENEGOTIATE_DELAY_MS = 800
export const STATS_INTERVAL_MS = 1000

export class ViewerConnections {
  private conns = new Map<string, Conn>()

  constructor(
    private readonly net: ViewerNet,
    private readonly events: ViewerEvents,
  ) {}

  /** 请求观看 / 重协商（契约：watch → 服务端转发 → 发布者 createOffer） */
  watch(publisherId: string): void {
    this.net.sendWatch(publisherId)
  }

  /** 订阅该机位的 getStats 采样（1Hz）；sink 传 null 停止 */
  setStatsSink(publisherId: string, sink: ((report: RTCStatsReport) => void) | null): void {
    const conn = this.conn(publisherId)
    conn.sink = sink
    if (sink && !conn.statsTimer) {
      conn.statsTimer = setInterval(() => {
        void this.pollStats(conn)
      }, STATS_INTERVAL_MS)
    }
    if (!sink && conn.statsTimer) {
      clearInterval(conn.statsTimer)
      conn.statsTimer = null
    }
  }

  private async pollStats(conn: Conn): Promise<void> {
    const pc = conn.pc
    if (!conn.sink || !pc) return
    try {
      conn.sink(await pc.getStats())
    } catch {
      // PC 已关闭等：忽略本轮采样
    }
  }

  /**
   * 处理发布者 offer。
   * 契约：观众收到已知 publisher 的 offer 时必须关闭旧 PC、新建 PC 应答（重协商语义）。
   */
  async handleOffer(publisherId: string, sdp: string): Promise<void> {
    const conn = this.conn(publisherId)
    // 收到新 offer 说明发布者正在（重新）协商，取消挂起的重连尝试
    if (conn.renegotiateTimer) {
      clearTimeout(conn.renegotiateTimer)
      conn.renegotiateTimer = null
    }
    this.teardownPc(conn) // 重复 offer：关闭旧 PC 重建
    conn.answerFailCount = 0

    const pc = new RTCPeerConnection({ iceServers: [] }) // D-004
    conn.pc = pc

    pc.ontrack = (ev) => {
      const stream = ev.streams[0] ?? new MediaStream([ev.track])
      this.events.onStream(publisherId, stream)
    }
    pc.onicecandidate = (ev) => {
      const c = ev.candidate
      if (c && c.candidate) {
        this.net.sendIce(publisherId, {
          candidate: c.candidate,
          sdpMid: c.sdpMid,
          sdpMLineIndex: c.sdpMLineIndex ?? 0,
        })
      }
    }
    pc.onconnectionstatechange = () => this.handlePcState(publisherId, conn, pc)

    try {
      await pc.setRemoteDescription({ type: 'offer', sdp })
      this.applyLowDelayHints(pc) // D-005
      pc.addTransceiver('video', { direction: 'recvonly' })
      const answer = await pc.createAnswer()
      await pc.setLocalDescription(answer)
      this.net.sendAnswer(publisherId, pc.localDescription!.sdp)
      // 应答完成后冲积压的远端 candidate
      const queued = conn.pendingIce.splice(0)
      for (const cand of queued) await this.addRemoteIce(pc, cand)
    } catch (err) {
      console.warn('[webrtc] 媒体协商失败（2001）', publisherId, err)
      this.teardownPc(conn)
      conn.answerFailCount++
      if (conn.answerFailCount === 1) {
        // 契约 2001：关闭该 PC，自动重新 watch 一次
        this.net.sendWatch(publisherId)
      } else {
        // 再失败：停止并报错
        this.events.onNegotiationFailure(publisherId)
      }
    }
  }

  /** 远端 trickle ICE；PC 未就绪时先入队 */
  handleRemoteIce(publisherId: string, candidate: IceCandidatePayload): void {
    const conn = this.conn(publisherId)
    const pc = conn.pc
    if (!pc || !pc.remoteDescription) {
      conn.pendingIce.push(candidate)
      return
    }
    void this.addRemoteIce(pc, candidate)
  }

  private async addRemoteIce(pc: RTCPeerConnection, candidate: IceCandidatePayload): Promise<void> {
    try {
      if (!candidate.candidate) return // 空 candidate = end-of-candidates，无需 add
      await pc.addIceCandidate(new RTCIceCandidate(candidate))
    } catch {
      // 无效或过晚到达的 candidate：忽略
    }
  }

  private handlePcState(publisherId: string, conn: Conn, pc: RTCPeerConnection): void {
    const st = pc.connectionState
    this.events.onConnState(publisherId, st)
    if (st === 'connected') {
      conn.failCount = 0
      return
    }
    if (st === 'failed' || st === 'disconnected') {
      this.scheduleRenegotiate(publisherId, conn)
    }
  }

  /** failed/disconnected → 防抖后重新 watch（发布者重新 offer → 本类重建 PC） */
  private scheduleRenegotiate(publisherId: string, conn: Conn): void {
    if (conn.renegotiateTimer) return
    conn.failCount++
    if (conn.failCount >= ICE_FAIL_THRESHOLD) {
      // 连续 3 次失败 → 上报 2002（UI 显示 AP 隔离/UDP 拦截指引）
      this.events.onIceFailure(publisherId)
    }
    conn.renegotiateTimer = setTimeout(() => {
      conn.renegotiateTimer = null
      this.teardownPc(conn)
      this.net.sendWatch(publisherId)
    }, RENEGOTIATE_DELAY_MS)
  }

  /** 发布者离线：关闭 PC、清空队列（保留 sink 定时器由上层管理） */
  close(publisherId: string): void {
    const conn = this.conns.get(publisherId)
    if (!conn) return
    if (conn.renegotiateTimer) {
      clearTimeout(conn.renegotiateTimer)
      conn.renegotiateTimer = null
    }
    this.teardownPc(conn)
    conn.pendingIce = []
    conn.failCount = 0
    conn.answerFailCount = 0
  }

  dispose(): void {
    for (const [, conn] of this.conns) {
      if (conn.statsTimer) clearInterval(conn.statsTimer)
    }
    for (const [id] of this.conns) this.close(id)
    this.conns.clear()
  }

  private conn(id: string): Conn {
    let c = this.conns.get(id)
    if (!c) {
      c = {
        pc: null,
        pendingIce: [],
        failCount: 0,
        answerFailCount: 0,
        renegotiateTimer: null,
        statsTimer: null,
        sink: null,
      }
      this.conns.set(id, c)
    }
    return c
  }

  private teardownPc(conn: Conn): void {
    const pc = conn.pc
    if (!pc) return
    pc.onicecandidate = null
    pc.ontrack = null
    pc.onconnectionstatechange = null
    try {
      pc.close()
    } catch {
      // 已关闭
    }
    conn.pc = null
  }

  /** D-005：接收端最小化 jitter buffer（playoutDelayHint=0；不支持时静默跳过） */
  private applyLowDelayHints(pc: RTCPeerConnection): void {
    for (const receiver of pc.getReceivers()) {
      try {
        ;(receiver as unknown as { playoutDelayHint?: number }).playoutDelayHint = 0
      } catch {
        // 兼容不支持该属性的浏览器
      }
    }
  }
}
