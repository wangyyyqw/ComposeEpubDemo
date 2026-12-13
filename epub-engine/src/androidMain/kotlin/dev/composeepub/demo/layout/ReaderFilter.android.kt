package dev.composeepub.demo.layout

import android.graphics.Bitmap
import android.graphics.Canvas as NativeCanvas
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Android Canvas 无 imageFilter，先把整组绘制到离屏位图，再做两遍盒式模糊。 */
internal actual fun drawBlurFilterLayer(
    scope: DrawScope,
    bounds: Rect,
    sigma: Float,
    body: DrawScope.() -> Unit,
) {
    val width = ceil(bounds.width).toInt().coerceAtLeast(1)
    val height = ceil(bounds.height).toInt().coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(0)
    try {
        val composeCanvas = ComposeCanvas(NativeCanvas(bitmap))
        CanvasDrawScope().draw(
            Density(scope.density),
            scope.layoutDirection,
            composeCanvas,
            Size(width.toFloat(), height.toFloat()),
        ) {
            translate(-bounds.left, -bounds.top) { body(this) }
        }
        blurBitmap(bitmap, sigma)
        scope.drawIntoCanvas {
            it.drawImageRect(
                bitmap.asImageBitmap(),
                IntOffset(0, 0),
                IntSize(width, height),
                IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()),
                IntSize(width, height),
                Paint(),
            )
        }
    } finally {
        bitmap.recycle()
    }
}

private fun blurBitmap(bitmap: Bitmap, sigma: Float) {
    val radius = sigma.roundToInt().coerceIn(1, 50)
    val width = bitmap.width
    val height = bitmap.height
    val source = IntArray(width * height)
    bitmap.getPixels(source, 0, width, 0, 0, width, height)
    val temporary = IntArray(source.size)
    repeat(2) {
        blurHorizontal(source, temporary, width, height, radius)
        blurVertical(temporary, source, width, height, radius)
    }
    bitmap.setPixels(source, 0, width, 0, 0, width, height)
}

private fun blurHorizontal(source: IntArray, target: IntArray, width: Int, height: Int, radius: Int) {
    for (y in 0 until height) {
        val row = y * width
        for (x in 0 until width) {
            var count = 0
            var alpha = 0
            var red = 0
            var green = 0
            var blue = 0
            for (dx in -radius..radius) {
                val sampleX = x + dx
                if (sampleX !in 0 until width) continue
                val pixel = source[row + sampleX]
                val a = pixel ushr 24
                alpha += a
                red += ((pixel ushr 16) and 0xFF) * a / 255
                green += ((pixel ushr 8) and 0xFF) * a / 255
                blue += (pixel and 0xFF) * a / 255
                count++
            }
            target[row + x] = premultipliedAverage(alpha, red, green, blue, count)
        }
    }
}

private fun blurVertical(source: IntArray, target: IntArray, width: Int, height: Int, radius: Int) {
    for (y in 0 until height) {
        for (x in 0 until width) {
            var count = 0
            var alpha = 0
            var red = 0
            var green = 0
            var blue = 0
            for (dy in -radius..radius) {
                val sampleY = y + dy
                if (sampleY !in 0 until height) continue
                val pixel = source[sampleY * width + x]
                val a = pixel ushr 24
                alpha += a
                red += ((pixel ushr 16) and 0xFF) * a / 255
                green += ((pixel ushr 8) and 0xFF) * a / 255
                blue += (pixel and 0xFF) * a / 255
                count++
            }
            target[y * width + x] = premultipliedAverage(alpha, red, green, blue, count)
        }
    }
}

private fun premultipliedAverage(alpha: Int, red: Int, green: Int, blue: Int, count: Int): Int {
    val a = alpha / count
    if (a == 0) return 0
    val r = (red / count * 255 / a).coerceIn(0, 255)
    val g = (green / count * 255 / a).coerceIn(0, 255)
    val b = (blue / count * 255 / a).coerceIn(0, 255)
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}
