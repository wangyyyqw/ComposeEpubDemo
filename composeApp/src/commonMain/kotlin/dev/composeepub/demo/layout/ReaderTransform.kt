package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Matrix
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssTransform
import dev.composeepub.demo.css.CssTransformKind
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** 2D 仿射 a,b,c,d,e,f：x' = a·x + c·y + e，y' = b·x + d·y + f。 */
private data class Affine(
    val a: Float,
    val b: Float,
    val c: Float,
    val d: Float,
    val e: Float,
    val f: Float,
) {
    /** 先应用 [n]，再应用本矩阵。 */
    fun times(n: Affine) = Affine(
        a * n.a + c * n.b,
        b * n.a + d * n.b,
        a * n.c + c * n.d,
        b * n.c + d * n.d,
        a * n.e + c * n.f + e,
        b * n.e + d * n.f + f,
    )
}

private val IDENTITY = Affine(1f, 0f, 0f, 1f, 0f, 0f)

private fun affineOf(transform: CssTransform, box: Rect): Affine? = when (transform.kind) {
    CssTransformKind.Translate -> {
        val tx = transform.x?.resolve(box.width) ?: 0f
        val ty = transform.y?.resolve(box.height) ?: 0f
        Affine(1f, 0f, 0f, 1f, tx, ty)
    }
    CssTransformKind.Scale -> {
        val sx = transform.sx ?: 1f
        Affine(sx, 0f, 0f, transform.sy ?: sx, 0f, 0f)
    }
    CssTransformKind.Rotate -> {
        val radians = (transform.angleDeg ?: 0f) * PI.toFloat() / 180f
        val cos = cos(radians)
        val sin = sin(radians)
        Affine(cos, sin, -sin, cos, 0f, 0f)
    }
    CssTransformKind.Skew -> Affine(
        1f, tan(transform.ayDeg * PI.toFloat() / 180f),
        tan(transform.axDeg * PI.toFloat() / 180f), 1f, 0f, 0f,
    )
    CssTransformKind.Matrix -> transform.values?.takeIf { it.size >= 6 }?.let {
        Affine(it[0], it[1], it[2], it[3], it[4], it[5])
    }
}

/**
 * 块级 transform 的绘制矩阵：函数按声明顺序左乘累积，整体绕边框盒内的
 * transform-origin 应用。百分比位移以边框盒宽/高为基准；无 transform 返回 null。
 */
internal fun readerTransformMatrix(
    transforms: List<CssTransform>,
    borderBox: Rect,
    originX: CssLength,
    originY: CssLength,
): Matrix? {
    if (transforms.isEmpty()) return null
    var matrix = IDENTITY
    for (transform in transforms) {
        matrix = matrix.times(affineOf(transform, borderBox) ?: continue)
    }
    val px = borderBox.left + originX.resolve(borderBox.width)
    val py = borderBox.top + originY.resolve(borderBox.height)
    val centered = Affine(1f, 0f, 0f, 1f, px, py)
        .times(matrix)
        .times(Affine(1f, 0f, 0f, 1f, -px, -py))
    return Matrix().also {
        it.values[0] = centered.a
        it.values[1] = centered.b
        it.values[4] = centered.c
        it.values[5] = centered.d
        it.values[12] = centered.e
        it.values[13] = centered.f
    }
}
