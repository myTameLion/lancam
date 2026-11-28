// 在场广播契约测试：publisher-joined/left → 全房间除自己；viewer-joined/left → 仅发布者。

import { randomUUID } from 'node:crypto';
import { afterEach, describe, expect, it } from 'vitest';
import { claimRoom, cleanupAll, helloOpen, start } from './helpers.js';

afterEach(() => cleanupAll());

describe('WS 在场广播', () => {
  it('两个观众 + 一个发布者：发布者收 viewer-joined，观众互不收', async () => {
    const { http, wsUrl } = await start();
    await claimRoom(http, '123456');
    const p = await helloOpen(wsUrl, { role: 'publisher', code: '123456', name: 'Mi 14' });
    const v1 = await helloOpen(wsUrl, { role: 'viewer', code: '123456' });
    // viewer-joined 只发发布者
    expect(await p.sock.recv((m) => m.type === 'viewer-joined')).toEqual({ type: 'viewer-joined', id: v1.id });
    const v2 = await helloOpen(wsUrl, { role: 'viewer', code: '123456' });
    expect(await p.sock.recv((m) => m.type === 'viewer-joined')).toEqual({ type: 'viewer-joined', id: v2.id });
    // 观众不收 viewer-joined
    await v1.sock.recvNone(200);
    await v2.sock.recvNone(200);
  });

  it('publisher-joined 发给全房间除自己（观众与其他发布者都收）', async () => {
    const { http, wsUrl } = await start();
    await claimRoom(http, '123456');
    const p1 = await helloOpen(wsUrl, { role: 'publisher', code: '123456', name: 'P1' });
    const v1 = await helloOpen(wsUrl, { role: 'viewer', code: '123456' });
    await p1.sock.recv((m) => m.type === 'viewer-joined');
    const p2 = await helloOpen(wsUrl, { role: 'publisher', code: '123456', name: 'P2' });
    const joinedV = await v1.sock.recv((m) => m.type === 'publisher-joined');
    expect(joinedV).toEqual({
      type: 'publisher-joined',
      id: p2.id,
      name: 'P2',
      connectedAt: expect.any(String),
    });
    const joinedP1 = await p1.sock.recv((m) => m.type === 'publisher-joined');
    expect(joinedP1.id).toBe(p2.id);
    p1.sock.close();
    v1.sock.close();
    p2.sock.close();
  });

  it('发布者断开 → 全房间收 publisher-left(reason disconnect)', async () => {
    const { http, wsUrl } = await start();
    await claimRoom(http, '123456');
    const p = await helloOpen(wsUrl, { role: 'publisher', code: '123456', name: 'P' });
    const v1 = await helloOpen(wsUrl, { role: 'viewer', code: '123456' });
    const v2 = await helloOpen(wsUrl, { role: 'viewer', code: '123456' });
    await p.sock.recv((m) => m.type === 'viewer-joined' && m.id === v1.id);
    await p.sock.recv((m) => m.type === 'viewer-joined' && m.id === v2.id);
    p.sock.close();
    expect(await v1.sock.recv((m) => m.type === 'publisher-left')).toEqual({
      type: 'publisher-left',
      id: p.id,
      reason: 'disconnect',
    });
    expect(await v2.sock.recv((m) => m.type === 'publisher-left')).toEqual({
      type: 'publisher-left',
      id: p.id,
      reason: 'disconnect',
    });
  });

  it('观众断开 → 仅发布者收 viewer-left（无 reason 字段，观众不收）', async () => {
    const { http, wsUrl } = await start();
    await claimRoom(http, '123456');
    const p1 = await helloOpen(wsUrl, { role: 'publisher', code: '123456', name: 'P1' });
    const p2 = await helloOpen(wsUrl, { role: 'publisher', code: '123456', name: 'P2' });
    const v1 = await helloOpen(wsUrl, { role: 'viewer', code: '123456' });
    const v2 = await helloOpen(wsUrl, { role: 'viewer', code: '123456' });
    await p1.sock.recv((m) => m.type === 'viewer-joined' && m.id === v1.id);
    await p1.sock.recv((m) => m.type === 'viewer-joined' && m.id === v2.id);
    await p2.sock.recv((m) => m.type === 'viewer-joined' && m.id === v1.id);
    await p2.sock.recv((m) => m.type === 'viewer-joined' && m.id === v2.id);
    await p1.sock.recv((m) => m.type === 'publisher-joined');
    v1.sock.close();
    // 两个发布者都收到 viewer-left；形状上无 reason
    expect(await p1.sock.recv((m) => m.type === 'viewer-left')).toEqual({ type: 'viewer-left', id: v1.id });
    expect(await p2.sock.recv((m) => m.type === 'viewer-left')).toEqual({ type: 'viewer-left', id: v1.id });
    // 另一位观众不收
    await v2.sock.recvNone(200);
  });

  it('发布者断开后同 id 重连 → 观众先收 left 再收 joined（自动重新 watch 依据）', async () => {
    const { http, wsUrl } = await start();
    await claimRoom(http, '123456');
    const pid = randomUUID();
    const p1 = await helloOpen(wsUrl, { role: 'publisher', code: '123456', id: pid, name: 'P' });
    const v = await helloOpen(wsUrl, { role: 'viewer', code: '123456' });
    await p1.sock.recv((m) => m.type === 'viewer-joined');
    p1.sock.close();
    const left = await v.sock.recv((m) => m.type === 'publisher-left');
    expect(left).toEqual({ type: 'publisher-left', id: pid, reason: 'disconnect' });
    const p2 = await helloOpen(wsUrl, { role: 'publisher', code: '123456', id: pid, name: 'P' });
    const joined = await v.sock.recv((m) => m.type === 'publisher-joined');
    expect(joined.id).toBe(pid);
    p2.sock.close();
    v.sock.close();
  });
});
