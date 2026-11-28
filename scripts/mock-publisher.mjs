#!/usr/bin/env node
// 模拟发布器：无真实媒体能力，用于集成测试观众端的信令链路、机位列表、统计面板与控制通路。
// 用法：node scripts/mock-publisher.mjs --url ws://localhost:8080/ws --code 123456 --name MockCam-1 [--count 2]
import { WebSocket } from "ws";

const args = Object.fromEntries(process.argv.slice(2).reduce((acc, v, i, a) => {
  if (v.startsWith("--")) acc.push([v.slice(2), a[i + 1] && !a[i + 1].startsWith("--") ? a[i + 1] : true]);
  return acc;
}, []));

const url = args.url ?? "ws://localhost:8080/ws";
const code = String(args.code ?? "123456");
const count = Number(args.count ?? 1);

const cam = (n) => ({
  id: `mock-${n}-${Math.random().toString(36).slice(2, 10)}`,
  name: `${args.name ?? "MockCam"}-${n}`,
});

for (let i = 1; i <= count; i++) runPublisher(cam(i), i);

function runPublisher(cam, idx) {
  const ws = new WebSocket(url);
  let hi = false;
  const state = { tier: { width: 1920, height: 1080, fps: 30, bitrateBps: 4000000, label: "1080p30" } };

  ws.on("open", () => {
    send({ type: "hello", role: "publisher", code, id: cam.id, name: cam.name, protoVersion: 1 });
  });
  ws.on("message", (buf) => {
    const m = JSON.parse(buf.toString());
    switch (m.type) {
      case "welcome":
        hi = true;
        log(`已加入房间（在房发布者 ${m.publishers.length}，观众 ${m.viewerCount}）`);
        break;
      case "viewer-joined":
        log(`观众加入 ${m.id}（等待对方 watch 后本应 offer；mock 无媒体能力，仅维持信令）`);
        break;
      case "watch":
        log(`收到 watch（viewer=${m.viewerId}）——mock 不发真实 offer`);
        sendMediaState("set");
        break;
      case "control":
        log(`控制 ${m.action} ${JSON.stringify(m.payload)} → ack`);
        send({ type: "control-ack", to: m.from, action: m.action, ok: true, message: "mock 已执行" });
        if (m.action === "set-tier" && m.payload?.tier !== "auto") {
          const t = { "1080p30": [1920, 1080, 30, 4e6], "1080p60": [1920, 1080, 60, 8e6], "1440p30": [2560, 1440, 30, 1e7], "2160p30": [3840, 2160, 30, 2e7], "2160p60": [3840, 2160, 60, 3.5e7] }[m.payload.tier];
          if (t) { state.tier = { width: t[0], height: t[1], fps: t[2], bitrateBps: t[3], label: m.payload.tier }; sendMediaState("set"); }
        }
        break;
      case "answer":
      case "ice":
        break; // 无媒体，静默
      case "error":
        log(`error ${m.code}: ${m.message}`);
        break;
      default:
        break;
    }
  });
  ws.on("close", (c) => { log(`连接关闭 ${c}，5s 后重连`); hi = false; setTimeout(() => runPublisher(cam, idx), 5000); });
  ws.on("error", (e) => log(`WS 错误 ${e.message}`));

  // 1Hz stats（连接建立后）
  const timer = setInterval(() => {
    if (!hi) return;
    const encFps = state.tier.fps + Math.round((Math.random() - 0.5) * 2);
    send({
      type: "stats",
      encFps,
      bitrateBps: state.tier.bitrateBps + Math.round((Math.random() - 0.5) * 2e5),
      encodeMs: 8 + Math.round(Math.random() * 6),
      batteryPct: 80 - idx,
      thermal: "none",
    });
  }, 1000);
  ws.on("close", () => clearInterval(timer));

  function sendMediaState(reason) { send({ type: "media-state", tier: state.tier, reason }); }
  function send(o) { if (ws.readyState === 1) ws.send(JSON.stringify(o)); }
  function log(s) { console.log(`[${cam.name}] ${s}`); }
}

process.on("SIGINT", () => { console.log("mock-publisher 退出"); process.exit(0); });
