package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import dev.composeepub.demo.css.CssFilter
import dev.composeepub.demo.css.CssFilterKind
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 在 [bounds] 内对 [body] 的整组结果执行 blur。 */
internal expect fun drawBlurFilterLayer(
    scope: DrawScope,
    bounds: Rect,
    sigma: Float,
    body: DrawScope.() -> Unit,
)

private val IDENTITY_COLOR_MATRIX = floatArrayOf(
    1f, 0f, 0f, 0f, 0f,
    0f, 1f, 0f, 0f, 0f,
    0f, 0f, 1f, 0f, 0f,
    0f, 0f, 0f, 1f, 0f,
)

private val GRAYSCALE_MATRIX = floatArrayOf(
    0.2126f, 0.7152f, 0.0722f, 0f, 0f,
    0.2126f, 0.7152f, 0.0722f, 0f, 0f,
    0.2126f, 0.7152f, 0.0722f, 0f, 0f,
    0f, 0f, 0f, 1f, 0f,
)

private val SEPIA_MATRIX = floatArrayOf(
    0.393f, 0.769f, 0.189f, 0f, 0f,
    0.349f, 0.686f, 0.168f, 0f, 0f,
    0.272f, 0.534f, 0.131f, 0f, 0f,
    0f, 0f, 0f, 1f, 0f,
)

private val INVERT_MATRIX = floatArrayOf(
    -1f, 0f, 0f, 0f, 255f,
    0f, -1f, 0f, 0f, 255f,
    0f, 0f, -1f, 0f, 255f,
    0f, 0f, 0f, 1f, 0f,
)

/** 单个颜色类 filter 的 4×5 矩阵；非颜色类返回恒等矩阵。 */
internal fun cssFilterColorMatrix(filter: CssFilter): FloatArray {
    val amount = filter.amount
    return when (filter.kind) {
        CssFilterKind.Grayscale ->
            lerpColorMatrix(IDENTITY_COLOR_MATRIX, GRAYSCALE_MATRIX, amount.coerceIn(0f, 1f))
        CssFilterKind.Sepia ->
            lerpColorMatrix(IDENTITY_COLOR_MATRIX, SEPIA_MATRIX, amount.coerceIn(0f, 1f))
        CssFilterKind.Invert ->
            lerpColorMatrix(IDENTITY_COLOR_MATRIX, INVERT_MATRIX, amount.coerceIn(0f, 1f))
        CssFilterKind.Brightness -> floatArrayOf(
            amount, 0f, 0f, 0f, 0f,
            0f, amount, 0f, 0f, 0f,
            0f, 0f, amount, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )
        CssFilterKind.Contrast -> {
            val offset = 127.5f * (1f - amount)
            floatArrayOf(
                amount, 0f, 0f, 0f, offset,
                0f, amount, 0f, 0f, offset,
                0f, 0f, amount, 0f, offset,
                0f, 0f, 0f, 1f, 0f,
            )
        }
        CssFilterKind.Saturate -> floatArrayOf(
            0.213f + 0.787f * amount, 0.715f - 0.715f * amount, 0.072f - 0.072f * amount, 0f, 0f,
            0.213f - 0.213f * amount, 0.715f + 0.285f * amount, 0.072f - 0.072f * amount, 0f, 0f,
            0.213f - 0.213f * amount, 0.715f - 0.715f * amount, 0.072f + 0.928f * amount, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )
        CssFilterKind.HueRotate -> {
            val radians = amount * PI.toFloat() / 180f
            val cos = cos(radians)
            val sin = sin(radians)
            floatArrayOf(
                0.213f + cos * 0.787f - sin * 0.213f,
                0.715f - cos * 0.715f - sin * 0.715f,
                0.072f - cos * 0.072f + sin * 0.928f,
                0f, 0f,
                0.213f - cos * 0.213f + sin * 0.143f,
                0.715f + cos * 0.285f + sin * 0.140f,
                0.072f - cos * 0.072f - sin * 0.283f,
                0f, 0f,
                0.213f - cos * 0.213f - sin * 0.787f,
                0.715f - cos * 0.715f + sin * 0.715f,
                0.072f + cos * 0.928f + sin * 0.072f,
                0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )
        }
        CssFilterKind.Opacity -> floatArrayOf(
            1f, 0f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f, 0f,
            0f, 0f, 0f, amount.coerceIn(0f, 1f), 0f,
        )
        CssFilterKind.Blur, CssFilterKind.DropShadow -> IDENTITY_COLOR_MATRIX.copyOf()
    }
}

private fun lerpColorMatrix(from: FloatArray, to: FloatArray, t: Float): FloatArray =
    FloatArray(from.size) { index -> from[index] + (to[index] - from[index]) * t }
