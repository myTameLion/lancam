// WS 健壮性：恶意/畸形帧不得击穿服务端，且后续正常信令仍然可用。
// 注意：maxPayload = 1MB（constants.ts），超限帧由 ws 层以 1009 断开该连接——这是预期防护行为，
// 此处验证的是"断开后服务端自身仍健康"，以及"限内畸形帧被静默忽略"。
import { afterEach, describe, expect, it } from 'vitest';
import { claimRoom, cleanupAll, Sock, start } from './helpers.js';

afterEach(() => cleanupAll());

describe('WS 健壮性', () => {
  it('限内非法 JSON / 二进制 / 非对象帧：静默忽略，连接保持，hello 照常', async () => {
    const { wsUrl } = await start();
    const sock = new Sock(wsUrl);
    await sock.open();

    sock.ws.send('not-json-at-all'); // 非法 JSON
    sock.ws.send(Buffer.from([0x00, 0xff, 0x10])); // 二进制帧
    sock.ws.send('[1,2,3]'); // 数组
    sock.ws.send('42'); // 数字
    sock.ws.send('"str"'); // 字符串
    sock.ws.send('null'); // null
    sock.ws.send('{"type":"flood","pad":"' + 'a'.repeat(256 * 1024) + '"}'); // 限内大帧，未知 type

    // 连接仍然存活：正常 hello 应照常得到 welcome/error（未 claim → 1001）
    sock.send({ type: 'hello', role: 'viewer', code: '', id: '00000000-0000-4000-8000-000000000001', name: 'v', protoVersion: 1 });
    const m = await sock.recv((x) => x.type === 'welcome' || x.type === 'error');
    expect(['welcome', 'error']).toContain(m.type);
  });

  it('畸形帧不影响其他连接的正常会话', async () => {
    const { wsUrl, http } = await start();
    await claimRoom(http, '123456');
    const good = new Sock(wsUrl);
    await good.open();
    good.send({ type: 'hello', role: 'viewer', code: '123456', id: '00000000-0000-4000-8000-00000000000a', name: 'good', protoVersion: 1 });
    await good.recv((m) => m.type === 'welcome');

    const evil = new Sock(wsUrl);
    await evil.open();
    evil.send({ type: 'hello', role: 'viewer', code: '123456', id: '00000000-0000-4000-8000-00000000000c', name: 'evil', protoVersion: 1 });
    await evil.recv((m) => m.type === 'welcome');
    evil.ws.send('garbage');
    evil.ws.send(Buffer.from([1, 2, 3]));
    evil.ws.send('{"type":"offer","to":"00000000-0000-4000-8000-0000000000ff","sdp":"x"}'); // 无效寻址 → 1002
    const err = await evil.recv((m) => m.type === 'error');
    expect(err.code).toBe(1002);

    // good 连接未受影响：未知 type 静默、连接保持
    good.send({ type: 'ping-like-unknown' });
    await good.recvNone(200);
    expect(good.ws.readyState).toBe(1);
  });

  it('超限帧（>1MB）触发 1009 断开该连接，但服务端仍健康', async () => {
    const { wsUrl, http } = await start();
    await claimRoom(http, '222222');

    const big = new Sock(wsUrl);
    await big.open();
    big.ws.send('{"type":"flood","pad":"' + 'a'.repeat(2 * 1024 * 1024) + '"}');
    // 该连接被服务端断开（1009 Message Too Big；传输层也可能先报 1006）
    const code = await new Promise<number>((resolve) => big.ws.on('close', (c) => resolve(c)));
    expect([1006, 1009]).toContain(code);

    // 服务端未受影响：新连接正常走完握手
    const sock = new Sock(wsUrl);
    await sock.open();
    sock.send({ type: 'hello', role: 'viewer', code: '222222', id: '00000000-0000-4000-8000-00000000000b', name: 'after-big', protoVersion: 1 });
    const m = await sock.recv((x) => x.type === 'welcome');
    expect(m.roomId).toBe('default');
  });

  it('极速连断 20 次后服务端仍正常', async () => {
    const { wsUrl, http } = await start();
    await claimRoom(http, '654321');
    for (let i = 0; i < 20; i++) {
      const s = new Sock(wsUrl);
      await s.open();
      s.ws.close();
    }
    const sock = new Sock(wsUrl);
    await sock.open();
    sock.send({ type: 'hello', role: 'viewer', code: '654321', id: '00000000-0000-4000-8000-00000000000d', name: 'after', protoVersion: 1 });
    const m = await sock.recv((x) => x.type === 'welcome');
    expect(m.roomId).toBe('default');
  });
});
