// 测试辅助：port 0 随机端口启动、带消息队列的 WS 测试客户端、清理注册表。
// 硬性约定：所有测试不得使用固定端口；afterEach 统一收尾，不留常驻进程。

import { randomUUID } from 'node:crypto';
import { WebSocket } from 'ws';
import { startServer, type LanCamServer, type StartOptions } from '../src/index.js';
import type { Role } from '../src/room.js';

export interface Started {
  s: LanCamServer;
  http: string;
  wsUrl: string;
}

const cleanups: Array<() => Promise<void> | void> = [];

export function registerCleanup(fn: () => Promise<void> | void): void {
  cleanups.push(fn);
}

/** 后进先出收尾：先关测试客户端，再关服务端 */
export async function cleanupAll(): Promise<void> {
  const fns = cleanups.splice(0).reverse();
  for (const fn of fns) await fn();
}

/** 随机端口启动服务端并注册清理 */
export async function start(options: StartOptions = {}): Promise<Started> {
  const s = await startServer(0, options);
  registerCleanup(() => s.close());
  return { s, http: `http://127.0.0.1:${s.port}`, wsUrl: `ws://127.0.0.1:${s.port}/ws` };
}

/** WS 测试客户端：消息按序积压，recv 按 filter 取用 */
export class Sock {
  readonly ws: WebSocket;
  private queue: any[] = [];
  private waiters: Array<{ filter?: (m: any) => boolean; resolve: (m: any) => void }> = [];
  private readonly openedPromise: Promise<void>;
  private readonly closedPromise: Promise<number>;

  constructor(url: string) {
    this.ws = new WebSocket(url);
    registerCleanup(() => {
      try {
        this.ws.close();
      } catch {
        // 已关闭则忽略
      }
    });
    // 常驻兜底：避免 close 后偶发 error 变成未处理事件
    this.ws.on('error', () => {});
    this.openedPromise = new Promise<void>((resolve, reject) => {
      this.ws.once('open', () => resolve());
      this.ws.once('error', (err) => reject(err));
    });
    this.closedPromise = new Promise<number>((resolve) => {
      this.ws.on('close', (code) => resolve(code));
    });
    this.ws.on('message', (data) => {
      let msg: any;
      try {
        msg = JSON.parse(String(data));
      } catch {
        msg = { __raw: String(data) };
      }
      const waiter = this.waiters.find((w) => !w.filter || w.filter(msg));
      if (waiter) {
        this.waiters.splice(this.waiters.indexOf(waiter), 1);
        waiter.resolve(msg);
      } else {
        this.queue.push(msg);
      }
    });
  }

  open(): Promise<void> {
    return this.openedPromise;
  }

  send(obj: unknown): void {
    this.ws.send(typeof obj === 'string' ? obj : JSON.stringify(obj));
  }

  /**
   * 接收一条匹配消息：先扫积压队列，再等新消息；不匹配的消息继续积压。
   * 超时抛错并附带已积压消息，便于定位。
   */
  async recv(filter?: (m: any) => boolean, timeoutMs = 2000): Promise<any> {
    const idx = filter ? this.queue.findIndex(filter) : 0;
    if (idx >= 0) return this.queue.splice(idx, 1)[0];
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        const i = this.waiters.indexOf(entry);
        if (i >= 0) this.waiters.splice(i, 1);
        reject(new Error(`recv 超时（${timeoutMs}ms）；已积压消息：${JSON.stringify(this.queue)}`));
      }, timeoutMs);
      const entry = {
        filter,
        resolve: (m: any) => {
          clearTimeout(timer);
          resolve(m);
        },
      };
      this.waiters.push(entry);
    });
  }

  /** 断言一段时间内没有任何新消息（含积压） */
  async recvNone(ms = 250): Promise<void> {
    await new Promise((r) => setTimeout(r, ms));
    if (this.queue.length > 0) {
      throw new Error(`意外收到消息：${JSON.stringify(this.queue)}`);
    }
  }

  /** 等待连接关闭并返回关闭码 */
  async expectClose(timeoutMs = 2000): Promise<number> {
    let timer: NodeJS.Timeout | undefined;
    const timeout = new Promise<never>((_, reject) => {
      timer = setTimeout(() => reject(new Error('连接未在预期时间内关闭')), timeoutMs);
    });
    try {
      return await Promise.race([this.closedPromise, timeout]);
    } finally {
      clearTimeout(timer);
    }
  }

  close(): void {
    try {
      this.ws.close();
    } catch {
      // 忽略
    }
  }
}

export interface HelloOpts {
  role: Role;
  code: string;
  id?: string;
  name?: string;
  protoVersion?: number;
}

export interface OpenedClient {
  sock: Sock;
  id: string;
  welcome: any;
}

/** 打开 WS 并完成 hello 握手，返回 welcome 帧 */
export async function helloOpen(wsUrl: string, opts: HelloOpts): Promise<OpenedClient> {
  const sock = new Sock(wsUrl);
  await sock.open();
  const id = opts.id ?? randomUUID();
  sock.send({
    type: 'hello',
    role: opts.role,
    code: opts.code,
    id,
    name: opts.name ?? '测试客户端',
    protoVersion: opts.protoVersion ?? 1,
  });
  const welcome = await sock.recv((m) => m.type === 'welcome');
  return { sock, id, welcome };
}

/** POST /api/room claim */
export async function claimRoom(http: string, code: string): Promise<{ status: number; body: any }> {
  const res = await fetch(`${http}/api/room`, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ action: 'claim', code }),
  });
  return { status: res.status, body: await res.json() };
}
