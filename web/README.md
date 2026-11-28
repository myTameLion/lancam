# LanCam Web —— 观众端（Vue 3 + Vite）

> 契约版本：1.1.0（信令协议见 `shared/contracts/api.yaml`）

观众端单页应用：配对（二维码 + 配对码）、多机位播放与切换、统计面板、反向远程控制、延迟校准计时器页（`/timer`）。

## 开发

```bash
npm run dev        # Vite dev server（/api 与 /ws 代理到 localhost:8080）
npm run build      # vue-tsc 类型检查 + vite build → dist/
npm run test       # vitest（stats/messages/pair/signaling/format 纯逻辑单测）
```

## 结构

- `src/lib/`：纯逻辑模块（signaling / webrtc / stats / messages / pair / store / chart / format / uuid），信令消息类型全集按契约定义；
- `src/components/`：PairCard（配对）、VideoStage（视频区）、CameraStrip（机位列表）、ControlBar（反向控制）、StatsPanel（统计）、ErrorBanner、ToastHost；
- `src/views/`：HomeView（主页面）、TimerView（`/timer` 计时器）。

## 契约要点

- offer 方恒为发布者；观众收到 offer 新建/替换 PC 并应答（重复 offer = 重协商）；
- `playoutDelayHint=0`（D-005）、ICE host-only（D-004）；
- `set-tier` 控制消息支持可选 `ratio`（1.1.0，D-017），当前 UI 仅下发 tier，ratio 留待后续。