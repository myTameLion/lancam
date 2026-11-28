package org.lancam.stream.camera

/**
 * 相机描述（CameraManager 枚举结果，供引擎/TierSelector 做档位能力探测）。
 * 纯数据类，不持有 android 对象（便于纯 Kotlin 侧复用）。
 */
data class CameraDeviceInfo(
    /** Camera2 cameraId */
    val id: String,
    /** 朝向：CameraCharacteristics.LENS_FACING_FRONT / BACK / EXTERNAL */
    val facing: Int,
    /** 支持的输出尺寸（SurfaceTexture 流可用尺寸），按面积从大到小排序 */
    val sizes: List<CameraSize>,
    /** 传感器方向角（0/90/180/270），VideoFrame.rotation 使用 */
    val sensorOrientation: Int,
    /** 最大数字变焦倍率（≥1.0） */
    val maxZoom: Float,
    /** 是否具备闪光灯（手电筒能力） */
    val hasFlash: Boolean,
)

/** 相机输出尺寸（避免直接依赖 android.util.Size） */
data class CameraSize(val width: Int, val height: Int) {
    val area: Int get() = width * height
}
