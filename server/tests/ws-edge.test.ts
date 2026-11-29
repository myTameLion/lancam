// WS 边界场景：hello 超时、同 id 接管、多观众扇出、角色不匹配、bye 语义。
import { afterEach, describe, expect, it } from 'vitest';
import { claimRoom, cleanupAll, Sock, start } from './helpers.js';

afterEach(() => cleanupAll());

const uuid = (n: number) => `00000000-0000-4000-8000-0000000000${n.toString().padStart(2, '0')}`;

function helloPublisher(sock: Sock, id: string, code: string, name: string): void {
  sock.send({ type: 'hello', role: 'publisher', code, id, name, protoVersion: 1 });
}
function helloViewer(sock: Sock, id: string, code: string): void {
  sock.send({ type: 'hello', role: 'viewer', code, id, name: 'viewer', protoVersion: 1 });
}

describe('WS 边界场景', () => {
  it('hello 超时（可注入短超时）：先 error 1005 再 4400 关闭', async () => {
    const { wsUrl } = await start({ helloTimeoutMs: 120 });
    const sock = new Sock(wsUrl);
    await sock.open();
    // 不发 hello，等超时
    const err = await sock.recv((m) => m.type === 'error', 2000);
    expect(err.code).toBe(1005);
    const code = await new Promise<number>((resolve) => sock.ws.on('close', (c) => resolve(c)));
    expect(code).toBe(4400);
  });

  it('同 id 重复 hello：新连接接管旧连接，广播 left(disconnect)→joined', async () => {
    const { wsUrl, http } = await start();
    await claimRoom(http, '246810');
    const viewer = new Sock(wsUrl);
    await viewer.open();
    helloViewer(viewer, uuid(90), '246810');
    await viewer.recv((m) => m.type === 'welcome');

    const pub1 = new Sock(wsUrl);
    await pub1.open();
    helloPublisher(pub1, uuid(91), '246810', 'Pub-A');
    await viewer.recv((m) => m.type === 'publisher-joined' && m.id === uuid(91));

    // 同 id 新连接接管：旧连接被关，观众看到 left(disconnect) → joined
    const pub2 = new Sock(wsUrl);
    await pub2.open();
    helloPublisher(pub2, uuid(91), '246810', 'Pub-A2');
    const left = await viewer.recv((m) => m.type === 'publisher-left' && m.id === uuid(91), 2000);
    expect(left.reason).toBe('disconnect');
    const joined = await viewer.recv((m) => m.type === 'publisher-joined' && m.id === uuid(91), 2000);
    expect(joined.name).toBe('Pub-A2');
    const closed = await new Promise<number>((resolve) => pub1.ws.on('close', (c) => resolve(c)));
    expect(closed).not.toBeUndefined();
  });

  it('多观众扇出：publisher stats/media-state 精确送达每个观众且带 from', async () => {
    const { wsUrl, http } = await start();
    await claimRoom(http, '135790');
    const pub = new Sock(wsUrl);
    await pub.open();
    helloPublisher(pub, uuid(80), '135790', 'Cam');
    await pub.recv((m) => m.type === 'welcome');

    const v1 = new Sock(wsUrl);
    await v1.open();
    helloViewer(v1, uuid(81), '135790');
    await v1.recv((m) => m.type === 'welcome');
    await pub.recv((m) => m.type === 'viewer-joined' && m.id === uuid(81));

    const v2 = new Sock(wsUrl);
    await v2.open();
    helloViewer(v2, uuid(82), '135790');
    await v2.recv((m) => m.type === 'welcome');

    pub.send({ type: 'stats', encFps: 30, bitrateBps: 4_000_000, encodeMs: 9, batteryPct: 88, thermal: 'none' });
    for (const v of [v1, v2]) {
      const s = await v.recv((m) => m.type === 'stats', 2000);
      expect(s.from).toBe(uuid(80));
      expect(s.encFps).toBe(30);
    }
    // 观众之间互不串扰：v1 不应收到 v2 相关广播（viewer-joined 只发发布者）
    await v1.recvNone(150);
  });

  it('角色不匹配：viewer 发 offer → 1002 且连接保持', async () => {
    const { wsUrl, http } = await start();
    await claimRoom(http, '112233');
    const pub = new Sock(wsUrl);
    await pub.open();
    helloPublisher(pub, uuid(70), '112233', 'Cam');
    await pub.recv((m) => m.type === 'welcome');
    const viewer = new Sock(wsUrl);
    await viewer.open();
    helloViewer(viewer, uuid(71), '112233');
    await viewer.recv((m) => m.type === 'welcome');
    await pub.recv((m) => m.type === 'viewer-joined');

    viewer.send({ type: 'offer', to: uuid(70), sdp: 'fake-sdp' }); // offer 恒为发布者发起（D-004）
    const err = await viewer.recv((m) => m.type === 'error', 2000);
    expect(err.code).toBe(1002);
    expect(viewer.ws.readyState).toBe(1); // 1002 不关闭连接（契约处置）
  });

  it('bye：发布者主动退出 → 观众收到 left(reason=bye)，服务端健康', async () => {
    const { wsUrl, http } = await start();
    await claimRoom(http, '445566');
    const pub = new Sock(wsUrl);
    await pub.open();
    helloPublisher(pub, uuid(60), '445566', 'Cam');
    await pub.recv((m) => m.type === 'welcome');
    const viewer = new Sock(wsUrl);
    await viewer.open();
    helloViewer(viewer, uuid(61), '445566');
    await viewer.recv((m) => m.type === 'welcome');
    await pub.recv((m) => m.type === 'viewer-joined');

    pub.send({ type: 'bye' });
    const left = await viewer.recv((m) => m.type === 'publisher-left' && m.id === uuid(60), 2000);
    expect(left.reason).toBe('bye');

    // 服务端未受影响：新连接正常握手
    const after = new Sock(wsUrl);
    await after.open();
    helloViewer(after, uuid(62), '445566');
    const w = await after.recv((m) => m.type === 'welcome', 2000);
    expect(w.publishers).toHaveLength(0);
  });

  it('配对码覆盖式 claim（D-016）：旧码立即失效、新码生效', async () => {
    const { wsUrl, http } = await start();
    await claimRoom(http, '111111');
    // 覆盖 claim
    const second = await claimRoom(http, '222222');
    expect(second.body.ok).toBe(true);

    // 旧码 hello → 1001 + 4401
    const stale = new Sock(wsUrl);
    await stale.open();
    helloPublisher(stale, uuid(50), '111111', 'Old');
    const err = await stale.recv((m) => m.type === 'error', 2000);
    expect(err.code).toBe(1001);
    const staleClosed = await new Promise<number>((resolve) => stale.ws.on('close', (c) => resolve(c)));
    expect(staleClosed).toBe(4401);

    // 新码 hello → welcome
    const fresh = new Sock(wsUrl);
    await fresh.open();
    helloPublisher(fresh, uuid(51), '222222', 'New');
    const w = await fresh.recv((m) => m.type === 'welcome', 2000);
    expect(w.roomId).toBe('default');
  });
});
