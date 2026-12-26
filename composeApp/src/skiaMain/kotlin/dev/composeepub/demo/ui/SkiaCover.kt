package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.composeepub.engine.EpubImageDecodePlan
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.impl.use

/** 只查询原图尺寸，封面池按原图和缩略图的合计峰值决定是否开始解码。 */
internal fun planSkiaCover(bytes: ByteArray, width: Int?): ReaderImageDecodePlan? {
    val size = Data.makeFromBytes(bytes).use { data ->
        Codec.makeFromData(data).use { IntSize(it.width, it.height) }
    }
    val plan = EpubImageDecodePlan.forTarget(size, width, ::decodeCover) ?: return null
    return object : ReaderImageDecodePlan {
        override val sourceSize = plan.sourceSize
        override val outputSize = plan.outputSize
        override val peakEstimatedPixelBytes = plan.peakEstimatedPixelBytes
        override fun decode(bytes: ByteArray) = plan.decode(bytes)
    }
}

private fun decodeCover(bytes: ByteArray, size: IntSize): ImageBitmap? {
    val output = Bitmap()
    var delivered = false
    try {
        if (!output.allocN32Pixels(size.width, size.height, false)) return null
        Image.makeFromEncoded(bytes).use { source ->
            val pixels = output.peekPixels() ?: return null
            pixels.use { if (!source.scalePixels(it, SamplingMode.LINEAR, false)) return null }
        }
        output.setImmutable()
        return output.asComposeImageBitmap().also { delivered = true }
    } finally {
        if (!delivered) output.close()
    }
}
