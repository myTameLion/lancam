// 杂项契约测试：未知 type 静默忽略、hello 前消息忽略、bye 语义、非 /ws 升级拒绝。

import { randomUUID } from 'node:crypto';
import { afterEach, describe, expect, it } from 'vitest';
import { WebSocket } from 'ws';
import { claimRoom, cleanupAll, helloOpen, Sock, start } from './helpers.js';

afterEach(() => cleanupAll());

describe('WS 杂项', () => {
  it('未知 type 与坏帧静默忽略，连接保持可用', async () => {
    const { http, wsUrl } = await start();
    await claimRoom(http, '123456');
    const p = await helloOpen(wsUrl, { role: 'publisher', code: '123456' });
    const v = await helloOpen(wsUrl, { role: 'viewer', code: '123456' });
    await p.sock.recv((m) => m.type === 'viewer-joined');
    v.sock.send({ type: 'future-thing', foo: 1 }); // 未知 type
    v.sock.send('not-a-json'); // 非 JSON 帧
    v.sock.send({ noType: true }); // 缺 type
    await v.sock.recvNone(250); // 无 error 帧
    // 连接仍可用
    v.sock.send({ type: 'watch', publisherId: p.id });
    expect(await p.sock.recv((m) => m.type === 'watch')).toEqual({ type: 'watch', viewerId: v.id });
  });

  it('hello 前的其它消息被忽略，随后可正常 hello', async () => {
    const { http, wsUrl } = await start();
    await claimRoom(http, '123456');
    const sock = new Sock(wsUrl);
    await sock.open();
    sock.send({ type: 'watch', publisherId: 'x' });
    sock.send({ type: 'bye' }); // hello 前的 bye 不生效、不关闭
    sock.send('garbage');
    sock.send({ type: 'hello', role: 'viewer', code: '123456', id: randomUUID(), name: 'v', protoVersion: 1 });
    expect((await sock.recv((m) => m.type === 'welcome')).roomId).toBe('default');
    sock.send({ type: 'future-x' });
    await sock.recvNone(200);
    sock.close();
  });

  it('bye：广播对应 left(reason bye) 并以 1000 关闭连接', async () => {
    const { http, wsUrl } = await start();
    await claimRoom(http, '123456');
    const p = await helloOpen(wsUrl, { role: 'publisher', code: '123456', name: 'P' });
    const v1 = await helloOpen(wsUrl, { role: 'viewer', code: '123456' });
    const v2 = await helloOpen(wsUrl, { role: 'viewer', code: '123456' });
    await p.sock.recv((m) => m.type === 'viewer-joined' && m.id === v1.id);
    await p.sock.recv((m) => m.type === 'viewer-joined' && m.id === v2.id);
    // 观众 bye → 发布者收 viewer-left（无 reason 字段）
    v1.sock.send({ type: 'bye' });
    expect(await p.sock.recv((m) => m.type === 'viewer-left')).toEqual({ type: 'viewer-left', id: v1.id });
    expect(await v1.sock.expectClose()).toBe(1000);
    // 发布者 bye → 其余观众收 publisher-left(reason bye)
    p.sock.send({ type: 'bye' });
    expect(await v2.sock.recv((m) => m.type === 'publisher-left')).toEqual({
      type: 'publisher-left',
      id: p.id,
      reason: 'bye',
    });
    expect(await p.sock.expectClose()).toBe(1000);
  });

  it('非 /ws 路径的 WS 升级被拒绝', async () => {
    const { wsUrl } = await start();
    const bad = wsUrl.replace('/ws', '/other');
    await new Promise<void>((resolve, reject) => {
      const ws = new WebSocket(bad);
      const timer = setTimeout(() => {
        ws.terminate();
        reject(new Error('升级请求既未成功也未失败'));
      }, 2000);
      ws.on('error', () => {
        clearTimeout(timer);
        resolve();
      });
      ws.on('unexpected-response', () => {
        clearTimeout(timer);
        resolve();
      });
      ws.on('open', () => {
        clearTimeout(timer);
        ws.terminate();
        reject(new Error('非 /ws 路径不应升级成功'));
      });
    });
  });
});
