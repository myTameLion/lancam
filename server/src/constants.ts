// 契约常量 —— 唯一事实来源：shared/contracts/api.yaml（契约版本 1.0.0）
// 任何改动必须先改契约并登记 shared/CHANGELOG.md（D-XXX），再改这里。

/** 契约版本（与 shared/VERSION 一致，同时用于 /api/health 与 README 登记） */
export const CONTRACT_VERSION = '1.0.0';

/** 信令协议版本：hello.protoVersion 不为该值 → error 1003 并以 4403 关闭 */
export const PROTOCOL_VERSION = 1;

/** v1.0 每进程一个房间 */
export const ROOM_ID = 'default';

/** 房间容量上限（api.yaml ws.limits；可经 RoomLimits 注入覆盖以便测试） */
export const DEFAULT_LIMITS = Object.freeze({ publishers: 8, viewers: 4 });

/** hello 超时：连接建立 5s 内必须发 hello，否则 error 1005 + close 4400 */
export const HELLO_TIMEOUT_MS = 5_000;

/** 保活（D-015）：服务端每 30s 发 WS ping；60s 无任何入站帧 → terminate */
export const KEEPALIVE_INTERVAL_MS = 30_000;
export const KEEPALIVE_TIMEOUT_MS = 60_000;

/** 配对码：6 位数字（覆盖式 claim 与 hello 校验共用） */
export const CODE_RE = /^[0-9]{6}$/;

/** id 必须 UUIDv4 形式（api.yaml validation） */
export const UUID_V4_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

/** WS 单条消息大小上限（SDP 远小于此；防误用/滥用，非契约项） */
export const MAX_WS_PAYLOAD_BYTES = 1 * 1024 * 1024;

/** HTTP 请求体大小上限（claim 请求很小；防误用，非契约项） */
export const MAX_HTTP_BODY_BYTES = 64 * 1024;
