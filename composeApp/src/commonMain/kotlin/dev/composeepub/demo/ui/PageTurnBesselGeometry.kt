package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** 冻结页翻折痕、正反面路径与纸背反射所需的几何数据。 */
internal data class PageTurnBesselGeometry(
    val a: Offset,
    val f: Offset,
    val e: Offset,
    val h: Offset,
    val c: Offset,
    val j: Offset,
    val b: Offset,
    val k: Offset,
    val d: Offset,
    val i: Offset,
    val top: Boolean,
    val size: Size,
    val horizontal: Boolean = false,
) {
    fun frontPath(): Path {
        if (horizontal) {
            return Path().apply {
                addRect(Rect(0f, 0f, max(0f, a.x), size.height))
            }
        }
        return Path().apply {
            moveTo(0f, if (top) size.height else 0f)
            lineTo(0f, if (top) 0f else f.y)
            lineTo(c.x, c.y)
            quadraticTo(e.x, e.y, b.x, b.y)
            lineTo(a.x, a.y)
            lineTo(k.x, k.y)
            quadraticTo(h.x, h.y, j.x, j.y)
            lineTo(f.x, if (top) size.height else 0f)
            close()
        }
    }

    fun backPath(front: Path = frontPath()): Path {
        if (horizontal) {
            return Path().apply {
                addRect(Rect(a.x, 0f, d.x, size.height))
            }
        }
        val candidate = Path().apply {
            moveTo(a.x, a.y)
            lineTo(b.x, b.y)
            lineTo(d.x, d.y)
            lineTo(i.x, i.y)
            lineTo(k.x, k.y)
            close()
        }
        return Path.combine(PathOperation.Difference, candidate, front)
    }

    /** 关于抓取点与右页缘中点连线的镜像矩阵。 */
    fun reflectionMatrix(): Matrix {
        val normal = if (horizontal) {
            Offset(1f, 0f)
        } else {
            val delta = f - a
            delta / delta.getDistance()
        }
        val midpoint = (f + a) / 2f
        val aa = 1f - 2f * normal.x * normal.x
        val bb = -2f * normal.x * normal.y
        val dd = 1f - 2f * normal.y * normal.y
        return Matrix().also { matrix ->
            matrix.values[0] = aa
            matrix.values[1] = bb
            matrix.values[4] = bb
            matrix.values[5] = dd
            matrix.values[12] = midpoint.x - aa * midpoint.x - bb * midpoint.y
            matrix.values[13] = midpoint.y - bb * midpoint.x - dd * midpoint.y
        }
    }

    fun shadowPoint(): Offset {
        val dy = if (top) e.y - a.y else a.y - e.y
        val angle = PI.toFloat() / 4f - atan2(dy, a.x - e.x)
        return Offset(
            a.x + 7.07f * cos(angle),
            a.y + (if (top) 1f else -1f) * 7.07f * sin(angle),
        )
    }

    companion object {
        fun resolve(
            size: Size,
            touch: Offset,
            top: Boolean = false,
            horizontal: Boolean = false,
        ): PageTurnBesselGeometry? {
            if (size.isEmpty() || !size.width.isFinite() || !size.height.isFinite() ||
                !touch.x.isFinite() || !touch.y.isFinite()
            ) return null

            if (horizontal) return edge(size, touch, top)
            val a = constrainCorner(size, touch, top)
            val f = Offset(size.width, if (top) 0f else size.height)
            return solve(size, a, f, top)
        }

        private fun constrainCorner(size: Size, touch: Offset, top: Boolean): Offset {
            val epsilon = min(0.1f, min(size.width, size.height) / 2f)
            val touchX = touch.x.coerceIn(-size.width, size.width - epsilon)
            val horizontalDistance = size.width - touchX
            val minimumCreaseX = min(0f, touchX / 2f)
            val maximumDistance = 4f * (size.width - minimumCreaseX) / 3f
            val maximumVertical = sqrt(
                max(0f, horizontalDistance * (maximumDistance - horizontalDistance)),
            )
            val verticalDistance = (if (top) touch.y else size.height - touch.y).coerceIn(
                epsilon,
                max(epsilon, min(size.height - epsilon, maximumVertical)),
            )
            return Offset(touchX, if (top) verticalDistance else size.height - verticalDistance)
        }

        private fun edge(size: Size, touch: Offset, top: Boolean): PageTurnBesselGeometry? {
            val fold = (size.width + touch.x) / 2f
            val remaining = max(0f, min(size.width - touch.x, size.width + touch.x))
            val radius = min(size.width * 0.16f, remaining * 0.8f / PI.toFloat())
            val curveStart = fold - PI.toFloat() * radius / 2f
            val crease = curveStart + radius
            return geometry(
                a = touch,
                f = Offset(size.width, touch.y),
                e = Offset(curveStart, 0f),
                h = Offset(curveStart, size.height),
                c = Offset(fold, 0f),
                j = Offset(fold, size.height),
                b = Offset(touch.x, 0f),
                k = Offset(touch.x, size.height),
                d = Offset(crease, 0f),
                i = Offset(crease, size.height),
                top = top,
                size = size,
                horizontal = true,
            )
        }

        private fun solve(size: Size, a: Offset, f: Offset, top: Boolean): PageTurnBesselGeometry? {
            val g = (a + f) / 2f
            val dx = f.x - g.x
            val dy = f.y - g.y
            if (abs(dx) < 1e-8f || abs(dy) < 1e-8f) return null

            val e = Offset(g.x - dy * dy / dx, f.y)
            val h = Offset(f.x, g.y - dx * dx / dy)
            val c = Offset(e.x - (f.x - e.x) / 2f, f.y)
            val j = Offset(f.x, h.y - (f.y - h.y) / 2f)
            val b = intersection(a, e, c, j) ?: return null
            val k = intersection(a, h, c, j) ?: return null
            return geometry(
                a = a,
                f = f,
                e = e,
                h = h,
                c = c,
                j = j,
                b = b,
                k = k,
                d = (c + e * 2f + b) / 4f,
                i = (j + h * 2f + k) / 4f,
                top = top,
                size = size,
            )
        }

        private fun intersection(p: Offset, q: Offset, r: Offset, s: Offset): Offset? {
            val u = q - p
            val v = s - r
            val divisor = u.x * v.y - u.y * v.x
            if (abs(divisor) < 1e-8f) return null
            val w = r - p
            val result = p + u * ((w.x * v.y - w.y * v.x) / divisor)
            return result.takeIf { it.x.isFinite() && it.y.isFinite() }
        }

        private fun geometry(
            a: Offset,
            f: Offset,
            e: Offset,
            h: Offset,
            c: Offset,
            j: Offset,
            b: Offset,
            k: Offset,
            d: Offset,
            i: Offset,
            top: Boolean,
            size: Size,
            horizontal: Boolean = false,
        ): PageTurnBesselGeometry? {
            val points = listOf(a, f, e, h, c, j, b, k, d, i)
            if (points.any { !it.x.isFinite() || !it.y.isFinite() }) return null
            return PageTurnBesselGeometry(a, f, e, h, c, j, b, k, d, i, top, size, horizontal)
        }
    }
}
