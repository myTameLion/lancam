/**
 * LanCamStore：观众端全局编排（HTTP claim/info/health + WS 信令 + WebRTC + UI 状态）。
 * 组件保持薄壳，业务逻辑集中在此；页面加载即 init()（幂等）。
 *
 * 关键流程（契约 api.yaml）：
 * 1. 加载即生成 6 位配对码并 POST /api/room claim（覆盖式，D-016）
 * 2. claim 成功后拉 /api/info（二维码用 lanHints）、5s 轮询 /api/health、建立 WS 并发 hello
 * 3. welcome 同步发布者列表并逐个 watch；publisher-joined 自动 watch；publisher-left 标记离线
 *    并保留 10s 再移除（F-PLAY-06）
 * 4. 激活机位仅是展示切换，不触发重协商（D-010）；反向控制仅发给激活机位（F-PLAY-05）
 */
import { markRaw, reactive } from 'vue'
import { claimCode, fetchHealth, fetchInfo } from './api'
import type { HealthResp, InfoResp } from './api'
import type { ControlAction, ControlPayload, ServerMessage, TierLabel, Thermal } from './messages'
import { randomUuid } from './uuid'
import { randomPairCode } from './pair'
import { buildViewerHello, signalingUrl, SignalingClient } from './signaling'
import type { SignalStatus } from './signaling'
import { ViewerConnections } from './webrtc'
import { computeStats } from './stats'
import type { ReportLike, StatsAccum, StatsSnapshot } from './stats'

export interface PubStatsView {
  encFps: number
  bitrateBps: number
  encodeMs: number
  batteryPct: number | null
  thermal: Thermal
}

export interface HistoryPoint {
  t: number
  bitrateBps: number
  fps: number
}

export type BannerKind = 'signal' | 'ice' | 'server' | 'claim' | 'nego' | 'fatal'

export interface Banner {
  id: number
  kind: BannerKind
  code: number
  text: string
  detail: string
  dismissible: boolean
}

export interface Toast {
  id: number
  ok: boolean
  text: string
  key: string
}

export interface CameraState {
  id: string
  name: string
  online: boolean
  tierLabel: string | null
  tierReason: string | null
  connState: string
  /** E2E 延迟估算（jitterBufferDelay 口径），用于机位卡延迟 chip */
  e2eMs: number | null
  /** 首帧是否已起播（play 事件），控制"点击开始"覆盖层 */
  playing: boolean
  /** markRaw 的 MediaStream（避免被 reactive 代理破坏内部槽位） */
  stream: MediaStream | null
  localStats: StatsSnapshot | null
  pubStats: PubStatsView | null
  history: HistoryPoint[]
  offlineAt: number | null
}

interface StoreState {
  booted: boolean
  roomCode: string | null
  viewerId: string
  info: InfoResp | null
  signal: SignalStatus
  fatalText: string | null
  health: HealthResp | null
  healthError: boolean
  cameras: CameraState[]
  activeId: string | null
  banners: Banner[]
  toasts: Toast[]
  sidebarOpen: boolean
  fit: 'contain' | 'cover'
  torch: boolean
  zoom: number
}

const CLAIM_RETRY_MS = 2000
const HEALTH_POLL_MS = 5000
const OFFLINE_KEEP_MS = 10_000 // F-PLAY-06：离线保留 10s 再移除
const ZOOM_THROTTLE_MS = 200
const TOAST_MS = 3000

export const ACTION_NAMES: Record<string, string> = {
  'switch-camera': '翻转相机',
  torch: '补光',
  zoom: '变焦',
  'set-tier': '切换档位',
}

function noop(): void {
  /* 静默 */
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

export class LanCamStore {
  readonly s = reactive<StoreState>({
    booted: false,
    roomCode: null,
    viewerId: '',
    info: null,
    signal: 'connecting',
    fatalText: null,
    health: null,
    healthError: false,
    cameras: [],
    activeId: null,
    banners: [],
    toasts: [],
    sidebarOpen: true,
    fit: 'contain',
    torch: false,
    zoom: 1,
  })

  private sig: SignalingClient | null = null
  private webrtc: ViewerConnections | null = null
  private accs = new Map<string, StatsAccum>()
  private videoEls = new Map<string, HTMLVideoElement>()
  private toastTimers = new Map<number, ReturnType<typeof setTimeout>>()
  private healthTimer: ReturnType<typeof setInterval> | null = null
  private seq = 0
  private lastZoomSent = 0
  private zoomTrailTimer: ReturnType<typeof setTimeout> | null = null

  /** 页面加载入口（幂等；main.ts 调用一次） */
  init(): void {
    if (this.s.booted) return
    this.s.booted = true
    this.s.viewerId = randomUuid() // 观众 id：会话内 UUIDv4（glossary）
    this.webrtc = new ViewerConnections(
      {
        sendWatch: (id) => {
          this.sig?.send({ type: 'watch', publisherId: id })
        },
        sendAnswer: (id, sdp) => {
          this.sig?.send({ type: 'answer', to: id, sdp })
        },
        sendIce: (id, candidate) => {
          this.sig?.send({ type: 'ice', to: id, candidate })
        },
      },
      {
        onStream: (id, stream) => this.setStream(id, stream),
        onConnState: (id, st) => this.onConnState(id, st),
        onIceFailure: () => this.onIceFailure(),
        onNegotiationFailure: () => {
          const b = this.pushBanner({
            kind: 'nego',
            code: 2001,
            text: '媒体协商失败（2001）',
            detail: '已停止自动重试该机位，请检查手机端推流状态后刷新页面。',
            dismissible: true,
          })
          this.autoDismiss(b.id)
        },
      },
    )
    window.addEventListener('beforeunload', () => {
      this.sig?.send({ type: 'bye' }) // 契约 bye：服务端广播 left 并关闭
      this.sig?.close()
    })
    void this.claimLoop()
  }

  // ───────────────────── 配对（D-016） ─────────────────────
  private async claimLoop(): Promise<void> {
    const code = randomPairCode()
    this.s.roomCode = code
    for (;;) {
      try {
        const resp = await claimCode(code)
        if (resp.ok) {
          this.removeBanner('claim')
          this.afterClaim()
          return
        }
        this.pushBanner({ kind: 'claim', code: 0, text: '配对码注册被拒绝，正在重试…', dismissible: false })
      } catch {
        this.pushBanner({
          kind: 'claim',
          code: -1,
          text: '无法连接服务器，正在重试…',
          detail: '请确认 LanCam server 已在本机 8080 端口运行。',
          dismissible: false,
        })
      }
      await sleep(CLAIM_RETRY_MS)
    }
  }

  private afterClaim(): void {
    void this.refreshInfo()
    this.startHealthPoll()
    this.sig = new SignalingClient(signalingUrl(), {
      hello: () => buildViewerHello(this.s.roomCode ?? '', this.s.viewerId),
      onMessage: (m) => this.onSignalMessage(m),
      onStatus: (st, info) => this.onSignalStatus(st, info),
    })
    this.sig.connect()
  }

  private async refreshInfo(): Promise<void> {
    try {
      this.s.info = await fetchInfo()
    } catch {
      // 下一轮健康检查 / 重连后再取
    }
  }

  private startHealthPoll(): void {
    const tick = async (): Promise<void> => {
      try {
        this.s.health = await fetchHealth()
        this.s.healthError = false
      } catch {
        this.s.healthError = true
      }
    }
    void tick()
    this.healthTimer = setInterval(() => {
      void tick()
    }, HEALTH_POLL_MS)
  }

  // ───────────────────── 信令 ─────────────────────
  private onSignalStatus(st: SignalStatus, info?: { closeCode: number; text: string }): void {
    this.s.signal = st
    if (st === 'online') {
      this.removeBanner('signal')
      this.removeBanner('claim')
    } else if (st === 'reconnecting') {
      this.pushBanner({ kind: 'signal', code: 0, text: '信令连接断开，正在自动重连…', dismissible: false })
    } else if (st === 'fatal') {
      this.removeBanner('signal')
      this.s.fatalText = info?.text ?? '连接已终止'
      this.pushBanner({
        kind: 'fatal',
        code: info?.closeCode ?? 0,
        text: this.s.fatalText,
        detail: '请刷新页面重新配对。',
        dismissible: false,
      })
    }
  }

  private onSignalMessage(m: ServerMessage): void {
    switch (m.type) {
      case 'welcome':
        // 首连与每次重连后：同步发布者列表，并按本地机位列表重新 watch（F-NET-04）
        this.syncPublishers(m.publishers)
        break
      case 'publisher-joined':
        this.upsertCamera(m.id, m.name, true)
        this.webrtc?.watch(m.id) // 新发布者自动 watch 并入列
        break
      case 'publisher-left':
        this.markOffline(m.id)
        break
      case 'offer':
        void this.webrtc?.handleOffer(m.from, m.sdp)
        break
      case 'ice':
        this.webrtc?.handleRemoteIce(m.from, m.candidate)
        break
      case 'control-ack': {
        const name = ACTION_NAMES[m.action] ?? m.action
        const suffix = m.message ? `：${m.message}` : ''
        this.addToast(m.ok, `${name}${m.ok ? '成功' : '失败'}${suffix}`, `ack:${m.action}`)
        break
      }
      case 'stats': {
        const cam = this.cam(m.from)
        if (cam) {
          cam.pubStats = {
            encFps: m.encFps,
            bitrateBps: m.bitrateBps,
            encodeMs: m.encodeMs,
            batteryPct: m.batteryPct,
            thermal: m.thermal,
          }
        }
        break
      }
      case 'media-state': {
        const cam = this.cam(m.from)
        if (cam) {
          cam.tierLabel = m.tier.label
          cam.tierReason = m.reason
        }
        break
      }
      case 'error':
        this.onServerError(m.code, m.message)
        break
      case 'viewer-joined':
      case 'viewer-left':
        // 观众端不接收（S→publishers），防御性忽略
        break
    }
  }

  private onServerError(code: number, message: string): void {
    // 契约 1002：忽略该条并刷新本地房间状态，不关闭连接
    if (code === 1002) {
      void this.refreshInfo()
      return
    }
    const b = this.pushBanner({
      kind: 'server',
      code,
      text: `服务器错误 ${code}`,
      detail: message,
      dismissible: true,
    })
    this.autoDismiss(b.id)
  }

  private syncPublishers(list: { id: string; name: string; connectedAt: string }[]): void {
    for (const p of list) this.upsertCamera(p.id, p.name, true)
    this.watchAllOnline()
  }

  private watchAllOnline(): void {
    for (const c of this.s.cameras) {
      if (c.online) this.webrtc?.watch(c.id)
    }
  }

  // ───────────────────── 机位 ─────────────────────
  cam(id: string): CameraState | null {
    return this.s.cameras.find((c) => c.id === id) ?? null
  }

  activeCam(): CameraState | null {
    return this.s.activeId ? this.cam(this.s.activeId) : null
  }

  private upsertCamera(id: string, name: string, online: boolean): CameraState {
    let c = this.cam(id)
    if (!c) {
      c = reactive<CameraState>({
        id,
        name,
        online,
        tierLabel: null,
        tierReason: null,
        connState: 'idle',
        e2eMs: null,
        playing: false,
        stream: null,
        localStats: null,
        pubStats: null,
        history: [],
        offlineAt: null,
      })
      this.s.cameras.push(c)
      if (!this.s.activeId) this.s.activeId = id
      this.webrtc?.setStatsSink(id, (report) => this.onStatsReport(id, report))
    } else {
      c.name = name
      if (online && !c.online) {
        c.online = true // 发布者重连（同 id 再 hello）
        c.offlineAt = null
      }
    }
    return c
  }

  private markOffline(id: string): void {
    const c = this.cam(id)
    if (!c) return
    c.online = false
    const ts = Date.now()
    c.offlineAt = ts
    this.webrtc?.close(id) // 关闭 PC；发布者重连后凭 publisher-joined 自动重新 watch
    setTimeout(() => {
      const cur = this.cam(id)
      if (cur && !cur.online && cur.offlineAt === ts) this.removeCamera(id) // 离线保留 10s（F-PLAY-06）
    }, OFFLINE_KEEP_MS)
  }

  private removeCamera(id: string): void {
    const i = this.s.cameras.findIndex((c) => c.id === id)
    if (i >= 0) this.s.cameras.splice(i, 1)
    this.accs.delete(id)
    this.videoEls.delete(id)
    this.webrtc?.setStatsSink(id, null)
    this.webrtc?.close(id)
    if (this.s.activeId === id) {
      const next = this.s.cameras.find((c) => c.online) ?? this.s.cameras[0] ?? null
      this.s.activeId = next ? next.id : null
    }
  }

  /** 切换激活机位：仅切显示，不重协商（D-010） */
  setActive(id: string): void {
    this.s.activeId = id
  }

  // ───────────────────── WebRTC 回调 ─────────────────────
  private setStream(id: string, stream: MediaStream): void {
    const c = this.upsertCamera(id, id, true)
    c.stream = markRaw(stream) // MediaStream 不可代理（内部槽位），必须 markRaw
    c.playing = false
    const el = this.videoEls.get(id)
    if (el) {
      el.srcObject = stream
      void el.play().catch(noop) // autoplay 失败时覆盖层仍可见（F-PLAY-02）
    }
  }

  private onConnState(id: string, st: string): void {
    const c = this.cam(id)
    if (!c) return
    c.connState = st
    if (st === 'connected') this.removeBanner('ice') // 恢复连接 → 清除 2002 横幅
  }

  private onIceFailure(): void {
    this.pushBanner({
      kind: 'ice',
      code: 2002,
      text: '画面连接失败：疑似路由器 AP 隔离或 UDP 被拦截（2002）',
      detail:
        '自检指引：① 确认手机与本机连接同一 Wi-Fi 网段；② 检查路由器是否开启"AP 隔离/无线隔离/访客网络"；' +
        '③ 临时关闭本机防火墙或安全软件后重试；④ 手机热点场景下部分机型默认设备隔离，请改用路由器。',
      dismissible: true,
    })
  }

  private onStatsReport(id: string, report: RTCStatsReport): void {
    const c = this.cam(id)
    if (!c) return
    const now = Date.now()
    const prev = this.accs.get(id) ?? null
    const { stats, acc } = computeStats(prev, report as unknown as ReportLike, now)
    this.accs.set(id, acc)
    c.localStats = stats
    if (stats.e2eEstimateMs !== null) c.e2eMs = stats.e2eEstimateMs
    if (stats.bitrateBps !== null || stats.fps !== null) {
      c.history.push({ t: now, bitrateBps: stats.bitrateBps ?? 0, fps: stats.fps ?? 0 })
      while (c.history.length > 0 && now - c.history[0].t > 61_000) c.history.shift()
      if (c.history.length > 90) c.history.splice(0, c.history.length - 90)
    }
  }

  // ───────────────────── 视频元素绑定 ─────────────────────
  /** 模板函数 ref：登记 video 元素并监听起播（全部机位常驻 DOM，解码热态） */
  bindVideo(id: string, el: unknown): void {
    if (el instanceof HTMLVideoElement) {
      this.videoEls.set(id, el)
      el.addEventListener('playing', () => {
        const c = this.cam(id)
        if (c) c.playing = true
      })
      const c = this.cam(id)
      if (c?.stream) {
        el.srcObject = c.stream
        void el.play().catch(noop)
      }
    } else {
      this.videoEls.delete(id)
    }
  }

  /** "点击开始"覆盖层（F-PLAY-02 兜底）：用户手势后允许起播 */
  manualPlay(id: string): void {
    const el = this.videoEls.get(id)
    if (el) void el.play().catch(noop)
  }

  // ───────────────────── 反向控制（仅激活机位，F-PLAY-05） ─────────────────────
  private dispatchControl(action: ControlAction, payload: ControlPayload): boolean {
    const id = this.s.activeId
    if (!id) {
      this.addToast(false, '当前没有激活机位', 'ctl')
      return false
    }
    const ok = this.sig?.send({ type: 'control', to: id, action, payload }) ?? false
    if (!ok) this.addToast(false, '发送失败：信令未连接', 'ctl')
    return ok
  }

  switchCamera(): void {
    this.dispatchControl('switch-camera', {})
  }

  toggleTorch(): void {
    const next = !this.s.torch
    if (this.dispatchControl('torch', { on: next })) this.s.torch = next
  }

  /** 变焦：确认值直接发送（滑条 stop/commit 时调用） */
  setZoom(ratio: number): void {
    this.s.zoom = ratio
    this.dispatchControl('zoom', { ratio })
  }

  /** 变焦拖动节流：200ms 间隔 + 停止拖动后补发最终值 */
  sendZoomThrottled(ratio: number): void {
    this.s.zoom = ratio
    const now = Date.now()
    const elapsed = now - this.lastZoomSent
    if (elapsed >= ZOOM_THROTTLE_MS && !this.zoomTrailTimer) {
      this.lastZoomSent = now
      this.dispatchControl('zoom', { ratio })
      return
    }
    if (this.zoomTrailTimer) return
    this.zoomTrailTimer = setTimeout(() => {
      this.zoomTrailTimer = null
      this.lastZoomSent = Date.now()
      this.dispatchControl('zoom', { ratio: this.s.zoom })
    }, Math.max(0, ZOOM_THROTTLE_MS - elapsed))
  }

  setTier(tier: TierLabel): void {
    this.dispatchControl('set-tier', { tier })
  }

  // ───────────────────── 横幅与 Toast ─────────────────────
  pushBanner(b: { kind: BannerKind; code: number; text: string; detail?: string; dismissible?: boolean }): Banner {
    const existing = this.s.banners.find((x) => x.kind === b.kind && x.code === b.code)
    if (existing) {
      existing.text = b.text
      existing.detail = b.detail ?? ''
      return existing
    }
    const banner: Banner = {
      id: ++this.seq,
      kind: b.kind,
      code: b.code,
      text: b.text,
      detail: b.detail ?? '',
      dismissible: b.dismissible ?? true,
    }
    this.s.banners.push(banner)
    return banner
  }

  removeBanner(kind: BannerKind, code?: number): void {
    for (let i = this.s.banners.length - 1; i >= 0; i--) {
      const b = this.s.banners[i]
      if (b.kind === kind && (code === undefined || b.code === code)) this.s.banners.splice(i, 1)
    }
  }

  dismissBanner(id: number): void {
    const i = this.s.banners.findIndex((b) => b.id === id)
    if (i >= 0) this.s.banners.splice(i, 1)
  }

  private autoDismiss(id: number): void {
    setTimeout(() => this.dismissBanner(id), 10_000)
  }

  /** 同 key 的 toast 更新内容而非堆叠（避免变焦等高频 ack 风暴） */
  addToast(ok: boolean, text: string, key = 'sys'): void {
    const existing = this.s.toasts.find((t) => t.key === key)
    if (existing) {
      existing.ok = ok
      existing.text = text
      this.armToastTimer(existing.id)
      return
    }
    const t: Toast = { id: ++this.seq, ok, text, key }
    this.s.toasts.push(t)
    this.armToastTimer(t.id)
    if (this.s.toasts.length > 4) this.s.toasts.shift()
  }

  private armToastTimer(id: number): void {
    const old = this.toastTimers.get(id)
    if (old) clearTimeout(old)
    this.toastTimers.set(
      id,
      setTimeout(() => {
        this.toastTimers.delete(id)
        const i = this.s.toasts.findIndex((t) => t.id === id)
        if (i >= 0) this.s.toasts.splice(i, 1)
      }, TOAST_MS),
    )
  }

  /** 测试/调试用：停止所有定时器与连接 */
  dispose(): void {
    if (this.healthTimer) clearInterval(this.healthTimer)
    this.healthTimer = null
    this.sig?.close()
    this.webrtc?.dispose()
  }
}

/** 全局单例 */
export const store = new LanCamStore()
