// HTTP API 契约测试：/api/health、/api/info（绝不含配对码）、/api/room claim。

import { randomUUID } from 'node:crypto';
import { afterEach, describe, expect, it } from 'vitest';
import { claimRoom, cleanupAll, helloOpen, Sock, start } from './helpers.js';

afterEach(() => cleanupAll());

describe('HTTP API（契约 1.0.0）', () => {
  it('GET /api/health 返回契约形状', async () => {
    const { http } = await start();
    const res = await fetch(`${http}/api/health`);
    expect(res.status).toBe(200);
    expect(await res.json()).toEqual({
      ok: true,
      uptimeSec: expect.any(Number),
      pubCount: 0,
      viewerCount: 0,
      version: '1.0.0',
    });
  });

  it('GET /api/health 计数只算已 hello 的连接', async () => {
    const { http, wsUrl } = await start();
    await claimRoom(http, '111111');
    // 连接但未 hello：不计入
    const raw = new Sock(wsUrl);
    await raw.open();
    await helloOpen(wsUrl, { role: 'publisher', code: '111111' });
    await helloOpen(wsUrl, { role: 'viewer', code: '111111' });
    const body = await (await fetch(`${http}/api/health`)).json();
    expect(body.pubCount).toBe(1);
    expect(body.viewerCount).toBe(1);
    raw.close();
  });

  it('GET /api/info 形状正确且绝不含配对码（D-016）', async () => {
    const { http, s, wsUrl } = await start();
    await claimRoom(http, '654321');
    const { sock, id } = await helloOpen(wsUrl, { role: 'publisher', code: '654321', name: 'Mi 14' });
    const res = await fetch(`${http}/api/info`);
    expect(res.status).toBe(200);
    const body = await res.json();
    // 顶层字段白名单：从形状上排除任何配对码字段
    expect(Object.keys(body).sort()).toEqual(['lanHints', 'protocolVersion', 'publishers', 'roomId', 'startedAt']);
    expect(body.roomId).toBe('default');
    expect(body.protocolVersion).toBe(1);
    expect(Number.isNaN(new Date(body.startedAt).getTime())).toBe(false);
    expect(body.publishers).toEqual([{ id, name: 'Mi 14', connectedAt: expect.any(String) }]);
    expect(Object.keys(body.lanHints).sort()).toEqual(['httpPort', 'ipv4']);
    expect(body.lanHints.httpPort).toBe(s.port);
    expect(Array.isArray(body.lanHints.ipv4)).toBe(true);
    for (const ip of body.lanHints.ipv4) expect(typeof ip).toBe('string');
    sock.close();
  });

  it('POST /api/room claim 成功', async () => {
    const { http } = await start();
    const { status, body } = await claimRoom(http, '123456');
    expect(status).toBe(200);
    expect(body).toEqual({ ok: true, code: '123456' });
  });

  it('POST /api/room 覆盖式 claim：旧码失效，新码生效', async () => {
    const { http, wsUrl } = await start();
    expect((await claimRoom(http, '111111')).status).toBe(200);
    expect((await claimRoom(http, '222222')).status).toBe(200);
    // 旧码 hello → 1001 + 4401
    const oldSock = new Sock(wsUrl);
    await oldSock.open();
    oldSock.send({ type: 'hello', role: 'publisher', code: '111111', id: randomUUID(), name: 'x', protoVersion: 1 });
    expect((await oldSock.recv((m) => m.type === 'error')).code).toBe(1001);
    expect(await oldSock.expectClose()).toBe(4401);
    // 新码 hello → welcome
    const { sock } = await helloOpen(wsUrl, { role: 'publisher', code: '222222' });
    sock.close();
  });

  it.each(['12345', '1234567', '12a456', '', 'abcdef', null, 123456, undefined])(
    'POST /api/room 非法码 %j → 400 {ok:false}',
    async (code) => {
      const { http } = await start();
      const res = await fetch(`${http}/api/room`, {
        method: 'POST',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ action: 'claim', code }),
      });
      expect(res.status).toBe(400);
      expect((await res.json()).ok).toBe(false);
    },
  );

  it('POST /api/room 非法 action / 非法 JSON → 400 {ok:false}', async () => {
    const { http } = await start();
    const res1 = await fetch(`${http}/api/room`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ action: 'release', code: '123456' }),
    });
    expect(res1.status).toBe(400);
    expect((await res1.json()).ok).toBe(false);
    const res2 = await fetch(`${http}/api/room`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: 'not-json',
    });
    expect(res2.status).toBe(400);
    expect((await res2.json()).ok).toBe(false);
  });

  it('未知 /api 路径 → 404 JSON', async () => {
    const { http } = await start();
    const res = await fetch(`${http}/api/unknown`);
    expect(res.status).toBe(404);
    const body = await res.json();
    expect(body.ok).toBe(false);
  });

  it('契约外方法/路径组合（如 GET /api/room）→ 404 JSON', async () => {
    const { http } = await start();
    const res = await fetch(`${http}/api/room`);
    expect(res.status).toBe(404);
    expect((await res.json()).ok).toBe(false);
  });
});
