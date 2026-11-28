# LanCam —— 局域网无线摄像头

把手机（Android）变成局域网内的无线高清摄像头：电脑浏览器打开网页、扫码配对、零安装实时取景。最高支持 4K@30，多台手机多机位同时推流、一键切换，端到端延迟目标 ≤150ms（1080p30，5GHz WiFi）。

> **维护者与 AI Agent 请优先阅读《功能清单.md》**；契约与决策见 `shared/`（契约版本：1.0.0）。

## 架构一句话

Android（libwebrtc + Camera2/MediaCodec 硬编）── WebRTC P2P（LAN UDP 直连，ICE host-only）── 浏览器原生播放；Node.js 信令服务只转发控制消息与托管网页，不过媒体。

## 快速启动（观众端 + 发布端）

**前提**：手机与电脑同一局域网（建议 5GHz WiFi；路由器若开了"AP 隔离/客户端隔离"需关闭，或让手机直接开热点连电脑）。

### 方式一：一键启动（推荐，仅需 Node.js ≥ 20）

双击仓库根目录的 `start-web.cmd`（Windows）或运行 `pwsh ./start-web.ps1`：

1. 自动启动信令+网页服务（默认 `http://<本机IP>:8080`），约 2 秒后自动用默认浏览器打开该地址（可用 `PORT` 环境变量改端口）；
2. 浏览器打开该地址 → 显示配对二维码与配对码；
3. 手机安装根目录的 `LanCam-v*.apk` → 扫二维码（或手动输入 IP+配对码）→ 点"开始推流"；
4. PC 上出现画面，机位列表可切换多台手机。

### 方式二：开发模式

```bash
npm install            # 根目录（npm workspaces：server + web）
npm run build          # 构建 server + web
npm run dev:server     # 启动信令（默认 :8080）
npm run dev:web        # web 开发热更（Vite，代理到 :8080）
```

### 方式三：嵌入 SDK（其他 Android App 复用推流能力）

```kotlin
val engine = LanCamEngine(context)
engine.prepare(
    LanCamConfig(
        serverUrl = "ws://192.168.1.20:8080/ws",
        pairCode = "123456",
        deviceName = Build.MODEL,
        tier = Tier.TIER_1080P30,          // 4K 档位 TIER_2160P30 需设备能力探测通过
    )
)
engine.attachPreview(containerViewGroup)
engine.startStreaming()                     // 后续可 setTorch/setZoom/switchCamera/setTier
```

详见 `android/lan-stream-sdk/README.md`。

## 模块与契约版本

| 模块 | 说明 | 契约版本 |
|---|---|---|
| `shared/` | 契约与决策（唯一事实来源） | 1.0.0 |
| `server/` | Node.js 信令 + 静态托管 | 1.0.0 |
| `web/` | Vue 3 + Vite 观众端 | 1.0.0 |
| `android/lan-stream-sdk/` | 推流 SDK（纯 Kotlin） | 1.0.0 |
| `android/app/` | 演示壳 App | 1.0.0 |
| `release/` | 1.0 入库产物（server 单文件 + web dist） | 1.0.0 |

## 延迟与画质设计要点

- 全链路零转封装：Camera2 Surface 零拷贝 → MediaCodec 硬编（H.264 High Profile、CBR、无 B 帧）→ libwebrtc RTP → 浏览器硬解渲染；
- 接收端 `playoutDelayHint=0`、jitter buffer 上限 ~100ms，延迟优先；
- 拥塞自适应 `degradationPreference=MAINTAIN_FRAMERATE`：保帧率、降分辨率，"取景器手感"最后才被牺牲；
- E2E 延迟用秒表对拍法验收：观众端 `/timer` 页 + 手机拍摄屏幕，两读数差即延迟（±30ms）。

## 安全说明（请务必阅读）

- 本项目按**家庭/团队局域网可信**威胁模型设计：全程不经公网、无遥测；配对码用于防误连（防手滑连错房间），不抵抗局域网内的恶意设备——`/api/room` 的配对码 claim 接口与信令均可被同网段任意设备调用。如需更强隔离，请在路由器侧做设备白名单/VLAN；
- APK 为 debug 签名的演示包，请勿用于生产发布；
- 发布端会常驻通知（前台服务），摄像头使用全程可见。

## License

MIT
