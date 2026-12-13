package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.layout.drawReaderDecoration
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.IRect
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

/** 原始 SkParagraph 与同后端矩形逐像素验证几何。正式弹窗以独立标量计算验证最终合成。 */
internal fun assertDecorationRendering(layout: TextLayoutResult, actual: ByteArray, control: ByteArray, native: ByteArray) {
    val geometry = decorationRaster(layout, control)
    assertContentEquals(pixels(native), geometry, "原生装饰与实际布局的矩形覆盖不同")
    val expected = pixels(control)
    for (stroke in readerFootnoteOverlines(layout)) compositeStroke(expected, layout.size.width, stroke)
    assertContentEquals(expected, pixels(actual), "实际弹窗与独立距离场合成不同")
}

private fun pixels(bytes: ByteArray): IntArray = ImageIO.read(ByteArrayInputStream(bytes)).let {
    it.getRGB(0, 0, it.width, it.height, null, 0, it.width)
}

private fun decorationRaster(
    layout: TextLayoutResult, background: ByteArray?, clear: Int = 0, sceneDensity: Int? = null,
): IntArray {
    val size = layout.size
    // 阶段 89 冻结整景中的正文原点为 (20, 2)，局部图的原点为 (0, 0)。
    val x = 20 * (sceneDensity ?: 0)
    val y = 2 * (sceneDensity ?: 0)
    val width = sceneDensity?.let { 640 * it } ?: size.width
    val height = sceneDensity?.let { 3000 * it } ?: size.height
    return Surface.makeRasterN32Premul(width, height).use { surface ->
        surface.canvas.clear(clear)
        surface.canvas.translate(x.toFloat(), y.toFloat())
        if (background != null) Image.makeFromEncoded(background).use { surface.canvas.drawImage(it, 0f, 0f) }
        CanvasDrawScope().draw(layout.layoutInput.density, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
            Size(size.width.toFloat(), size.height.toFloat())) {
            for (stroke in readerFootnoteOverlines(layout)) {
                if (background == null) drawReaderDecoration(stroke.rect, stroke.color, BlendMode.SrcOver)
                else drawRect(stroke.color, stroke.rect.topLeft, stroke.rect.size)
            }
        }
        checkNotNull(surface.makeImageSnapshot(IRect.makeXYWH(x, y, size.width, size.height))).use { image ->
            checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { pixels(it.bytes) }
        }
    }
}

private fun compositeStroke(pixels: IntArray, width: Int, stroke: ReaderFootnoteOverline) {
    val rect = stroke.rect
    fun grid(v: Float) = round(v.toDouble() * 256) / 256
    val color = stroke.color
    val ink = color.toArgb()
    val light = color.red * .2126 + color.green * .7152 + color.blue * .0722
    for (y in floor(rect.top).toInt() until ceil(rect.bottom).toInt()) {
        val dy = maxOf(grid(rect.top) - y - .5, y + .5 - grid(rect.bottom))
        for (x in floor(rect.left).toInt() until ceil(rect.right).toInt()) {
            val dx = maxOf(grid(rect.left) - x - .5, x + .5 - grid(rect.right))
            val distance = if (dx > 0 && dy > 0) hypot(dx, dy) else maxOf(dx, dy)
            val t = (.5 - distance).coerceIn(0.0, 1.0)
            val area = t * t * (3 - 2 * t)
            val alpha = ((1 - light) * (1 - sqrt(1 - area)) + light * sqrt(area)) * color.alpha
            val index = y * width + x
            val old = pixels[index]
            fun mix(shift: Int) = ((old shr shift and 255) * (1 - alpha) + (ink shr shift and 255) * alpha).roundToInt()
            pixels[index] = (255 shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
        }
    }
}

/** 冻结 9da4dc2 第 89 阶段 r4/r3 透明背景实线 PNG，按行提取全图 8 位 alpha 后计算 SHA-256。 */
internal fun assertFrozenOverlinePixels(layout: TextLayoutResult, density: Density): ByteArray {
    val expected = when (density.density to density.fontScale) {
        1f to 1f -> "a684dc84cf524132a5a8aee2c8cd78b120e171cf0f178406d84411e12ea68fd9"
        1f to 2f -> "94bf80a586c44b6dc1017b4616e4e0d04e7a091b58a8ab7a7a18b3342245bde0"
        2f to 1f -> "eee2cdd29986292bd9fec22672c7a77ac6fbb1a96f6851c8563cb48f00293c1d"
        2f to 2f -> "b9ee9af2e1372f45f4b9b1d11fd02035f4798cbdeb33fdac230379c01308cb03"
        else -> error("没有此尺度的冻结透明图")
    }
    val pixels = decorationRaster(layout, null)
    val alpha = ByteArray(pixels.size) { (pixels[it] ushr 24).toByte() }
    assertEquals(expected, digest(alpha), "冻结透明实线的覆盖率不符，密度与字号 $density")
    // 同一实线在冻结原背景 #fef7ff 上的独立矩形图，使用完整 ARGB 逐通道核对。
    val opaque = when (density.density to density.fontScale) {
        1f to 1f -> "76bdfaef39bc77ef61af6576f080ab46e878d6bbf7988e1ce216468790a6a129"
        1f to 2f -> "536236ee9c0dcf6ee8b66dbfe58e83c398e6d48efe9fbb9a53abfff65f79fd3d"
        2f to 1f -> "2aac5f9904c271e022008b45644e3b3833ba737d4732a1f435804965e0d6fe9c"
        2f to 2f -> "59af54bea057690d28ab293ec0780be22895c256380eee43aef3a6c53f01243f"
        else -> error("没有此尺度的冻结原背景图")
    }
    val colors = decorationRaster(layout, null, 0xfffef7ff.toInt())
    val bytes = ByteArray(colors.size * 4) { (colors[it / 4] ushr (24 - it % 4 * 8)).toByte() }
    assertEquals(opaque, digest(bytes), "冻结实线的原背景合成不符，密度与字号 $density")
    // 整景的 Metal 有损纹理会改变线外背景。无损绘制在整数平移前后须逐通道相同。
    val translated = decorationRaster(layout, null, 0xfffef7ff.toInt(), sceneDensity = density.density.toInt())
    assertContentEquals(colors, translated, "冻结场景原点改变了无损实线的像素，密度与字号 $density")
    return alpha
}

private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it) }
