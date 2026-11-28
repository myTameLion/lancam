// 消息寻址转发：按 shared/contracts/api.yaml 的 fields_in/fields_out 改写后转发。
// 寻址失败（to/from 不指向在线对端、角色不符）→ S→C error 1002，不关闭连接。
// 收到未知 type 静默忽略（前向兼容）。

import { log } from './logger.js';
import { sendError, sendTo, type Client, type Room, type Role } from './room.js';

/**
 * 寻址类消息的路由表（sender 侧校验 + 目标角色 + 出站字段改写）。
 * watch 单独处理（publisherId → viewerId 字段名改写）。
 */
interface RelaySpec {
  senderRole: Role | 'any';
  targetRole: Role | 'peer'; // 'peer' = 双向（ice）：只能发给对面角色
  /** 由发送者 id 与原始消息构造出站帧（严格按契约 fields_out） */
  build: (from: string, msg: Record<string, unknown>) => Record<string, unknown>;
}

const RELAY_SPECS: Record<string, RelaySpec> = {
  offer: {
    senderRole: 'publisher',
    targetRole: 'viewer',
    build: (from, m) => ({ type: 'offer', from, sdp: m.sdp }),
  },
  answer: {
    senderRole: 'viewer',
    targetRole: 'publisher',
    build: (from, m) => ({ type: 'answer', from, sdp: m.sdp }),
  },
  ice: {
    senderRole: 'any',
    targetRole: 'peer', // 双向：观众→发布者 或 发布者→观众
    build: (from, m) => ({ type: 'ice', from, candidate: m.candidate }),
  },
  control: {
    senderRole: 'viewer',
    targetRole: 'publisher',
    build: (from, m) => ({ type: 'control', from, action: m.action, payload: m.payload }),
  },
  'control-ack': {
    senderRole: 'publisher',
    targetRole: 'viewer',
    build: (from, m) => ({ type: 'control-ack', from, action: m.action, ok: m.ok, message: m.message }),
  },
};

/** 客户端消息入口（已完成 JSON 字符串解析前的原始文本） */
export function handleClientMessage(room: Room, client: Client, raw: string): void {
  let msg: unknown;
  try {
    msg = JSON.parse(raw);
  } catch {
    // 非 JSON 帧：静默忽略（仅 debug 记录，前向兼容）
    log.debug('收到非 JSON 帧，静默忽略');
    return;
  }
  if (msg === null || typeof msg !== 'object' || typeof (msg as Record<string, unknown>).type !== 'string') {
    log.debug('帧缺少 type 字段，静默忽略');
    return;
  }
  const type = (msg as Record<string, unknown>).type as string;
  const m = msg as Record<string, unknown>;

  // hello 前只接受 hello；其余一律忽略（5s hello 超时兜底）
  if (!client.helloed) {
    if (type === 'hello') {
      room.handleHello(client, m);
    } else {
      log.debug(`hello 前收到 ${type}，忽略`);
    }
    return;
  }

  switch (type) {
    case 'hello':
      // 已 hello 的连接再次 hello：静默忽略
      log.debug('重复 hello，忽略');
      return;
    case 'bye':
      // 契约：广播对应 left 事件并关闭连接
      room.detach(client, 'bye');
      try {
        client.ws.close(1000, 'bye');
      } catch {
        // 已断开则忽略
      }
      return;
    case 'watch':
      relayWatch(room, client, m);
      return;
    case 'stats':
      relayStats(room, client, m);
      return;
    case 'media-state':
      relayMediaState(room, client, m);
      return;
    default: {
      const spec = RELAY_SPECS[type];
      if (!spec) {
        // 未知 type：静默忽略
        log.debug(`未知 type "${type}"，静默忽略`);
        return;
      }
      relayAddressed(room, client, m, type, spec);
    }
  }
}

/**
 * watch：观众 → 发布者。fields_in { publisherId } → fields_out { viewerId }。
 * 重复 watch 同一发布者照常转发（= 请求重协商）。
 */
function relayWatch(room: Room, client: Client, m: Record<string, unknown>): void {
  if (client.role !== 'viewer') {
    sendError(client, 1002, 'watch 仅观众可发送');
    return;
  }
  const target = room.getPublisher(m.publisherId);
  if (!target) {
    sendError(client, 1002, '寻址失败：publisherId 不在线');
    return;
  }
  sendTo(target, { type: 'watch', viewerId: client.meta!.id });
}

/**
 * 通用寻址转发（offer/answer/ice/control/control-ack）：
 * fields_in 的 to 换成 fields_out 的 from，其余字段按契约改写。
 */
function relayAddressed(
  room: Room,
  client: Client,
  m: Record<string, unknown>,
  type: string,
  spec: RelaySpec,
): void {
  if (spec.senderRole !== 'any' && client.role !== spec.senderRole) {
    sendError(client, 1002, `寻址失败：${type} 仅 ${spec.senderRole} 可发送（角色不符）`);
    return;
  }
  let target: Client | null;
  if (spec.targetRole === 'publisher') target = room.getPublisher(m.to);
  else if (spec.targetRole === 'viewer') target = room.getViewer(m.to);
  else {
    // 双向（ice）：只能发给对面角色
    target = client.role === 'viewer' ? room.getPublisher(m.to) : room.getViewer(m.to);
  }
  if (!target) {
    sendError(client, 1002, '寻址失败：to 不指向同房间在线对端');
    return;
  }
  sendTo(target, spec.build(client.meta!.id, m));
}

/**
 * stats：仅发布者 → 全部观众，转发时附加 from（服务端不节流，发布者本地 1Hz 节流）。
 */
function relayStats(room: Room, client: Client, m: Record<string, unknown>): void {
  if (client.role !== 'publisher') {
    sendError(client, 1002, '寻址失败：stats 仅发布者可发送');
    return;
  }
  // 严格按契约 fields_out 构造（不透传契约外字段）
  const out: Record<string, unknown> = { type: 'stats', from: client.meta!.id };
  for (const k of ['encFps', 'bitrateBps', 'encodeMs', 'batteryPct', 'thermal']) {
    if (m[k] !== undefined) out[k] = m[k];
  }
  room.broadcastToRole('viewer', out);
}

/** media-state：仅发布者 → 全部观众，附加 from */
function relayMediaState(room: Room, client: Client, m: Record<string, unknown>): void {
  if (client.role !== 'publisher') {
    sendError(client, 1002, '寻址失败：media-state 仅发布者可发送');
    return;
  }
  const out: Record<string, unknown> = {
    type: 'media-state',
    from: client.meta!.id,
    tier: m.tier,
    reason: m.reason,
  };
  room.broadcastToRole('viewer', out);
}
