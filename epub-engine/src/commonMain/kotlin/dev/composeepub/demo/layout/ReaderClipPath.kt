package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import dev.composeepub.demo.css.CssBorders
import dev.composeepub.demo.css.CssClipPath
import dev.composeepub.demo.css.CssClipPathKind
import dev.composeepub.demo.css.CssClipRadiusExtent
import dev.composeepub.demo.css.CssGeometryBox
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.CssLength
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 计算基本形状的参照盒；padding/content 盒由边框宽度和已解算的 padding 得到。 */
internal fun clipReferenceBox(
    clip: CssClipPath,
    borderBox: Rect,
    borders: CssBorders,
    padding: CssInsets,
): Rect = when (clip.geometryBox) {
    CssGeometryBox.BorderBox -> borderBox
    CssGeometryBox.MarginBox -> borderBox
    CssGeometryBox.PaddingBox -> Rect(
        borderBox.left + borders.left.effectiveWidth,
        borderBox.top + borders.top.effectiveWidth,
        borderBox.right - borders.right.effectiveWidth,
        borderBox.bottom - borders.bottom.effectiveWidth,
    )
    CssGeometryBox.ContentBox -> Rect(
        borderBox.left + borders.left.effectiveWidth + padding.left.resolve(borderBox.width),
        borderBox.top + borders.top.effectiveWidth + padding.top.resolve(borderBox.height),
        borderBox.right - borders.right.effectiveWidth - padding.right.resolve(borderBox.width),
        borderBox.bottom - borders.bottom.effectiveWidth - padding.bottom.resolve(borderBox.height),
    )
}

/** 按冻结语义构造 clip-path；返回 null 表示形状退化，整组不绘制。 */
internal fun clipPathFor(clip: CssClipPath, box: Rect, starts: Boolean = true, ends: Boolean = true): Path? {
    if (box.width <= 0f || box.height <= 0f) return null
    fun resolve(length: CssLength, base: Float): Float = length.resolve(base)
    val path = Path()
    when (clip.kind) {
        CssClipPathKind.Inset -> {
            val rect = Rect(
                box.left + resolve(clip.insetLeft, box.width),
                box.top + resolve(clip.insetTop, box.height),
                box.right - resolve(clip.insetRight, box.width),
                box.bottom - resolve(clip.insetBottom, box.height),
            )
            if (rect.width <= 0f || rect.height <= 0f) return null
            if (clip.insetRadiiX.isEmpty()) {
                path.addRect(rect)
                return path
            }
            fun radiusAt(values: List<CssLength>, index: Int): CssLength = when (values.size) {
                1 -> values[0]
                2 -> values[if (index % 2 == 0) 0 else 1]
                3 -> values[if (index == 2) 2 else if (index % 2 == 0) 0 else 1]
                else -> values[index]
            }
            fun corner(index: Int): androidx.compose.ui.geometry.CornerRadius {
                if (if (index < 2) !starts else !ends) return androidx.compose.ui.geometry.CornerRadius.Zero
                val rx = resolve(radiusAt(clip.insetRadiiX, index), box.width)
                val ry = resolve(
                    if (clip.insetRadiiY.isEmpty()) radiusAt(clip.insetRadiiX, index) else radiusAt(clip.insetRadiiY, index),
                    box.height,
                )
                return androidx.compose.ui.geometry.CornerRadius(rx, ry)
            }
            path.addRoundRect(
                androidx.compose.ui.geometry.RoundRect(
                    rect, corner(0), corner(1), corner(2), corner(3),
                ),
            )
        }
        CssClipPathKind.Circle -> {
            val cx = box.left + resolve(clip.centerX, box.width)
            val cy = box.top + resolve(clip.centerY, box.height)
            val distances = listOf(cx - box.left, box.right - cx, cy - box.top, box.bottom - cy)
            val diagonal = sqrt((box.width * box.width + box.height * box.height) / 2f)
            val radius = clip.circleRadius?.resolve(diagonal) ?: when (clip.circleExtent) {
                CssClipRadiusExtent.FarthestSide -> distances.max()
                else -> distances.min()
            }
            if (radius <= 0f) return null
            path.addOval(Rect(cx - radius, cy - radius, cx + radius, cy + radius))
        }
        CssClipPathKind.Ellipse -> {
            val cx = box.left + resolve(clip.centerX, box.width)
            val cy = box.top + resolve(clip.centerY, box.height)
            fun extent(value: CssClipRadiusExtent?, near: Float, far: Float): Float =
                if (value == CssClipRadiusExtent.FarthestSide) max(near, far) else min(near, far)
            val rx = clip.ellipseRadiusX?.resolve(box.width)
                ?: extent(clip.ellipseExtentX, cx - box.left, box.right - cx)
            val ry = clip.ellipseRadiusY?.resolve(box.height)
                ?: extent(clip.ellipseExtentY, cy - box.top, box.bottom - cy)
            if (rx <= 0f || ry <= 0f) return null
            path.addOval(Rect(cx - rx, cy - ry, cx + rx, cy + ry))
        }
        CssClipPathKind.Polygon -> {
            if (clip.points.isEmpty()) return null
            val first = clip.points.first()
            path.moveTo(box.left + resolve(first.x, box.width), box.top + resolve(first.y, box.height))
            for (point in clip.points.drop(1)) {
                path.lineTo(box.left + resolve(point.x, box.width), box.top + resolve(point.y, box.height))
            }
            path.close()
            path.fillType = if (clip.evenOdd) PathFillType.EvenOdd else PathFillType.NonZero
        }
    }
    return path
}
