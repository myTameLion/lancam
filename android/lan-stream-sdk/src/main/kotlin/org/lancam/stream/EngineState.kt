package org.lancam.stream

/**
 * 引擎状态机（F-SDK-01）。
 */
enum class EngineState {
    /** 初始/未准备 */
    IDLE,

    /** 已 prepare，相机预览中，尚未连接信令或已停止推流回到预览 */
    PREVIEWING,

    /** 正在连接信令服务器（等待 welcome/首个观众 answer） */
    CONNECTING,

    /** 推流中（至少一名观众完成媒体协商且媒体链路活跃） */
    STREAMING,

    /** 信令断线，指数退避重连中 */
    RECONNECTING,

    /** 发生不可恢复错误（相机不可用、编码器连续失败等） */
    ERROR,

    /** 已 release，资源全部释放，不可复用 */
    CLOSED,
}
