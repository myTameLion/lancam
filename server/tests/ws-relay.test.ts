// 寻址转发契约测试：watch/offer/answer/ice/control/control-ack 的 to/from 改写、
// 无效寻址 → error 1002（不关闭）、重复 watch 照常转发。

import { randomUUID } from 'node:crypto';
import { afterEach, describe, expect, it } from 'vitest';
import { claimRoom, cleanupAll, helloOpen, start, type OpenedClient, type Started } from './helpers.js';

afterEach(() => cleanupAll());

/** 搭建 1 发布者 + 2 观众场景，并清空在场广播 */
async function setupRelay(): Promise<Started & { p: OpenedClient; v1: OpenedClient; v2: OpenedClient }> {
  const started = await start();
  await claimRoom(started.http, '123456');
  const p = await helloOpen(started.wsUrl, { role: 'publisher', code: '123456', name: 'P' });
  const v1 = await helloOpen(started.wsUrl, { role: 'viewer', code: '123456' });
  const v2 = await helloOpen(started.wsUrl, { role: 'viewer', code: '123456' });
  await p.sock.recv((m) => m.type === 'viewer-joined');
  await p.sock.recv((m) => m.type === 'viewer-joined');
  return { ...started, p, v1, v2 };
}

describe('WS 寻址转发', () => {
  it('watch：publisherId 改写为 viewerId', async () => {
    const { p, v1 } = await setupRelay();
    v1.sock.send({ type: 'watch', publisherId: p.id });
    expect(await p.sock.recv((m) => m.type === 'watch')).toEqual({ type: 'watch', viewerId: v1.id });
  });

  it('offer：to 改写为 from，仅目标观众收到', async () => {
    const { p, v1, v2 } = await setupRelay();
    p.sock.send({ type: 'offer', to: v1.id, sdp: 'v=0 offer' });
    expect(await v1.sock.recv((m) => m.type === 'offer')).toEqual({ type: 'offer', from: p.id, sdp: 'v=0 offer' });
    await v2.sock.recvNone(150);
  });

  it('answer：viewer → publisher，to 改写为 from', async () => {
    const { p, v1 } = await setupRelay();
    v1.sock.send({ type: 'answer', to: p.id, sdp: 'v=0 answer' });
    expect(await p.sock.recv((m) => m.type === 'answer')).toEqual({ type: 'answer', from: v1.id, sdp: 'v=0 answer' });
  });

  it('ice 双向：candidate 原样透传并附加 from', async () => {
    const { p, v1 } = await setupRelay();
    const candidate = {
      candidate: 'candidate:1 1 UDP 2122254331 192.168.1.20 50000 typ host',
      sdpMid: '0',
      sdpMLineIndex: 0,
    };
    v1.sock.send({ type: 'ice', to: p.id, candidate });
    expect(await p.sock.recv((m) => m.type === 'ice')).toEqual({ type: 'ice', from: v1.id, candidate });
    p.sock.send({ type: 'ice', to: v1.id, candidate });
    expect(await v1.sock.recv((m) => m.type === 'ice')).toEqual({ type: 'ice', from: p.id, candidate });
  });

  it('control → control-ack 回程（含失败 ack 的 message）', async () => {
    const { p, v1 } = await setupRelay();
    v1.sock.send({ type: 'control', to: p.id, action: 'torch', payload: { on: true } });
    expect(await p.sock.recv((m) => m.type === 'control')).toEqual({
      type: 'control',
      from: v1.id,
      action: 'torch',
      payload: { on: true },
    });
    p.sock.send({ type: 'control-ack', to: v1.id, action: 'torch', ok: true });
    expect(await v1.sock.recv((m) => m.type === 'control-ack')).toEqual({
      type: 'control-ack',
      from: p.id,
      action: 'torch',
      ok: true,
    });
    p.sock.send({ type: 'control-ack', to: v1.id, action: 'set-tier', ok: false, message: '档位不支持' });
    expect(await v1.sock.recv((m) => m.type === 'control-ack' && m.ok === false)).toEqual({
      type: 'control-ack',
      from: p.id,
      action: 'set-tier',
      ok: false,
      message: '档位不支持',
    });
  });

  it('重复 watch 同一发布者照常转发（= 请求重协商）', async () => {
    const { p, v1 } = await setupRelay();
    v1.sock.send({ type: 'watch', publisherId: p.id });
    await p.sock.recv((m) => m.type === 'watch');
    v1.sock.send({ type: 'watch', publisherId: p.id });
    await p.sock.recv((m) => m.type === 'watch');
  });

  it('无效 to/publisherId → error 1002 且连接保持', async () => {
    const { p, v1 } = await setupRelay();
    // watch 指向不存在的发布者
    v1.sock.send({ type: 'watch', publisherId: randomUUID() });
    expect((await v1.sock.recv((m) => m.type === 'error')).code).toBe(1002);
    // offer 指向不存在的观众
    p.sock.send({ type: 'offer', to: randomUUID(), sdp: 'x' });
    expect((await p.sock.recv((m) => m.type === 'error')).code).toBe(1002);
    // 连接保持：随后仍可正常转发
    v1.sock.send({ type: 'watch', publisherId: p.id });
    expect(await p.sock.recv((m) => m.type === 'watch')).toEqual({ type: 'watch', viewerId: v1.id });
  });

  it('角色不符的寻址 → error 1002', async () => {
    const { p, v1, v2 } = await setupRelay();
    // 观众不能发 offer（offer 方恒为发布者，D-004）
    v1.sock.send({ type: 'offer', to: p.id, sdp: 'x' });
    expect((await v1.sock.recv((m) => m.type === 'error')).code).toBe(1002);
    // 发布者不能 watch
    p.sock.send({ type: 'watch', publisherId: p.id });
    expect((await p.sock.recv((m) => m.type === 'error')).code).toBe(1002);
    // 发布者不能发 control（仅观众）
    p.sock.send({ type: 'control', to: v1.id, action: 'torch', payload: {} });
    expect((await p.sock.recv((m) => m.type === 'error')).code).toBe(1002);
    // 观众不能发 control-ack（仅发布者）
    v1.sock.send({ type: 'control-ack', to: v2.id, action: 'torch', ok: true });
    expect((await v1.sock.recv((m) => m.type === 'error')).code).toBe(1002);
    // 观众之间不互发 ice（mesh 为 发布者×观众）
    v1.sock.send({ type: 'ice', to: v2.id, candidate: {} });
    expect((await v1.sock.recv((m) => m.type === 'error')).code).toBe(1002);
  });
});
