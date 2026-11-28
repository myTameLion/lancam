# LanCam App —— 推流端演示壳

> 契约版本：1.0.0（信令协议见 `shared/contracts/api.yaml`）

`lan-stream-sdk` 的演示 App：扫码/手动配对 → 本地取景 → 一键推流。SDK 能力的完整用法均以此工程为参考实现。

## 功能

- **配对**：`lancam://pair?h=<ip>&p=<port>&c=<code>` deep link（扫描观众页二维码自动填表）；或手动输入 `IP:端口 + 配对码`
- **取景与推流**：预览容器 + 开始/停止；状态行显示引擎状态、当前档位、encFps、码率、电量、发热
- **相机控制**：翻转相机、补光、1.0~10.0 变焦滑条（推流中可用）
- **扫码**：Camera2 预览 + ZXing 解码（YUV_420_888 Y 平面取样，横竖两向）
- **保活**：前台服务（camera type）+ 常驻通知（含停止 action）+ WakeLock，锁屏不断流
- **连接记忆**：`last_connection.json`（filesDir，契约格式）预填上次地址

## 构建

```bash
./gradlew :app:assembleDebug
# 产物 android/app/build/outputs/apk/debug/app-debug.apk（debug 签名，演示用）
```

## 权限说明

CAMERA / INTERNET / WAKE_LOCK / FOREGROUND_SERVICE / FOREGROUND_SERVICE_CAMERA / POST_NOTIFICATIONS（33+ 运行时申请）。摄像头使用期间常驻通知为系统前台服务要求，无任何数据出网（仅局域网）。
