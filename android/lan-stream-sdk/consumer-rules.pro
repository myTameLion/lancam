# lan-stream-sdk 混淆规则（默认保留 SDK 公开 API）
# 当前 debug/release 均未启用 minify；如启用需保留 WebRTC 与 SDK 门面
-keep class org.lancam.stream.** { *; }
-keep class org.webrtc.** { *; }
