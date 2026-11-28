// stats / media-state 契约测试：仅发布者 → 全部观众，转发附加 from，服务端不节流。

import { afterEach, describe, expect, it } from 'vitest';
import { claimRoom, cleanupAll, helloOpen, start, type OpenedClient, type Started } from './helpers.js';

afterEach(() => cleanupAll());

/** 搭建 1 发布者 + 2 观众场景，并清空在场广播 */
async function setup(): Promise<Started & { p: OpenedClient; v1: OpenedClient; v2: OpenedClient }> {
  const started = await start();
  await claimRoom(started.http, '123456');
  const p = await helloOpen(started.wsUrl, { role: 'publisher', code: '123456', name: 'P' });
  const v1 = await helloOpen(started.wsUrl, { role: 'viewer', code: '123456' });
  const v2 = await helloOpen(started.wsUrl, { role: 'viewer', code: '123456' });
  await p.sock.recv((m) => m.type === 'viewer-joined');
  await p.sock.recv((m) => m.type === 'viewer-joined');
  return { ...started, p, v1, v2 };
}

describe('WS stats / media-state', () => {
  it('stats 只广播给观众且带 from，不回发发布者', async () => {
    const { p, v1, v2 } = await setup();
    p.sock.send({
      type: 'stats',
      encFps: 30,
      bitrateBps: 4000000,
      encodeMs: 8.5,
      batteryPct: 88,
      thermal: 'none',
    });
    const expected = {
      type: 'stats',
      from: p.id,
      encFps: 30,
      bitrateBps: 4000000,
      encodeMs: 8.5,
      batteryPct: 88,
      thermal: 'none',
    };
    expect(await v1.sock.recv((m) => m.type === 'stats')).toEqual(expected);
    expect(await v2.sock.recv((m) => m.type === 'stats')).toEqual(expected);
    // 不回发发布者
    await p.sock.recvNone(200);
  });

  it('stats.batteryPct 允许 null（契约 number|null）', async () => {
    const { p, v1 } = await setup();
    p.sock.send({ type: 'stats', encFps: 0, bitrateBps: 0, encodeMs: 0, batteryPct: null, thermal: 'light' });
    expect(await v1.sock.recv((m) => m.type === 'stats')).toEqual({
      type: 'stats',
      from: p.id,
      encFps: 0,
      bitrateBps: 0,
      encodeMs: 0,
      batteryPct: null,
      thermal: 'light',
    });
  });

  it('media-state 只广播给观众且带 from', async () => {
    const { p, v1, v2 } = await setup();
    const tier = { width: 1920, height: 1080, fps: 30, bitrateBps: 4000000, label: '1080p30' };
    p.sock.send({ type: 'media-state', tier, reason: 'set' });
    expect(await v1.sock.recv((m) => m.type === 'media-state')).toEqual({
      type: 'media-state',
      from: p.id,
      tier,
      reason: 'set',
    });
    expect(await v2.sock.recv((m) => m.type === 'media-state')).toEqual({
      type: 'media-state',
      from: p.id,
      tier,
      reason: 'set',
    });
    await p.sock.recvNone(200);
  });

  it('观众发送 stats → error 1002（不关闭）', async () => {
    const { p, v1 } = await setup();
    v1.sock.send({ type: 'stats', encFps: 1, bitrateBps: 1, encodeMs: 1, batteryPct: 1, thermal: 'none' });
    expect((await v1.sock.recv((m) => m.type === 'error')).code).toBe(1002);
    // 连接保持：仍能正常 watch
    v1.sock.send({ type: 'watch', publisherId: p.id });
    expect(await p.sock.recv((m) => m.type === 'watch')).toEqual({ type: 'watch', viewerId: v1.id });
  });
});
