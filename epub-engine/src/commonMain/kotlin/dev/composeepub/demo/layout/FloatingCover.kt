package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import kotlin.concurrent.Volatile
import kotlin.math.ceil

internal const val FLOATING_COVER_SCALE = .85f
private const val RADIUS = 8f

/** 跟随当前图片缓存一张缩小的衬底，翻页时只平移，前景始终用原图绘制。 */
internal class FloatingCover {
    private class Backdrop(val size: Size, val dark: Boolean, val bitmap: ImageBitmap, val bounds: Rect)
    @Volatile private var cached: Backdrop? = null

    fun draw(scope: DrawScope, image: ImageBitmap, paper: Rect, card: Rect, background: Color) = with(scope) {
        val dark = background.luminance() < .35f
        val layer = cached?.takeIf { it.size == paper.size && it.dark == dark }
            ?: backdrop(this, image, paper.size, card.size, dark).also { cached = it }
        drawPageBitmap(layer.bitmap, layer.bounds.translate(paper.topLeft))
        clipPath(Path().apply { addRoundRect(RoundRect(card, CornerRadius(RADIUS))) }) {
            drawRect(Color.White, card.topLeft, card.size)
            drawPageBitmap(image, card)
        }
    }

    private fun backdrop(scope: DrawScope, image: ImageBitmap, page: Size, card: Size, dark: Boolean): Backdrop {
        val scale = 192f / page.maxDimension
        val sigma = page.minDimension * scale * .095f
        // 向外延伸边缘像素，避免滤镜把纸面外的透明色混进四边。
        val pad = ceil(3f * sigma)
        val bitmap = ImageBitmap(ceil(page.width * scale + 2 * pad).toInt(), ceil(page.height * scale + 2 * pad).toInt())
        val size = Size(bitmap.width.toFloat(), bitmap.height.toFloat())
        val bounds = Rect(Offset.Zero, size)
        CanvasDrawScope().draw(scope, scope.layoutDirection, Canvas(bitmap), size) {
            drawBlurFilterLayer(this, bounds, sigma) {
                val zoom = maxOf(page.width / image.width, page.height / image.height) * scale
                val origin = bounds.center - Offset(image.width * zoom, image.height * zoom) / 2f
                withTransform({ translate(origin.x, origin.y); scale(zoom, zoom, Offset.Zero) }) {
                    drawRect(ShaderBrush(ImageShader(image)), -origin / zoom, size / zoom)
                }
            }
            drawRect(if (dark) Color(0x78000000) else Color(0x26ffffff))
            drawBlurFilterLayer(this, bounds, 9f * scale) {
                val shadow = bounds.center - Offset(card.width, card.height) * (scale / 2) + Offset(0f, 3f * scale)
                drawRoundRect(Color(0x66000000), shadow, card * scale, CornerRadius(RADIUS * scale))
            }
        }
        val origin = (Offset(page.width, page.height) - bounds.center * (2f / scale)) / 2f
        return Backdrop(page, dark, bitmap, Rect(origin, size / scale))
    }
}
