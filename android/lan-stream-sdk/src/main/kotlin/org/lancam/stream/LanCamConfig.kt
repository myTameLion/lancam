package org.lancam.stream

/**
 * 引擎配置（F-SDK-01）。
 *
 * @param serverUrl  信令服务器地址，如 "ws://192.168.1.20:8080/ws"（契约 ws.url）；
 *                   允许传 "http://host:port" 形式，SDK 自动转换为 ws://
 * @param pairCode   6 位数字配对码（契约 hello.code，/^[0-9]{6}$/）
 * @param deviceName 发布者名称（契约 hello.name，UTF-8 ≤64 字符；默认 Build.MODEL）
 * @param tier       初始推流档位（D-011）
 * @param ratio      初始画面比例（D-017，16:9/4:3/1:1；需设备能力支持）
 * @param autoReconnect 断线是否自动重连（指数退避 1s→5s；契约 keepalive 说明）
 */
data class LanCamConfig(
    val serverUrl: String,
    val pairCode: String,
    val deviceName: String,
    val tier: Tier = Tier.DEFAULT,
    val ratio: AspectRatio = AspectRatio.R16_9,
    val autoReconnect: Boolean = true,
) {
    init {
        require(pairCode.matches(Regex("^[0-9]{6}$"))) { "配对码必须为 6 位数字：$pairCode" }
        require(deviceName.length <= 64) { "设备名超长（契约 ≤64 字符）" }
    }

    companion object {
        /** 将 http(s) 形式地址规整为 ws(s)://host:port/ws（契约信令路径） */
        fun normalizeUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            val wsUrl = when {
                trimmed.startsWith("ws://") || trimmed.startsWith("wss://") -> trimmed
                trimmed.startsWith("https://") -> "wss://" + trimmed.substring("https://".length)
                trimmed.startsWith("http://") -> "ws://" + trimmed.substring("http://".length)
                else -> "ws://$trimmed"
            }
            // 已带 /ws 路径则不追加
            return if (wsUrl.endsWith("/ws")) wsUrl else "$wsUrl/ws"
        }
    }
}
