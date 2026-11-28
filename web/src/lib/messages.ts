/**
 * LanCam 信令消息 TS 类型全集与类型守卫。
 * 唯一事实来源：shared/contracts/api.yaml（契约 1.0.0）。
 * 规则：每条消息必有 type；收到未知 type 静默忽略（前向兼容）。
 */

// ── 档位（api.yaml tiers，D-011）──
export type TierLabel = '1080p30' | '1080p60' | '1440p30' | '2160p30' | '2160p60' | 'auto'
export const TIER_LABELS: readonly TierLabel[] = [
  '1080p30',
  '1080p60',
  '1440p30',
  '2160p30',
  '2160p60',
  'auto',
]

export interface TierInfo {
  width: number
  height: number
  fps: number
  bitrateBps: number
  label: string
}

export type ControlAction = 'switch-camera' | 'torch' | 'zoom' | 'set-tier'
export const CONTROL_ACTIONS: readonly ControlAction[] = ['switch-camera', 'torch', 'zoom', 'set-tier']

/** control payload（契约：torch {on} / zoom {ratio} / set-tier {tier} / switch-camera {}） */
export type ControlPayload = Record<string, never> | { on: boolean } | { ratio: number } | { tier: TierLabel }

export type Thermal = 'none' | 'light' | 'moderate' | 'severe'
export const THERMALS: readonly Thermal[] = ['none', 'light', 'moderate', 'severe']

export type MediaReason = 'set' | 'abr-degrade' | 'abr-recover' | 'camera-switch' | 'reconnect'
export const MEDIA_REASONS: readonly MediaReason[] = ['set', 'abr-degrade', 'abr-recover', 'camera-switch', 'reconnect']

export type PublisherLeftReason = 'disconnect' | 'bye'

export interface IceCandidatePayload {
  candidate: string
  sdpMid: string | null
  sdpMLineIndex: number
}

// ───────────────────────── C→S ─────────────────────────
export interface HelloMsg {
  type: 'hello'
  role: 'publisher' | 'viewer'
  code: string
  id: string
  name: string
  protoVersion: number
}

export interface WatchMsg {
  type: 'watch'
  publisherId: string
}

export interface AnswerMsg {
  type: 'answer'
  to: string
  sdp: string
}

export interface IceOutMsg {
  type: 'ice'
  to: string
  candidate: IceCandidatePayload
}

export interface ControlMsg {
  type: 'control'
  to: string
  action: ControlAction
  payload: ControlPayload
}

export interface ByeMsg {
  type: 'bye'
}

export type ClientMessage = HelloMsg | WatchMsg | AnswerMsg | IceOutMsg | ControlMsg | ByeMsg

// ───────────────────────── S→C ─────────────────────────
export interface WelcomePublisher {
  id: string
  name: string
  connectedAt: string
}

export interface WelcomeMsg {
  type: 'welcome'
  roomId: string
  protoVersion: number
  publishers: WelcomePublisher[]
  viewerCount: number
}

export interface ErrorMsg {
  type: 'error'
  code: number
  message: string
}

export interface PublisherJoinedMsg {
  type: 'publisher-joined'
  id: string
  name: string
  connectedAt: string
}

export interface PublisherLeftMsg {
  type: 'publisher-left'
  id: string
  reason: PublisherLeftReason
}

export interface ViewerJoinedMsg {
  type: 'viewer-joined'
  id: string
}

export interface ViewerLeftMsg {
  type: 'viewer-left'
  id: string
}

export interface OfferMsg {
  type: 'offer'
  from: string
  sdp: string
}

/** S→C 方向的 ice（带 from）；C→S 方向为 { to, candidate }（IceOutMsg） */
export interface IceInMsg {
  type: 'ice'
  from: string
  candidate: IceCandidatePayload
}

export interface ControlAckMsg {
  type: 'control-ack'
  from: string
  action: ControlAction
  ok: boolean
  message?: string
}

export interface StatsMsg {
  type: 'stats'
  from: string
  encFps: number
  bitrateBps: number
  encodeMs: number
  batteryPct: number | null
  thermal: Thermal
}

export interface MediaStateMsg {
  type: 'media-state'
  from: string
  tier: TierInfo
  reason: MediaReason
}

export type ServerMessage =
  | WelcomeMsg
  | ErrorMsg
  | PublisherJoinedMsg
  | PublisherLeftMsg
  | ViewerJoinedMsg
  | ViewerLeftMsg
  | OfferMsg
  | IceInMsg
  | ControlAckMsg
  | StatsMsg
  | MediaStateMsg

// ───────────────────────── 类型守卫 ─────────────────────────
const isStr = (v: unknown): v is string => typeof v === 'string'
const isNum = (v: unknown): v is number => typeof v === 'number' && Number.isFinite(v)

function isObj(v: unknown): v is Record<string, unknown> {
  return typeof v === 'object' && v !== null && !Array.isArray(v)
}

export function isIceCandidatePayload(v: unknown): v is IceCandidatePayload {
  if (!isObj(v)) return false
  return isStr(v.candidate) && (v.sdpMid === null || isStr(v.sdpMid)) && isNum(v.sdpMLineIndex)
}

/** C→S hello 守卫（id 必须为 UUIDv4 形式、code 6 位数字、protoVersion=1） */
export function isHello(m: unknown): m is HelloMsg {
  if (!isObj(m) || m.type !== 'hello') return false
  if (m.role !== 'publisher' && m.role !== 'viewer') return false
  if (!isStr(m.code) || !/^[0-9]{6}$/.test(m.code)) return false
  if (!isStr(m.id) || !/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(m.id)) return false
  if (!isStr(m.name) || m.name.length > 64) return false
  return m.protoVersion === 1
}

function isWelcomePublisher(v: unknown): v is WelcomePublisher {
  return isObj(v) && isStr(v.id) && isStr(v.name) && isStr(v.connectedAt)
}

export function isWelcome(m: unknown): m is WelcomeMsg {
  if (!isObj(m) || m.type !== 'welcome') return false
  if (!isStr(m.roomId) || m.protoVersion !== 1 || !isNum(m.viewerCount)) return false
  return Array.isArray(m.publishers) && m.publishers.every(isWelcomePublisher)
}

export function isError(m: unknown): m is ErrorMsg {
  return isObj(m) && m.type === 'error' && isNum(m.code) && isStr(m.message)
}

function isJoinedFields(o: Record<string, unknown>): boolean {
  return isStr(o.id) && isStr(o.name) && isStr(o.connectedAt)
}

export function isPublisherJoined(m: unknown): m is PublisherJoinedMsg {
  return isObj(m) && m.type === 'publisher-joined' && isJoinedFields(m)
}

export function isPublisherLeft(m: unknown): m is PublisherLeftMsg {
  return isObj(m) && m.type === 'publisher-left' && isStr(m.id) && (m.reason === 'disconnect' || m.reason === 'bye')
}

export function isViewerJoined(m: unknown): m is ViewerJoinedMsg {
  return isObj(m) && m.type === 'viewer-joined' && isStr(m.id)
}

export function isViewerLeft(m: unknown): m is ViewerLeftMsg {
  return isObj(m) && m.type === 'viewer-left' && isStr(m.id)
}

export function isOffer(m: unknown): m is OfferMsg {
  return isObj(m) && m.type === 'offer' && isStr(m.from) && isStr(m.sdp)
}

export function isIceIn(m: unknown): m is IceInMsg {
  return isObj(m) && m.type === 'ice' && isStr(m.from) && isIceCandidatePayload(m.candidate)
}

export function isControlAck(m: unknown): m is ControlAckMsg {
  if (!isObj(m) || m.type !== 'control-ack' || !isStr(m.from) || typeof m.ok !== 'boolean') return false
  if (!isStr(m.action) || !CONTROL_ACTIONS.includes(m.action as ControlAction)) return false
  return m.message === undefined || isStr(m.message)
}

export function isStats(m: unknown): m is StatsMsg {
  if (!isObj(m) || m.type !== 'stats' || !isStr(m.from)) return false
  if (!isNum(m.encFps) || !isNum(m.bitrateBps) || !isNum(m.encodeMs)) return false
  if (!(m.batteryPct === null || isNum(m.batteryPct))) return false
  return isStr(m.thermal) && THERMALS.includes(m.thermal as Thermal)
}

export function isTierInfo(v: unknown): v is TierInfo {
  return (
    isObj(v) &&
    isNum(v.width) &&
    isNum(v.height) &&
    isNum(v.fps) &&
    isNum(v.bitrateBps) &&
    isStr(v.label)
  )
}

export function isMediaState(m: unknown): m is MediaStateMsg {
  if (!isObj(m) || m.type !== 'media-state' || !isStr(m.from) || !isTierInfo(m.tier)) return false
  return isStr(m.reason) && MEDIA_REASONS.includes(m.reason as MediaReason)
}

/**
 * 解析 S→C 消息：JSON 文本帧 → 类型化消息。
 * 非法 JSON / 缺字段 / 未知 type → null（契约：静默忽略，前向兼容）。
 */
export function parseServerMessage(raw: unknown): ServerMessage | null {
  let o: unknown = raw
  if (typeof raw === 'string') {
    try {
      o = JSON.parse(raw)
    } catch {
      return null
    }
  }
  if (isWelcome(o)) return o
  if (isError(o)) return o
  if (isPublisherJoined(o)) return o
  if (isPublisherLeft(o)) return o
  if (isViewerJoined(o)) return o
  if (isViewerLeft(o)) return o
  if (isOffer(o)) return o
  if (isIceIn(o)) return o
  if (isControlAck(o)) return o
  if (isStats(o)) return o
  if (isMediaState(o)) return o
  return null // 未知 type：静默忽略
}
