package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.withSave
import org.jetbrains.skia.Color
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Pixmap
import org.jetbrains.skia.Surface
import org.jetbrains.skia.impl.BufferUtil
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round

internal class WhiteLinkScope(scope: DrawScope, val layer: Surface) : DrawScope by scope

// 连写字形在白纸上逐个叠加，避免先合并透明度再反算亮度。链接和图片仍保留透明底。
internal actual fun DrawScope.drawWhiteLinkLayer(
    paper: Rect, plainText: String?, content: DrawScope.() -> Unit,
): Boolean {
    if (plainText != null && plainText.none { Character.getDirectionality(it) == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC }) {
        return false
    }
    val canvas = drawContext.canvas
    val m = canvas.nativeCanvas.localToDeviceAsMatrix33.mat
    if (m[1] != 0f || m[3] != 0f || m[6] != 0f || m[7] != 0f || m[0] <= 0f || m[4] <= 0f) return false
    val left = floor(m[2] + paper.left * m[0])
    val top = floor(m[5] + paper.top * m[4])
    val width = ceil(paper.right * m[0] + (m[2] - left)).toInt()
    val height = ceil(paper.bottom * m[4] + (m[5] - top)).toInt()
    if (width <= 0 || height <= 0 || width.toLong() * height > Int.MAX_VALUE / 8) return false
    val info = ImageInfo(width, height, ColorType.RGBA_F16, ColorAlphaType.PREMUL)
    Data.makeUninitialized(width * height * 8).use { data ->
        val masks = Pixmap().use { pixels ->
            pixels.reset(info, data, width * 8)
            Surface.makeRasterDirect(pixels).use { layer ->
                layer.canvas.translate(m[2] - left, m[5] - top)
                layer.canvas.scale(m[0], m[4])
                drawWhiteInk(layer, plainText, content)
            }
        }
        data.resolveInk(plainText != null, masks)
        val output = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
        Image.makeRaster(output, data, width * 4).use { ink ->
            canvas.withSave {
                canvas.nativeCanvas.resetMatrix()
                canvas.nativeCanvas.drawImage(ink, left, top)
            }
        }
    }
    return true
}

private fun DrawScope.drawWhiteInk(layer: Surface, plainText: String?, content: DrawScope.() -> Unit): Boolean {
    val masks = plainText != null && plainText.codePoints().noneMatch {
        Character.getType(it) == Character.OTHER_SYMBOL.toInt() || it == 0xfe0f
    } && layer.drawGlyphCoverage(this, content)
    if (!masks) {
        layer.canvas.clear(if (plainText == null) Color.TRANSPARENT else Color.WHITE)
        drawInk(layer, layer.canvas, content)
    }
    return masks
}

private fun Surface.drawGlyphCoverage(scope: DrawScope, content: DrawScope.() -> Unit): Boolean {
    canvas.clearGlyphCoverage()
    return GlyphCoverageCanvas(canvas).use { filter ->
        scope.drawInk(this, filter, content)
        filter.supported
    }
}

private fun DrawScope.drawInk(layer: Surface, canvas: org.jetbrains.skia.Canvas, content: DrawScope.() -> Unit) {
    CanvasDrawScope().draw(this, layoutDirection, canvas.asComposeCanvas(), size) {
        WhiteLinkScope(this, layer).content()
    }
}

// 半精度画布与下划线快照均已关闭。每读完一个 8 字节像素再写 4 字节，写端始终落在
// 已读区间内。图像创建后不再改动数据，延迟绘制的画布可继续持有同一份 SkData。
private fun Data.resolveInk(opaque: Boolean, masks: Boolean) {
    val bytes = BufferUtil.getByteBufferFromPointer(writableData(), size).order(ByteOrder.LITTLE_ENDIAN)
    for (offset in 0 until bytes.capacity() step 8) {
        val rgba = bytes.getLong(offset)
        bytes.putInt(offset / 2, if (masks) maskPixel(rgba) else colorPixel(rgba, opaque))
    }
}

// RGBA_F16 中每个通道占 16 位。复用二进制半精度到单精度的转换表，避免每点拆四次指数。
private val halfValues = FloatArray(1 shl 16) { bits ->
    val exponent = (bits ushr 10) and 31
    val fraction = bits and 1023
    val magnitude = when (exponent) {
        0 -> Math.scalb(fraction.toFloat(), -24)
        31 -> Float.fromBits(0x7f800000 or (fraction shl 13))
        else -> Float.fromBits(((exponent + 127 - 15) shl 23) or (fraction shl 13))
    }
    if (bits < 0x8000) magnitude else -magnitude
}

internal fun Long.inkChannel(shift: Int): Float = halfValues[(this ushr shift).toInt() and 0xffff]

// 半精度有 10 位小数，非正规数的间隔固定为 2 的负 24 次方。中点取最近偶数。
internal fun roundToHalf(value: Float): Float {
    val unit = Math.scalb(1f, maxOf(-14, Math.getExponent(value)) - 10)
    return round(value / unit) * unit
}

// 冻结白纸图的有效通道为 XR，黑白之间有 510 个间隔。先转 16 位再转 8 位。
internal fun xrByte(xr: Float): Int {
    val channel = round((xr * (1f / 510f)) * 65535f)
    return (channel / 257f + 0.5f).toInt().coerceIn(0, 255)
}

private fun colorPixel(rgba: Long, opaque: Boolean): Int {
    if (rgba == 0L) return Color.WHITE
    val a = rgba.inkChannel(48)
    val r = rgba.inkChannel(0)
    // 比较相邻两对通道 RG 和 GB，只有灰阶可以省去两个通道的转换。
    if (rgba.toInt() == (rgba ushr 16).toInt()) {
        val gray = if (opaque) xrByte(round(roundToHalf(r * 510f)))
            else round((r + (1f - a)) * 255f).toInt().coerceIn(0, 255)
        return Color.makeRGB(gray, gray, gray)
    }
    val paper = roundToHalf(1f - a)
    fun channel(c: Float): Int {
        // 四点采样的图片边缘先还原不透明纹素，再对四个采样点求平均。
        if (a == .25f || a == .5f || a == .75f) {
            val texel = floor(c * (255f / a) + .5f)
            return xrByte(floor(510f + (texel - 255f) * (2f * a) + .5f))
        }
        return xrByte(round(roundToHalf(c + paper) * 510f))
    }
    return Color.makeRGB(channel(r), channel(rgba.inkChannel(16)), channel(rgba.inkChannel(32)))
}

// CPU 栅格的着色器会提升到单精度；在半精度运算边界显式按最近偶数舍入。
internal const val halfPrecision = """
        float nearest(float x) {
            float f = floor(x);
            return x-f == 0.5 ? f+mod(f,2.0) : floor(x+0.5);
        }
        float fp16(float x) {
            float unit = exp2(floor(log2(max(x,0.00006103515625))) - 10.0);
            return nearest(x/unit)*unit;
        }
"""
