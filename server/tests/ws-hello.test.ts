// WS hello 握手契约测试：1001/4401、1003/4403、1004/4404（上限可注入）、welcome 形状。

import { randomUUID } from 'node:crypto';
import { afterEach, describe, expect, it } from 'vitest';
import { claimRoom, cleanupAll, helloOpen, Sock, start } from './helpers.js';

afterEach(() => cleanupAll());

function helloMsg(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    type: 'hello',
    role: 'publisher',
    code: '123456',
    id: randomUUID(),
    name: '测试发布者',
    protoVersion: 1,
    ...overrides,
  };
}

describe('WS hello 握手', () => {
  it('未 claim 时 hello → error 1001 + close 4401', async () => {
    const { wsUrl } = await start();
    const sock = new Sock(wsUrl);
    await sock.open();
    sock.send(helloMsg());
    expect((await sock.recv((m) => m.type === 'error')).code).toBe(1001);
    expect(await sock.expectClose()).toBe(4401);
  });

  it('配对码错误 → error 1001 + close 4401', async () => {
    const { http, wsUrl } = await start();
    await claimRoom(http, '123456');
    const sock = new Sock(wsUrl);
    await sock.open();
    sock.send(helloMsg({ code: '999999' }));
    expect((await sock.recv((m) => m.type === 'error')).code).toBe(1001);
    expect(await sock.expectClose()).toBe(4401);
  });

  it('protoVersion≠1 → error 1003 + close 4403', async () => {
    const { http, wsUrl } = await start();
    await claimRoom(http, '123456');
    const sock = new Sock(wsUrl);
    await sock.open();
    sock.send(helloMsg({ code: '123456', protoVersion: 2 }));
    expect((await sock.recv((m) => m.type === 'error')).code).toBe(1003);
    expect(await sock.expectClose()).toBe(4403);
  });

  it('hello 正确 → welcome 含 roomId/protoVersion/publishers/viewerCount', async () => {
    const { http, wsUrl } = await start();
    await claimRoom(http, '123456');
    const { welcome } = await helloOpen(wsUrl, { role: 'publisher', code: '123456', name: 'Mi 14' });
    expect(welcome).toEqual({ type: 'welcome', roomId: 'default', protoVersion: 1, publishers: [], viewerCount: 0 });
  });

  it('welcome.publishers 为在场发布者快照（不含自己）', async () => {
    const { http, wsUrl } = await start();
    await claimRoom(http, '123456');
    const p1 = await helloOpen(wsUrl, { role: 'publisher', code: '123456', name: 'P1' });
    const v = await helloOpen(wsUrl, { role: 'viewer', code: '123456' });
    expect(v.welcome.publishers).toEqual([{ id: p1.id, name: 'P1', connectedAt: expect.any(String) }]);
    // 观众加入后 viewerCount 含自己
    expect(v.welcome.viewerCount).toBe(1);
    const p2 = await helloOpen(wsUrl, { role: 'publisher', code: '123456', name: 'P2' });
    expect(p2.welcome.publishers).toEqual([{ id: p1.id, name: 'P1', connectedAt: expect.any(String) }]);
    p1.sock.close();
    v.sock.close();
    p2.sock.close();
  });

  it('发布者容量超限（注入 limits.publishers=1）→ error 1004 + close 4404', async () => {
    const { http, wsUrl } = await start({ limits: { publishers: 1 } });
    await claimRoom(http, '123456');
    const p1 = await helloOpen(wsUrl, { role: 'publisher', code: '123456' });
    const sock = new Sock(wsUrl);
    await sock.open();
    sock.send(helloMsg({ code: '123456' }));
    expect((await sock.recv((m) => m.type === 'error')).code).toBe(1004);
    expect(await sock.expectClose()).toBe(4404);
    // 观众不受发布者上限影响
    const v = await helloOpen(wsUrl, { role: 'viewer', code: '123456' });
    expect(v.welcome.type).toBe('welcome');
    p1.sock.close();
    v.sock.close();
  });

  it('观众容量超限（注入 limits.viewers=1）→ error 1004 + close 4404', async () => {
    const { http, wsUrl } = await start({ limits: { viewers: 1 } });
    await claimRoom(http, '123456');
    const v1 = await helloOpen(wsUrl, { role: 'viewer', code: '123456' });
    const sock = new Sock(wsUrl);
    await sock.open();
    sock.send(helloMsg({ role: 'viewer', code: '123456' }));
    expect((await sock.recv((m) => m.type === 'error')).code).toBe(1004);
    expect(await sock.expectClose()).toBe(4404);
    v1.sock.close();
  });

  it('同 id 断线重连不受容量限制（新连接接管）', async () => {
    const { http, wsUrl } = await start({ limits: { publishers: 1 } });
    await claimRoom(http, '123456');
    const sameId = randomUUID();
    const p1 = await helloOpen(wsUrl, { role: 'publisher', code: '123456', id: sameId, name: 'P1' });
    const p2 = await helloOpen(wsUrl, { role: 'publisher', code: '123456', id: sameId, name: 'P1' });
    expect(p2.welcome.type).toBe('welcome');
    // 旧连接被接管关闭
    expect(await p1.sock.expectClose()).toBe(1000);
    p2.sock.close();
  });

  it('hello 字段形状非法 → error 1002 且连接保持（可重试 hello）', async () => {
    const { http, wsUrl } = await start();
    await claimRoom(http, '123456');
    const sock = new Sock(wsUrl);
    await sock.open();
    sock.send(helloMsg({ role: 'hacker' }));
    expect((await sock.recv((m) => m.type === 'error')).code).toBe(1002);
    await sock.recvNone(150); // 未被关闭
    // 随后正确 hello 仍可成功
    sock.send(helloMsg({ code: '123456' }));
    expect((await sock.recv((m) => m.type === 'welcome')).roomId).toBe('default');
    sock.close();
  });

  it('已 hello 后重复 hello 静默忽略', async () => {
    const { http, wsUrl } = await start();
    await claimRoom(http, '123456');
    const { sock } = await helloOpen(wsUrl, { role: 'viewer', code: '123456' });
    sock.send(helloMsg({ role: 'viewer', code: '123456' }));
    await sock.recvNone(200);
    sock.close();
  });
});
