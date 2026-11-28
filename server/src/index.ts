// LanCam 信令服务器入口（契约版本 1.0.0，来源 shared/contracts/api.yaml）。
// startServer(port) 可被测试导入；直接运行本文件时按 PORT env 启动（默认 8080）。

import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { WebSocket, WebSocketServer } from 'ws';
import {
  CONTRACT_VERSION,
  MAX_HTTP_BODY_BYTES,
  MAX_WS_PAYLOAD_BYTES,
  PROTOCOL_VERSION,
  ROOM_ID,
  KEEPALIVE_INTERVAL_MS,
  KEEPALIVE_TIMEOUT_MS,
} from './constants.js';
import { log, setLogLevel, type LogLevel } from './logger.js';
import { Client, closeWs, Room, sendError, type RoomLimits } from './room.js';
import { handleClientMessage } from './relay.js';
import { createStaticHandler } from './static.js';

export interface StartOptions {
  /** 房间容量上限（默认 8 发布者 / 4 观众，可注入以便测试） */
  limits?: Partial<RoomLimits>;
  /** 日志级别（默认读 LANCAM_LOG env，再默认 info） */
  logLevel?: LogLevel;
  /** hello 超时（默认 5s） */
  helloTimeoutMs?: number;
  /** WS 保活 ping 间隔（默认 30s，D-015） */
  keepaliveIntervalMs?: number;
  /** 保活无帧超时（默认 60s，D-015） */
  keepaliveTimeoutMs?: number;
  /** 强制指定 web 静态产物根目录（测试注入用；默认按契约顺序探测） */
  staticRoot?: string;
}

export interface LanCamServer {
  /** 实际监听端口（port=0 时为系统分配端口） */
  port: number;
  server: http.Server;
  wss: WebSocketServer;
  room: Room;
  /** 进程启动时刻（ISO8601，/api/info 用） */
  readonly startedAt: string;
  /** 优雅关闭：关 WS → 关升级器 → 关 HTTP */
  close(): Promise<void>;
}

/** 本机非内部 IPv4 列表（/api/info lanHints.ipv4，观众页生成二维码内容用） */
function lanIpv4Addresses(): string[] {
  const out: string[] = [];
  for (const list of Object.values(os.networkInterfaces())) {
    for (const ni of list ?? []) {
      // Node 18+ family 为 'IPv4' 字符串，旧版为数字 4，两者都兼容
      const family = String(ni.family);
      if (!ni.internal && (family === 'IPv4' || family === '4')) out.push(ni.address);
    }
  }
  return out;
}

export async function startServer(port: number | string, options: StartOptions = {}): Promise<LanCamServer> {
  if (options.logLevel) setLogLevel(options.logLevel);
  const room = new Room({ limits: options.limits, helloTimeoutMs: options.helloTimeoutMs });
  const startedAtIso = new Date().toISOString();
  const startedAtMs = Date.now();

  const serveStatic = createStaticHandler(options.staticRoot !== undefined ? { overrideRoot: options.staticRoot } : {});

  // ───────────────────────── HTTP 路由 ─────────────────────────
  function json(res: http.ServerResponse, status: number, body: object): void {
    const data = JSON.stringify(body);
    res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(data);
  }

  function handleApiRoom(req: http.IncomingMessage, res: http.ServerResponse): void {
    const chunks: Buffer[] = [];
    let size = 0;
    let aborted = false;
    req.on('data', (c: Buffer) => {
      size += c.length;
      if (size > MAX_HTTP_BODY_BYTES) {
        aborted = true;
        json(res, 400, { ok: false, message: '请求体过大' });
        req.destroy();
        return;
      }
      chunks.push(c);
    });
    req.on('end', () => {
      if (aborted) return;
      let body: unknown;
      try {
        body = JSON.parse(Buffer.concat(chunks).toString('utf8'));
      } catch {
        json(res, 400, { ok: false, message: '请求体不是合法 JSON' });
        return;
      }
      const b = body as Record<string, unknown>;
      if (!b || typeof b !== 'object' || Array.isArray(body)) {
        json(res, 400, { ok: false, message: '请求体须为 JSON 对象' });
        return;
      }
      // 契约：{ action: "claim", code: "6位数字" }，覆盖式 claim（D-016）
      const code = b.code;
      if (b.action !== 'claim' || typeof code !== 'string' || !/^[0-9]{6}$/.test(code)) {
        json(res, 400, { ok: false, message: '非法请求：需要 { action: "claim", code: "6位数字字符串" }' });
        return;
      }
      room.claim(code);
      json(res, 200, { ok: true, code });
    });
    req.on('error', (err) => {
      log.warn(`POST /api/room 读请求体失败：${err.message}`);
    });
  }

  const server = http.createServer((req, res) => {
    let pathname = '/';
    try {
      pathname = new URL(req.url ?? '/', 'http://localhost').pathname;
    } catch {
      // 非法 URL 按根路径处理
    }

    // /api/*：契约定义的三个端点按 method 精确匹配，其余一律 404 JSON
    if (pathname === '/api/health' && req.method === 'GET') {
      json(res, 200, {
        ok: true,
        uptimeSec: Math.round(((Date.now() - startedAtMs) / 1000) * 10) / 10,
        pubCount: room.pubCount,
        viewerCount: room.viewerCount,
        version: CONTRACT_VERSION,
      });
      return;
    }
    if (pathname === '/api/info' && req.method === 'GET') {
      // 注意：绝不下发配对码（D-016）
      json(res, 200, {
        roomId: ROOM_ID,
        protocolVersion: PROTOCOL_VERSION,
        startedAt: startedAtIso,
        publishers: room.publisherList(),
        lanHints: { ipv4: lanIpv4Addresses(), httpPort: actualPort },
      });
      return;
    }
    if (pathname === '/api/room' && req.method === 'POST') {
      handleApiRoom(req, res);
      return;
    }
    if (pathname.startsWith('/api/')) {
      json(res, 404, { ok: false, message: `未知接口：${req.method} ${pathname}` });
      return;
    }
    // GET /ws（未升级为 WebSocket）：非契约路径，提示用 WS 连接
    if (pathname === '/ws') {
      res.writeHead(426, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('Upgrade Required: 请用 WebSocket 连接 /ws');
      return;
    }
    // 其余交给静态托管（GET / 及所有非 /api、非 /ws 的 GET）
    serveStatic(req, res, pathname);
  });

  // ───────────────────────── WebSocket 升级（仅 /ws） ─────────────────────────
  const wss = new WebSocketServer({ noServer: true, maxPayload: MAX_WS_PAYLOAD_BYTES });

  server.on('upgrade', (req, socket, head) => {
    let pathname = '/';
    try {
      pathname = new URL(req.url ?? '/', 'http://localhost').pathname;
    } catch {
      // 非法 URL 视为非 /ws
    }
    if (pathname !== '/ws') {
      log.warn(`拒绝非 /ws 路径的 WS 升级：${pathname}`);
      socket.write('HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n');
      socket.destroy();
      return;
    }
    wss.handleUpgrade(req, socket, head, (ws) => onConnection(ws));
  });

  function onConnection(ws: WebSocket): void {
    const client = new Client(ws);
    room.attach(client);
    log.info(`WS 连接建立（在线连接 ${room.clients.size} 个）`);
    ws.on('message', (data) => {
      // 任何入站帧都刷新保活计时（D-015：60s 无任何帧 → 断开）
      client.lastSeen = Date.now();
      handleClientMessage(room, client, typeof data === 'string' ? data : data.toString('utf8'));
    });
    ws.on('ping', () => {
      client.lastSeen = Date.now();
    });
    ws.on('pong', () => {
      client.lastSeen = Date.now();
    });
    ws.on('error', (err) => {
      log.error(`WS 连接错误：${err.message}`);
    });
    ws.on('close', (code) => {
      log.info(`WS 连接关闭 code=${code}（在线连接 ${room.clients.size - 1} 个）`);
      // 断开自动广播 left（reason:"disconnect"）
      room.detach(client, 'disconnect');
    });
  }

  // ───────────────────────── 保活（D-015） ─────────────────────────
  const keepaliveIntervalMs = options.keepaliveIntervalMs ?? KEEPALIVE_INTERVAL_MS;
  const keepaliveTimeoutMs = options.keepaliveTimeoutMs ?? KEEPALIVE_TIMEOUT_MS;
  const keepaliveTimer = setInterval(() => {
    const now = Date.now();
    for (const c of [...room.clients]) {
      if (now - c.lastSeen > keepaliveTimeoutMs) {
        log.warn(`保活超时（${keepaliveTimeoutMs}ms 无任何入站帧），断开：${c.id ?? '未 hello 连接'}`);
        try {
          c.ws.terminate();
        } catch {
          // 已断开则忽略
        }
        continue;
      }
      if (c.ws.readyState === WebSocket.OPEN) {
        try {
          c.ws.ping();
        } catch {
          // 发送失败等 close 事件处理
        }
      }
    }
  }, keepaliveIntervalMs);
  keepaliveTimer.unref?.();

  // ───────────────────────── 监听 ─────────────────────────
  await new Promise<void>((resolve, reject) => {
    server.once('error', reject);
    server.once('listening', () => resolve());
    server.listen(port);
  });
  const addr = server.address();
  const actualPort = typeof addr === 'object' && addr !== null ? addr.port : Number(port);

  log.info(
    `LanCam 信令服务器已启动（契约版本 ${CONTRACT_VERSION}）：` +
      `http://0.0.0.0:${actualPort}，WS：/ws，房间码${room.code ? `已 claim` : '未 claim'}`,
  );

  return {
    port: actualPort,
    server,
    wss,
    room,
    get startedAt(): string {
      return startedAtIso;
    },
    async close(): Promise<void> {
      clearInterval(keepaliveTimer);
      // 通知全部在线连接服务端关闭
      for (const c of [...room.clients]) {
        closeWs(c.ws, 1001, 'server shutdown');
      }
      await new Promise<void>((resolve) => wss.close(() => resolve()));
      server.closeIdleConnections?.();
      await new Promise<void>((resolve) => server.close(() => resolve()));
      log.info('信令服务器已关闭');
    },
  };
}

/**
 * 入口判定：tsx/tsc ESM 直跑用 import.meta.url 比对；
 * esbuild CJS bundle 中 import.meta 被 shim（取不到真实值），退回 __filename 比对。
 */
function isMainModule(): boolean {
  try {
    const entry = process.argv[1];
    if (!entry) return false;
    const norm = (s: string) => (process.platform === 'win32' ? s.toLowerCase() : s);
    const entryAbs = path.resolve(entry);
    // ESM：真实文件 URL 比对
    const metaUrl = import.meta.url;
    if (metaUrl && norm(metaUrl) === norm(pathToFileURL(entryAbs).href)) return true;
    // CJS bundle：__filename 比对（ESM 下 typeof 守卫不抛错）
    if (typeof __filename !== 'undefined' && norm(path.resolve(__filename)) === norm(entryAbs)) return true;
  } catch {
    // 判定失败不阻塞导入
  }
  return false;
}

// 直接运行时启动（vitest / 其它模块导入时不会触发）
if (isMainModule()) {
  const raw = Number(process.env.PORT);
  const port = Number.isFinite(raw) && raw > 0 ? raw : 8080;
  startServer(port).then(
    () => {
      // 启动日志已在 startServer 内输出
    },
    (err) => {
      log.error(`信令服务器启动失败：${err instanceof Error ? err.stack ?? err.message : String(err)}`);
      process.exit(1);
    },
  );
}
