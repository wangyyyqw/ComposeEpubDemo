package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/** 无像素分配的执行计划；decode 只使用本次任务传入的完整原字节。 */
interface ReaderImageDecodePlan {
    val sourceSize: IntSize
    val outputSize: IntSize
    val peakEstimatedPixelBytes: Long
    fun decode(bytes: ByteArray): ImageBitmap?
}

/** 可靠 metadata 的提前报价；它本身不授权像素解码，仍须核对平台 bounds 计划。 */
internal data class ReaderImageDecodeRequest(
    val expectedSourceSize: IntSize,
    val outputSize: IntSize,
    val peakEstimatedPixelBytes: Long,
    val sampleSize: Int,
)

internal const val DEFAULT_READER_PIXEL_BYTES = 128L * 1024 * 1024

/** 仅内置采样器保证在分配像素前缩小尺寸，宿主回调仍按完整原图预留。 */
internal expect fun usesNativeImageSampling(planner: ((ByteArray, Int?) -> ReaderImageDecodePlan?)?): Boolean

internal fun readerImageDecodeRequest(
    sourceSize: IntSize, targetWidthPx: Int?, nativeSampling: Boolean = false,
): ReaderImageDecodeRequest? {
    val sourceBytes = readerRgbaEstimatedBytes(sourceSize) ?: return null
    if (targetWidthPx != null && targetWidthPx <= 0) return null
    val width = targetWidthPx?.coerceAtMost(sourceSize.width) ?: sourceSize.width
    val height = (sourceSize.height.toDouble() * width / sourceSize.width).roundToInt().coerceIn(1, sourceSize.height)
    val outputSize = IntSize(width, height)
    val outputBytes = readerRgbaEstimatedBytes(outputSize) ?: return null
    var sample = 1
    while (sourceSize.width / sample / 2 >= width && sourceSize.height / sample / 2 >= height) sample *= 2
    // 非整除时向上取整，覆盖不同格式的采样舍入。恰好命中目标时直接交付，无需第二张位图。
    val divisor = if (nativeSampling) sample else 1
    val sampled = IntSize((sourceSize.width - 1) / divisor + 1, (sourceSize.height - 1) / divisor + 1)
    val intermediate = if (divisor == 1) sourceBytes else readerRgbaEstimatedBytes(sampled) ?: return null
    val peak = if (sampled == outputSize) outputBytes else {
        if (outputBytes > Long.MAX_VALUE - intermediate) return null
        intermediate + outputBytes
    }
    return ReaderImageDecodeRequest(sourceSize, outputSize, peak, sample)
}

/** 四字节几何估算，不是 allocationByteCount、codec 暂存或 RSS 上界。 */
fun readerRgbaEstimatedBytes(size: IntSize): Long? {
    if (size.width <= 0 || size.height <= 0) return null
    val pixels = size.width.toLong() * size.height
    return if (pixels > Long.MAX_VALUE / 4) null else pixels * 4
}
