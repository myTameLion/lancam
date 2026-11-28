package org.lancam.stream

/**
 * SDK 错误（契约 error-codes.md 统一错误码表）。
 *
 * 端内产生：3001~3003（client(sdk) 来源）；
 * 服务端下发 error 消息（1001~1005）经 [org.lancam.stream.EngineListener.onError] 原码透传给宿主处理。
 */
class LanCamError(
    /** 错误码：3001 档位不支持 / 3002 相机不可用 / 3003 编码器初始化失败；1001~1005 为服务端透传 */
    val code: Int,
    /** 人类可读的错误描述（中文，面向开发者日志与 UI 提示） */
    val message: String,
) {
    override fun toString(): String = "LanCamError(code=$code, message=$message)"

    companion object {
        /** 请求档位不被设备支持（回落默认 1080p30 并回 control-ack ok=false） */
        const val CODE_TIER_UNSUPPORTED = 3001

        /** 相机不可用（被占用/权限缺失） */
        const val CODE_CAMERA_UNAVAILABLE = 3002

        /** 编码器初始化失败（回落更低档位；连续失败进入 ERROR 态） */
        const val CODE_ENCODER_INIT_FAILED = 3003
    }
}
