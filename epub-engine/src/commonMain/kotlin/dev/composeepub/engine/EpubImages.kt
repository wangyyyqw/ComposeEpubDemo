package dev.composeepub.engine

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.ui.DEFAULT_READER_PIXEL_BYTES
import dev.composeepub.demo.ui.ReaderImageDecodePlan
import dev.composeepub.demo.ui.readerImageDecodeRequest
import okio.Path

/** 传给 [EpubEngine.withImages]。未指定解码器时沿用平台工厂的整套解码及采样实现。 */
data class EpubImageOptions(
    val decoder: EpubImageDecoder? = null,
    val cache: EpubImageCache = EpubImageCache(),
    val limits: EpubImageLimits = EpubImageLimits(),
    val sources: EpubImageSources = EpubImageSources(),
)

/** 远程图片原字节的专用目录。目录为空沿用工厂设置，任一上限为零时跳过磁盘读写。 */
data class EpubImageCache(
    val directory: Path? = null,
    val maxBytes: Long = 128L * 1024 * 1024,
    val maxEntries: Int = 256,
) {
    init {
        require(maxBytes >= 0 && maxEntries >= 0) { "图片缓存容量和条目上限不能为负数" }
    }
}

/**
 * 单张原图限额适用于正文和脚注。受管的包内图、内嵌图分别使用一份编码预算。
 * 像素预算只用于有解码计划的受管路径，不是整个进程的内存上限。
 */
data class EpubImageLimits(
    val maxImageBytes: Int = 20 * 1024 * 1024,
    val maxEncodedImageBytes: Long = 64L * 1024 * 1024,
    val maxEstimatedPixelBytes: Long = DEFAULT_READER_PIXEL_BYTES,
    val timeoutMillis: Long = 15_000,
    val maxRedirects: Int = 5,
) {
    init {
        require(maxImageBytes > 0 && maxEncodedImageBytes >= 0 && maxEstimatedPixelBytes >= 0) { "图片字节上限无效" }
        require(timeoutMillis > 0 && maxRedirects >= 0) { "图片加载超时或重定向上限无效" }
    }
}

enum class EpubRemoteMode {
    /** 不读取缓存，也不发起请求。 */
    Disabled,
    /** 只读取已缓存的远程图片。 */
    CacheOnly,
    /** 先查缓存，未命中时使用宿主加载器或默认平台传输。 */
    Online,
}

/** 仅控制阅读时的图片。自定义加载器自行处理网络、重定向和流量限制，返回空值不会重试平台传输。 */
data class EpubImageSources(
    val allowArchive: Boolean = true,
    val allowInline: Boolean = true,
    val remote: EpubRemoteMode = EpubRemoteMode.Online,
    val loadRemote: (suspend (EpubRemoteImageRequest) -> ByteArray?)? = null,
)

class EpubRemoteImageRequest internal constructor(val url: String, val limits: EpubImageLimits)

/**
 * 完整替换平台解码器。回调在后台执行，可并发调用，请勿修改或持有输入字节。
 * [sample] 按正文目标像素宽度采样。[plan] 用于有可靠尺寸的受管图片，优先于简单采样。
 * [sampleFullPage] 按整页视口宽度采样，返回空值时回退到 [decode]。
 */
class EpubImageDecoder(
    val decode: (ByteArray) -> ImageBitmap?,
    val sample: ((ByteArray, Int) -> ImageBitmap?)? = null,
    val plan: ((ByteArray, Int?) -> EpubImageDecodePlan?)? = null,
    val sampleFullPage: ((ByteArray, Int) -> ImageBitmap?)? = null,
)

/** 探测尺寸时不分配像素，实际解码由引擎完成预算检查后触发。 */
class EpubImageDecodePlan(
    val sourceSize: IntSize,
    val outputSize: IntSize,
    val peakEstimatedPixelBytes: Long,
    val decode: (ByteArray) -> ImageBitmap?,
) {
    companion object {
        /** 复用引擎的等比取整和 RGBA 峰值估算。目标宽度为空时按原图解码。 */
        fun forTarget(
            sourceSize: IntSize,
            targetWidthPx: Int?,
            decode: (ByteArray, IntSize) -> ImageBitmap?,
        ): EpubImageDecodePlan? {
            val request = readerImageDecodeRequest(sourceSize, targetWidthPx) ?: return null
            return EpubImageDecodePlan(sourceSize, request.outputSize, request.peakEstimatedPixelBytes) {
                decode(it, request.outputSize)
            }
        }
    }
}

internal fun EpubImageDecodePlan.asReaderPlan(): ReaderImageDecodePlan = object : ReaderImageDecodePlan {
    override val sourceSize = this@asReaderPlan.sourceSize
    override val outputSize = this@asReaderPlan.outputSize
    override val peakEstimatedPixelBytes = this@asReaderPlan.peakEstimatedPixelBytes
    override fun decode(bytes: ByteArray) = this@asReaderPlan.decode(bytes)
}
