package org.lancam.app

/**
 * YUV_420_888 的 Y 平面 → ZXing luminance 字节（纯 Kotlin，可 JVM 单测）。
 *
 * 机型差异集中在 stride：
 * - rowStride 可能 > width（行尾有 padding）；
 * - pixelStride 通常为 1，部分机型为 2（隔点采样）；
 * - buffer.capacity() 可能小于 height*rowStride（末行截断），必须防越界。
 */
object YuvLuminanceSampler {

    /**
     * 按行提取 width*height 个亮度样本。
     * 行越界时提前截断（返回已采样部分并补零到完整长度），绝不抛越界异常。
     */
    fun sample(buffer: ByteArray, width: Int, height: Int, rowStride: Int, pixelStride: Int): ByteArray {
        require(width > 0 && height > 0) { "尺寸非法：${width}x$height" }
        require(rowStride >= width || width == 1) { "rowStride($rowStride) < width($width)" }
        require(pixelStride >= 1) { "pixelStride($pixelStride) 非法" }

        val data = ByteArray(width * height)
        var pos = 0
        for (row in 0 until height) {
            val rowStart = row * rowStride
            // 本行最后一个采样字节的绝对下标（绝对寻址，与 buffer.position 无关）
            val lastIdx = rowStart + (width - 1) * pixelStride
            if (lastIdx >= buffer.size) break // 末行截断：保留已采样行，其余补零
            if (pixelStride == 1) {
                System.arraycopy(buffer, rowStart, data, pos, width)
            } else {
                for (col in 0 until width) {
                    data[pos + col] = buffer[rowStart + col * pixelStride]
                }
            }
            pos += width
        }
        return data
    }
}
