package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.CssBoxSizing
import dev.composeepub.demo.css.CssClear
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.positionOffsets

internal val CssStyle.outOfFlowPosition get() = position == CssPosition.Absolute || position == CssPosition.Fixed

/** 包含块宽在测量期已知；纵向定位要等所在页的祖先片段闭合后再求值。 */
internal class PreparedPositioned(
    val page: ReaderPage,
    val style: CssStyle,
    val owner: PreparedBox?,
    val viewport: Rect,
) : PreparedEvent {
    override fun consume(pages: PageComposer) = pages.positioned(this)

    fun origin(bounds: Rect, staticTop: Float): Offset {
        val offsets = style.positionOffsets
        val margin = style.margin
        val borderBox = page.paintGroups.firstOrNull { it.parentId == null }?.borderBox
        val width = borderBox?.width ?: bounds.width
        val height = borderBox?.height ?: page.flowExtent
        val left = offsets?.left?.resolve(bounds.width)
        val top = offsets?.top?.resolve(bounds.height)
        val right = offsets?.right?.resolve(bounds.width)
        val bottom = offsets?.bottom?.resolve(bounds.height)
        val x = if (left == null && right != null) bounds.right - right - width - margin.right.resolve(bounds.width)
            else bounds.left + (left ?: 0f) + margin.left.resolve(bounds.width)
        val y = when {
            top != null -> bounds.top + top + margin.top.resolve(bounds.width)
            bottom != null -> bounds.bottom - bottom - height - margin.bottom.resolve(bounds.width)
            else -> staticTop + margin.top.resolve(bounds.width)
        }
        return Offset(x, y)
    }
}

/** 复用普通块排版与绘制组，在独立坐标中只计算一次盒模型。外边距归定位阶段处理。 */
internal fun CssStyle.positionedRoot(parent: FlowBox, intrinsic: Float?, image: Boolean): CssStyle {
    val offsets = positionOffsets
    val left = offsets?.left?.resolve(parent.width)
    val right = offsets?.right?.resolve(parent.width)
    val horizontal = padding.left.resolve(parent.width) + padding.right.resolve(parent.width) + border.horizontal
    val available = parent.width - (left ?: 0f) - (right ?: 0f) -
        margin.left.resolve(parent.width) - margin.right.resolve(parent.width)
    val auto = if (intrinsic == null || left != null && right != null) available else minOf(available, intrinsic + horizontal)
    val resolved = if (image || width != null) width else
        CssLength((auto - if (boxSizing == CssBoxSizing.BorderBox) 0f else horizontal).coerceAtLeast(0f))
    return copy(
        display = if (display == CssDisplay.Inline || display == CssDisplay.InlineBlock) CssDisplay.Block else display,
        position = if (image) position else CssPosition.Relative, float = CssFloat.None, clear = CssClear.None,
        margin = CssInsets(), width = resolved, breakBefore = false, breakAfter = false,
    )
}

internal fun PageBand.paddingBounds(top: Float, bottom: Float): Rect {
    val l = left + (border?.left?.effectiveWidth ?: 0f)
    val t = top + (border?.top?.effectiveWidth ?: 0f)
    val r = left + width - (border?.right?.effectiveWidth ?: 0f)
    val b = bottom - (border?.bottom?.effectiveWidth ?: 0f)
    return Rect(l, t, maxOf(l, r), maxOf(t, b))
}
