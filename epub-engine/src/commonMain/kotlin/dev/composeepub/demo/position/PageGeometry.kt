package dev.composeepub.demo.position

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathHitTester
import androidx.compose.ui.graphics.PathOperation
import dev.composeepub.demo.css.CssClipPath
import dev.composeepub.demo.css.CssClipPathKind
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderPaintStep
import dev.composeepub.demo.layout.insetRoundRect

/** 先逆转祖先变换，再在当前组局部坐标中检查内容盒、溢出和形状裁剪。 */
internal fun ReaderPage.localPoint(position: Offset, groupId: Int?): Offset {
    if (groupId == null) return position
    val step = paintPlan.group(groupId) ?: return position
    val group = step.group
    val parent = localPoint(position, group.parentId)
    if (!parent.isSpecified) return parent
    val local = step.matrix?.unmap(parent) ?: parent
    if (!local.isSpecified || group.descendantClip?.contains(local) == false) return Offset.Unspecified
    if (step.overflowCorners?.contains(local) == false) return Offset.Unspecified
    if (group.clipPath != null && !step.includes(local, group.clipPath)) return Offset.Unspecified
    return local
}

private fun ReaderPaintStep.Group.includes(local: Offset, clip: CssClipPath): Boolean {
    val path = shape ?: return false
    val bounds = path.getBounds()
    if (!bounds.contains(local)) return false
    return when (clip.kind) {
        CssClipPathKind.Circle, CssClipPathKind.Ellipse -> {
            val x = (local.x - bounds.center.x) * 2f / bounds.width
            val y = (local.y - bounds.center.y) * 2f / bounds.height
            x * x + y * y <= 1f
        }
        CssClipPathKind.Inset -> clip.insetRadiiX.isEmpty() || local in clip.insetRoundRect(clipBox, bounds)
        CssClipPathKind.Polygon -> local in PathHitTester().apply { updatePath(path) }
    }
}

private val Matrix.determinant get() = values[0] * values[5] - values[1] * values[4]

/** 只使用 CSS 二维仿射分量，不修改绘制矩阵。退化矩阵没有可点击面积。 */
private fun Matrix.unmap(point: Offset): Offset {
    val m = values
    val determinant = this.determinant
    if (determinant == 0f) return Offset.Unspecified
    val x = point.x - m[12]
    val y = point.y - m[13]
    return Offset((m[5] * x - m[4] * y) / determinant, (m[0] * y - m[1] * x) / determinant)
}

/** 平移和轴向缩放直接映射矩形。旋转、斜切或形状裁剪保留轮廓到最外层再取包围框。 */
internal fun ReaderPage.visualBounds(bounds: Rect, groupId: Int?): Rect {
    var id = groupId ?: return bounds
    var rect = bounds
    while (true) {
        val step = paintPlan.group(id) ?: return rect
        val matrix = step.matrix
        if (step.group.clipPath != null || step.overflowPath != null ||
            matrix != null && (matrix.values[1] != 0f || matrix.values[4] != 0f)
        ) {
            return transformedBounds(rect, step)
        }
        step.group.descendantClip?.let { rect = rect.intersect(it) }
        if (rect.isEmpty) return Rect.Zero
        if (matrix != null) rect = matrix.map(rect)
        id = step.group.parentId ?: return rect
    }
}

private fun ReaderPage.transformedBounds(rect: Rect, first: ReaderPaintStep.Group): Rect {
    if (rect.isEmpty) return Rect.Zero
    var path = Path().apply { addRect(rect) }
    var step = first
    while (true) {
        val group = step.group
        group.descendantClip?.let { path = path.intersectRect(it) }
        step.overflowPath?.let { path = Path.combine(PathOperation.Intersect, path, it) }
        if (group.clipPath != null) {
            val clip = step.shape ?: return Rect.Zero
            path = Path.combine(PathOperation.Intersect, path, clip)
        }
        if (path.isEmpty) return Rect.Zero
        step.matrix?.let {
            if (it.determinant == 0f) return Rect.Zero
            path.transform(it)
        }
        step = group.parentId?.let(paintPlan::group) ?: return path.getBounds()
    }
}

private fun Path.intersectRect(rect: Rect): Path =
    Path.combine(PathOperation.Intersect, this, Path().apply { addRect(rect) })
