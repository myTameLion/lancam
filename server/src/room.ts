// 房间状态机：连接生命周期、hello 校验、在场广播、容量上限、配对码 claim。
// 契约来源：shared/contracts/api.yaml（1.0.0）；寻址转发见 relay.ts。

import { WebSocket } from 'ws';
import {
  DEFAULT_LIMITS,
  HELLO_TIMEOUT_MS,
  PROTOCOL_VERSION,
  ROOM_ID,
  UUID_V4_RE,
} from './constants.js';
import { log } from './logger.js';

export type Role = 'publisher' | 'viewer';

/** 房间容量上限（api.yaml ws.limits，可注入以便测试） */
export interface RoomLimits {
  publishers: number;
  viewers: number;
}

export interface RoomOptions {
  limits?: Partial<RoomLimits>;
  /** hello 超时（默认 5s，可注入） */
  helloTimeoutMs?: number;
}

export interface HelloMeta {
  id: string;
  role: Role;
  name: string;
  /** ISO8601，用于 welcome / publisher-joined / /api/info */
  connectedAt: string;
}

/** 离开原因（publisher-left.reason；契约仅定义 disconnect|bye） */
export type LeaveReason = 'disconnect' | 'bye';

/** 单条连接的包装：hello 前后共用 */
export class Client {
  readonly ws: WebSocket;
  /** hello 成功后写入；welcome/left 广播均依赖它 */
  meta: HelloMeta | null = null;
  /** 最近一次收到入站帧（含 ping/pong）的时间戳，保活用（D-015） */
  lastSeen = Date.now();
  /** 同 id 被新连接接管时置 true：其 close 事件不再触发 left 广播 */
  replaced = false;
  helloTimer: NodeJS.Timeout | null = null;

  constructor(ws: WebSocket) {
    this.ws = ws;
  }

  get helloed(): boolean {
    return this.meta !== null;
  }

  get id(): string | null {
    return this.meta?.id ?? null;
  }

  get role(): Role | null {
    return this.meta?.role ?? null;
  }
}

/** 安全发送：接受对象（自动序列化）或已序列化字符串；非 OPEN 或异常时吞掉并返回 false */
export function sendTo(client: Client, payload: object | string): boolean {
  if (client.ws.readyState !== WebSocket.OPEN) return false;
  try {
    client.ws.send(typeof payload === 'string' ? payload : JSON.stringify(payload));
    return true;
  } catch (err) {
    log.warn('发送失败（连接可能正在关闭）：', err instanceof Error ? err.message : err);
    return false;
  }
}

/** 下发 error 帧（码表见 shared/contracts/error-codes.md） */
export function sendError(client: Client, code: number, message: string): void {
  log.warn(`下发 error ${code}：${message}`);
  sendTo(client, { type: 'error', code, message });
}

/** 以应用关闭码关闭连接（4000~4999 为契约定义的 44xx） */
export function closeWs(ws: WebSocket, code: number, reason: string): void {
  try {
    ws.close(code, reason);
  } catch {
    // 关闭失败（如已断开）则忽略
  }
}

export class Room {
  readonly limits: RoomLimits;
  readonly helloTimeoutMs: number;

  /** 配对码：进程内存保存，启动时未 claim（D-016）；覆盖式写入 */
  code: string | null = null;

  /** 全部在线连接（含未 hello） */
  readonly clients = new Set<Client>();
  /** 已 hello 的发布者/观众，key 为客户端自生成 UUIDv4 */
  readonly publishers = new Map<string, Client>();
  readonly viewers = new Map<string, Client>();

  constructor(options: RoomOptions = {}) {
    this.limits = { ...DEFAULT_LIMITS, ...options.limits };
    this.helloTimeoutMs = options.helloTimeoutMs ?? HELLO_TIMEOUT_MS;
  }

  get pubCount(): number {
    return this.publishers.size;
  }

  get viewerCount(): number {
    return this.viewers.size;
  }

  /** 覆盖式 claim（D-016）：任意 LAN 客户端可调用，页面加载即覆盖 */
  claim(code: string): void {
    this.code = code;
    log.info(`房间码已 claim：${code}（覆盖式）`);
  }

  /** 在场发布者快照（/api/info 与 welcome 用）；excludeId 用于排除自己 */
  publisherList(excludeId?: string): Array<{ id: string; name: string; connectedAt: string }> {
    const out: Array<{ id: string; name: string; connectedAt: string }> = [];
    for (const c of this.publishers.values()) {
      if (excludeId !== undefined && c.meta?.id === excludeId) continue;
      out.push({ id: c.meta!.id, name: c.meta!.name, connectedAt: c.meta!.connectedAt });
    }
    return out;
  }

  /** 按在线对端寻址（relay 用）；id 非字符串一律视为无效 */
  getPublisher(id: unknown): Client | null {
    return typeof id === 'string' ? (this.publishers.get(id) ?? null) : null;
  }

  getViewer(id: unknown): Client | null {
    return typeof id === 'string' ? (this.viewers.get(id) ?? null) : null;
  }

  // ───────────────────────── 连接生命周期 ─────────────────────────

  /** 连接建立：登记并启动 hello 超时计时（5s 未 hello → error 1005 + close 4400） */
  attach(client: Client): void {
    this.clients.add(client);
    client.helloTimer = setTimeout(() => {
      client.helloTimer = null;
      if (client.helloed) return;
      log.warn(`连接 ${HELLO_TIMEOUT_MS}ms 内未发 hello，关闭（4400）`);
      sendError(client, 1005, 'hello 超时：连接建立后 5s 内未发送 hello');
      closeWs(client.ws, 4400, 'hello timeout');
    }, this.helloTimeoutMs);
    // unref：不影响进程退出
    client.helloTimer.unref?.();
  }

  /**
   * 连接移除（close 事件 / bye / 服务端关闭时调用）。
   * 幂等：重复调用不会二次广播 left。
   */
  detach(client: Client, reason: LeaveReason): void {
    if (client.helloTimer) {
      clearTimeout(client.helloTimer);
      client.helloTimer = null;
    }
    const wasMember = this.clients.delete(client);
    const meta = client.meta;
    if (!wasMember || !meta || client.replaced) return;

    if (meta.role === 'publisher') {
      this.publishers.delete(meta.id);
      // publisher-left → 全房间（除自己；自己已不在集合内）
      this.broadcastExcept(null, { type: 'publisher-left', id: meta.id, reason });
      log.info(`发布者离开：${meta.id}（reason=${reason}）`);
    } else {
      this.viewers.delete(meta.id);
      // viewer-left → 仅发布者（契约：S→publishers；无 reason 字段）
      this.broadcastToRole('publisher', { type: 'viewer-left', id: meta.id });
      log.info(`观众离开：${meta.id}（reason=${reason}）`);
    }
  }

  // ───────────────────────── hello 握手 ─────────────────────────

  /**
   * hello 处理。校验顺序：字段形状 → 配对码(1001/4401) → 协议版本(1003/4403)
   * → 容量(1004/4404) → 同 id 接管 → 注册 + welcome + 在场广播。
   */
  handleHello(client: Client, msg: Record<string, unknown>): void {
    // ── 字段形状：role/id/name 非法 → error 1002（契约未定义专门码；不注册不关闭，等待 hello 超时）──
    const role = msg.role;
    if (
      (role !== 'publisher' && role !== 'viewer') ||
      typeof msg.id !== 'string' ||
      !UUID_V4_RE.test(msg.id) ||
      typeof msg.name !== 'string'
    ) {
      sendError(client, 1002, 'hello 字段非法：role 须为 publisher|viewer，id 须为 UUIDv4，name 须为字符串');
      return;
    }
    // name 契约上限 64 字符：超长截断（宽松处理，不拒绝连接）
    const name = (msg.name as string).length > 64 ? (msg.name as string).slice(0, 64) : (msg.name as string);

    // ── 1) 配对码（code 非字符串/格式错自然不相等，同样按 1001 处理）──
    if (this.code === null || msg.code !== this.code) {
      sendError(client, 1001, '配对码错误');
      closeWs(client.ws, 4401, 'pairing code mismatch');
      return;
    }
    // ── 2) 协议版本 ──
    if (msg.protoVersion !== PROTOCOL_VERSION) {
      sendError(client, 1003, '协议版本不匹配：请升级客户端');
      closeWs(client.ws, 4403, 'protocol version mismatch');
      return;
    }
    // ── 3) 容量（同 id 接管场景先减去旧连接再判断，断线重连不受限）──
    const isPublisher = role === 'publisher';
    const sameIdOnline = isPublisher ? this.publishers.get(msg.id as string) : this.viewers.get(msg.id as string);
    const current = isPublisher ? this.publishers.size : this.viewers.size;
    const limit = isPublisher ? this.limits.publishers : this.limits.viewers;
    if (current - (sameIdOnline ? 1 : 0) >= limit) {
      sendError(client, 1004, `房间容量已满（${isPublisher ? '发布者' : '观众'}上限 ${limit}）`);
      closeWs(client.ws, 4404, 'room capacity full');
      return;
    }
    // ── 4) 同 id 在线 → 新连接接管旧连接（匹配"断线重连复用 id"语义）──
    if (sameIdOnline) {
      this.takeover(sameIdOnline);
    }
    // ── 5) 注册 ──
    client.meta = { id: msg.id as string, role, name, connectedAt: new Date().toISOString() };
    if (client.helloTimer) {
      clearTimeout(client.helloTimer);
      client.helloTimer = null;
    }
    if (isPublisher) this.publishers.set(msg.id as string, client);
    else this.viewers.set(msg.id as string, client);

    // ── 6) welcome：房间当前快照（publishers 不含自己；viewerCount 含自己）──
    sendTo(client, {
      type: 'welcome',
      roomId: ROOM_ID,
      protoVersion: PROTOCOL_VERSION,
      publishers: this.publisherList(msg.id as string),
      viewerCount: this.viewers.size,
    });

    // ── 7) 在场广播 ──
    if (isPublisher) {
      // publisher-joined → 全房间除自己（观众与其他发布者都收）
      this.broadcastExcept(client, {
        type: 'publisher-joined',
        id: msg.id as string,
        name,
        connectedAt: client.meta.connectedAt,
      });
      log.info(`发布者加入：${msg.id}（${name}），当前 ${this.pubCount} 发布者 / ${this.viewerCount} 观众`);
    } else {
      // viewer-joined → 仅发布者
      this.broadcastToRole('publisher', { type: 'viewer-joined', id: msg.id as string });
      log.info(`观众加入：${msg.id}，当前 ${this.pubCount} 发布者 / ${this.viewerCount} 观众`);
    }
  }

  /** 同 id 接管：旧连接静默移除并关闭，随后补发一条 left 广播（等价断线重连语义） */
  private takeover(old: Client): void {
    const meta = old.meta!;
    old.replaced = true;
    this.clients.delete(old);
    if (old.helloTimer) {
      clearTimeout(old.helloTimer);
      old.helloTimer = null;
    }
    if (meta.role === 'publisher') this.publishers.delete(meta.id);
    else this.viewers.delete(meta.id);
    closeWs(old.ws, 1000, 'duplicate id takeover');
    if (meta.role === 'publisher') {
      this.broadcastExcept(null, { type: 'publisher-left', id: meta.id, reason: 'disconnect' });
    } else {
      this.broadcastToRole('publisher', { type: 'viewer-left', id: meta.id });
    }
    log.info(`同 id 连接接管：${meta.id}（旧连接已关闭）`);
  }

  // ───────────────────────── 广播 ─────────────────────────

  /** 广播给全部在线连接（可排除自己） */
  broadcastExcept(self: Client | null, payload: object): void {
    const data = JSON.stringify(payload);
    for (const c of this.clients) {
      if (c === self) continue;
      sendTo(c, data);
    }
  }

  /** 广播给指定角色的已 hello 连接 */
  broadcastToRole(role: Role, payload: object): void {
    const data = JSON.stringify(payload);
    for (const c of this.clients) {
      if (c.role !== role) continue;
      sendTo(c, data);
    }
  }
}
