# lan-stream-sdk —— LanCam 推流 SDK

> 契约版本：1.0.0（信令协议见 `shared/contracts/api.yaml`；改动契约须先过 `shared/CHANGELOG.md`）

纯 Kotlin 推流 SDK：把任意 Android App 的相机变成 LanCam 局域网推流端（WebRTC P2P → 浏览器）。**源码零 AndroidX 组件**（仅 `android.*` 框架 API + OkHttp + libwebrtc）；依赖链中的 `androidx.annotation` 为 libwebrtc 传递的注解库，已在 `gradle.properties` 开启 `android.useAndroidX=true` 兼容，不引入任何 AndroidX 运行时组件。

## 接入示例

```kotlin
// 1. 创建引擎（建议持有于前台 Service，见 app/StreamService.kt 示例）
val engine = LanCamEngine(context)

// 2. 配置并准备（连接信令、初始化相机与编码器）
engine.prepare(
    LanCamConfig(
        serverUrl = "ws://192.168.1.20:8080/ws",
        pairCode = "123456",                    // 6 位配对码（观众页显示）
        deviceName = Build.MODEL,               // 观众端机位列表显示名
        tier = Tier.TIER_1080P30,               // 默认档；4K 用 TIER_2160P30（能力探测不支持会回调 3001）
    )
)

// 3. 本地取景预览（返回 SurfaceViewRenderer，加入你的布局）
val preview = engine.attachPreview(frameLayout)

// 4. 事件回调（主线程）
engine.listener = object : EngineListener.Adapter() {
    override fun onState(s: EngineState) { /* CONNECTING/STREAMING/RECONNECTING/ERROR… */ }
    override fun onStats(st: StatsSnapshot) { /* encFps/bitrateBps/encodeMs/battery/thermal，1Hz */ }
    override fun onMediaState(tier: Tier, reason: String) { /* 档位变化（含拥塞降级） */ }
    override fun onError(e: LanCamError) { /* 3001 档位不支持 / 3002 相机不可用 / 3003 编码器失败 */ }
}

// 5. 开始/停止推流与相机控制（推流中可随时调用）
engine.startStreaming()
engine.switchCamera()
engine.setTorch(true)          // 后摄且具备闪光灯时可用
engine.setZoom(2.5f)            // 1.0~10.0，内部按设备能力夹紧
engine.setTier(Tier.TIER_2160P30)
engine.stopStreaming()
engine.release()               // 彻底释放，不可复用
```

## 关键行为

| 行为 | 说明 |
|---|---|
| 延迟优先 | 硬编 H.264 High Profile + 无 B 帧；发送端 pacer 平滑；`degradationPreference=MAINTAIN_FRAMERATE`（拥塞保帧率降分辨率，D-014） |
| 断线自愈 | 信令断线指数退避重连（1s→5s 封顶），publisherId 持久化复用（观众端机位不闪烁）；观众重 watch 自动重协商并立即插关键帧 |
| 反向控制 | 观众端可下发 switch-camera / torch / zoom / set-tier，SDK 执行后回 control-ack |
| 能力探测 | 相机输出尺寸 ∩ MediaCodec AVC 编码上限 ∩ AE 帧率范围 → 仅应用真实支持的档位（TierSelector，纯 Kotlin 可单测） |
| publisherId | UUID 存 SharedPreferences（键 `lancam_publisher_id`），卸载重装才会更换 |

## 构建

```bash
./gradlew :lan-stream-sdk:testDebugUnitTest   # 单测（TierSelector 等纯 JVM）
./gradlew :lan-stream-sdk:assembleRelease     # AAR 产物（SDK 发布形态）
```

依赖：`io.getstream:stream-webrtc-android:1.3.10`、`com.squareup.okhttp3:okhttp:4.12.0`、`org.json`（Android 内置）。minSdk 26 / compileSdk 34 / JDK 17。

## 已知待真机验证项

- 自研 Camera2 Capturer（`camera/LanCamCapturer.kt`）：4K 会话成功率、横屏旋转方向、变焦两代 API（CONTROL_ZOOM_RATIO / SCALER_CROP_REGION）手感、switchCamera 会话重建后帧率恢复——静态审查通过，**尚未真机回归**；
- 2160p30/2160p60 档位在中端机上的编码吞吐与温控表现。
