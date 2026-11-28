# 契约变更与决策记录

> 新条目插最上方。决策编号 D-XXX 永不复用。各模块 README 登记的契约版本以此文件与 `VERSION` 为准。

## [1.1.0] - 2026-11-28（真机反馈需求变更）

- 决策 D-017（需求变更）：新增**画面比例**能力——`set-tier` 控制消息 payload 增加可选 `ratio`（"16:9"|"4:3"|"1:1"，缺省保持当前比例）；`media-state.tier` 增加 `ratio` 字段，`width/height` 改为实际采集分辨率口径（档位高度保持，宽度=高×比例，如 1080p30+4:3 → 1440x1080）。比例可用性按相机输出尺寸能力探测裁剪（复用 F-CAM-05 口径）。影响：android / web（web 可透传 ratio，忽略亦可向后兼容）。
- 需求变更（真机反馈）：手机端需可切换分辨率/帧率档位与画面比例（此前仅观众端可切，F-CAM-02 说明扩充 + 新增 F-CAM-06）；Android 端沉浸式 UI 与控制条自动隐藏（新增 F-UX-05）。
- 手机端翻转报错为 Bug 修复（CameraDevice.close 异步竞态导致重开失败），不入册。

## [1.0.0] - 2026-11-28（项目立项，v1.0 开发基线）

- 决策 D-001：传输栈采用 WebRTC P2P（Android libwebrtc → 浏览器原生播放），无媒体服务器。局域网 ICE 仅 host 候选，无 STUN/TURN。理由：延迟最优 + 浏览器零安装播放 + 借力 GCC/NACK/PLI/pacer 工业级实现。
- 决策 D-002：信令自建：Node.js ≥20 + TypeScript + `ws@8`，同进程托管 web 构建产物，部署单进程。信令消息为 JSON 文本帧，契约见 `contracts/api.yaml`。
- 决策 D-003：默认编码 H.264（High Profile）；H.265 仅双端能力探测通过时作为可选项（V2，F-ENC-04）。
- 决策 D-004：ICE host-only，无 STUN/TURN，禁 TCP 候选；offer 方恒为发布者（手机端）。
- 决策 D-005：接收端 `playoutDelayHint=0` + jitter buffer 上限 ~100ms；延迟优先于抗抖动。
- 决策 D-006：网络恶化时保序降级原则：分辨率 → 码率 → 帧率（帧率最后降）。
- 决策 D-007：V1 纯视频，无音频。
- 决策 D-008：~~V1 单观众~~（已由 D-010 取代）。
- 决策 D-009：观众端跑 http 明文（RTCPeerConnection 在 Chrome/Edge 非 localhost http 下可用）；预留自签 HTTPS 引导预案。
- 决策 D-010（需求变更，取代 D-008）：房间模型为**多发布者（≤8）+ 多观众（≤4）mesh 直连**；机位切换 = 观众端展示切换（切换展示的 video 元素），不重协商。影响：server / web / android。
- 决策 D-011（需求变更）：档位 1080p30（默认）/1080p60/1440p30/2160p30（4K）/2160p60（实验），码率 4/8/10/20/35 Mbps；H.264 High Profile；4K 需 Camera 尺寸 ∩ MediaCodec AVC 上限探测通过，否则 UI 明示回落。影响：android / web。
- 决策 D-012（需求变更）：Android 拆分 `lan-stream-sdk`（纯 Kotlin、零 AndroidX；依赖 stream-webrtc-android 1.3.10 + OkHttp 4.12.0）与 `app`（演示壳）；能力经 `LanCamEngine` 门面暴露。影响：android。
- 决策 D-013：发布形态：`release/`（单文件 server bundle + web 构建产物）随仓库提交；根目录提供 `start-web` 一键启动与 `LanCam-v1.0.0.apk`；GitHub Release 同步附件。
- 决策 D-014：ABR V1.0 用 libwebrtc `degradationPreference=MAINTAIN_FRAMERATE`（内建：拥塞保帧率降分辨率）+ 手动档位切换走 `adaptOutputFormat`，不自研控制环。
- 决策 D-015：契约 v1 无应用层 ping/pong；保活用 WS 协议层 ping（服务端 30s 间隔，60s 无响应断开）；客户端凭 close 事件自恢复。
- 决策 D-016：配对码由观众端页面生成并 `POST /api/room {action:"claim"}` 写入服务端（覆盖式 claim）；`/api/info` 不下发配对码，发布者（手机）必须经 hello 校验。威胁模型按"局域网可信"标注于 README。
