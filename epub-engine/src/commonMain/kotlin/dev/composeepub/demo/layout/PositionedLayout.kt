package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.CssBoxSizing
import dev.composeepub.demo.css.CssClear
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssMixBlendMode
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.autoMargin
import dev.composeepub.demo.css.positionOffsets
import dev.composeepub.demo.css.zIndex

internal val CssStyle.outOfFlowPosition get() = position == CssPosition.Absolute || position == CssPosition.Fixed

/** 相对定位只改变绘制与命中位置；百分比 top/bottom 在包含块高度不确定时按 auto 处理。 */
internal fun CssStyle.relativeOffset(containingWidth: Float, containingHeight: Float?): Offset {
    if (position != CssPosition.Relative) return Offset.Zero
    val offsets = positionOffsets ?: return Offset.Zero
    fun vertical(length: CssLength?): Float? {
        if (length == null) return null
        val percent = length.unit == CssLengthUnit.Percent || length.calculation?.hasPercent == true
        if (percent && containingHeight == null) return null
        return length.resolve(containingHeight ?: 0f)
    }
    val left = offsets.left?.resolve(containingWidth)
    val right = offsets.right?.resolve(containingWidth)
    val top = vertical(offsets.top)
    val bottom = vertical(offsets.bottom)
    val x = when {
        left != null -> left
        right != null -> -right
        else -> 0f
    }
    val y = when {
        top != null -> top
        bottom != null -> -bottom
        else -> 0f
    }
    return Offset(x, y)
}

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
        // 两端都已定位时，自动外距分配边框盒之外的余量。纵向百分比外距也以宽度为基准。
        fun leading(free: Float, start: CssLength, end: CssLength, horizontal: Boolean): Float {
            val rtl = horizontal && (owner?.node?.style?.direction ?: style.direction) == CssDirection.Rtl
            return when {
                start == autoMargin && end == autoMargin ->
                    if (horizontal && free < 0f) (if (rtl) free else 0f) else free / 2f
                start == autoMargin || rtl && end != autoMargin -> free - end.resolve(bounds.width)
                else -> start.resolve(bounds.width)
            }
        }
        val x = when {
            left != null && right != null -> bounds.left + left +
                leading(bounds.width - left - right - width, margin.left, margin.right, true)
            right != null -> bounds.right - right - width - margin.right.resolve(bounds.width)
            else -> bounds.left + (left ?: 0f) + margin.left.resolve(bounds.width)
        }
        val y = when {
            top != null && bottom != null -> bounds.top + top +
                leading(bounds.height - top - bottom - height, margin.top, margin.bottom, false)
            top != null -> bounds.top + top + margin.top.resolve(bounds.width)
            bottom != null -> bounds.bottom - bottom - height - margin.bottom.resolve(bounds.width)
            else -> staticTop + margin.top.resolve(bounds.width)
        }
        return Offset(x, y)
    }
}

/** 复用普通块排版与绘制组，在独立坐标中只计算一次盒模型。外边距归定位阶段处理。 */
internal fun CssStyle.positionedRoot(parent: FlowBox, intrinsic: Float?, image: Boolean, stretchHeight: Float?): CssStyle {
    val offsets = positionOffsets
    val left = offsets?.left?.resolve(parent.width)
    val right = offsets?.right?.resolve(parent.width)
    val horizontal = padding.left.resolve(parent.width) + padding.right.resolve(parent.width) + border.horizontal
    val available = parent.width - (left ?: 0f) - (right ?: 0f) -
        margin.left.resolve(parent.width) - margin.right.resolve(parent.width)
    // 内容盒直接使用测得的宽度，避免小数内边距先加后减使整像素宽度向下取整时少一像素。
    val borderBox = boxSizing == CssBoxSizing.BorderBox
    val limit = if (borderBox) available else available - horizontal
    val auto = if (intrinsic == null || left != null && right != null) limit
        else minOf(limit, if (borderBox) intrinsic + horizontal else intrinsic)
    val resolved = if (image || width != null) width else CssLength(auto.coerceAtLeast(0f))
    // 外边偏移已由 PreparedPositioned 消费，子页根不能再按普通相对定位平移一次。
    val local = components.copy(position = components.position.copy(offsets = null))
    val resolvedHeight = if (image) height else positionedHeight(parent.width, stretchHeight)
    return copy(
        display = if (display == CssDisplay.Inline || display == CssDisplay.InlineBlock) CssDisplay.Block else display,
        position = if (image) position else CssPosition.Relative, float = CssFloat.None, clear = CssClear.None,
        margin = CssInsets(), width = resolved, height = resolvedHeight, breakBefore = false, breakAfter = false,
        backgroundPosition = backgroundPosition.withComponents(local),
    )
}

/** 包含块高度明确且上下偏移齐全时才拉伸。最小和最大高度仍由普通块解析。 */
private fun CssStyle.positionedHeight(width: Float, available: Float?): CssLength? {
    if (height != null || aspectRatio != null || available == null) return height
    val offsets = positionOffsets ?: return null
    val top = offsets.top?.resolve(available) ?: return null
    val bottom = offsets.bottom?.resolve(available) ?: return null
    val inset = if (boxSizing == CssBoxSizing.BorderBox) 0f else
        padding.top.resolve(width) + padding.bottom.resolve(width) + border.vertical
    val room = available - top - bottom - margin.top.resolve(width) - margin.bottom.resolve(width) - inset
    return CssLength(room.coerceAtLeast(0f))
}

internal fun PageBand.paddingBounds(top: Float, bottom: Float): Rect {
    val l = left + (border?.left?.effectiveWidth ?: 0f)
    val t = top + (border?.top?.effectiveWidth ?: 0f)
    val r = left + width - (border?.right?.effectiveWidth ?: 0f)
    val b = bottom - (border?.bottom?.effectiveWidth ?: 0f)
    return Rect(l, t, maxOf(l, r), maxOf(t, b))
}

/** 四边定位的空装饰框要等祖先分片闭合才能确定高度。含内容或独立合成效果的元素仍走子页。 */
internal fun StyledElement.isStretchDecoration(borderOnly: Boolean = false): Boolean {
    if (source != StyledElementSource.Before && source != StyledElementSource.After) return false
    if ((children.singleOrNull() as? StyledText)?.text != "") return false
    val offsets = style.positionOffsets ?: return false
    return with(style) {
        position == CssPosition.Absolute && visibility == CssVisibility.Visible &&
            offsets.left != null && offsets.right != null && offsets.top != null && offsets.bottom != null &&
            width == null && height == null && minWidth == null && minHeight == null &&
            maxWidth == null && maxHeight == null && canStretchDecoration(borderOnly) && borderImage == null &&
            components.decoration.box?.visible != true && opacity == 1f && zIndex <= 0 &&
            transforms.isEmpty() && filters.isEmpty() && backdropFilters.isEmpty() &&
            clipPath == null && mixBlendMode == CssMixBlendMode.Normal
    }
}

// 仅负层级底纹可随父框绘制，前景遮罩保留原来的合成次序。
private fun CssStyle.canStretchDecoration(borderOnly: Boolean): Boolean {
    if (backgroundColor == null && backgroundLayers.isEmpty()) return border.horizontal + border.vertical > 0f
    return !borderOnly && zIndex < 0 && backgroundLayers.all { it.url == null }
}

internal fun PageBand.stretchDecorationRect(style: CssStyle, rect: Rect, starts: Boolean, ends: Boolean): Rect {
    val bounds = paddingBounds(rect.top, rect.bottom)
    val offsets = requireNotNull(style.positionOffsets)
    val margin = style.margin
    return Rect(
        bounds.left + offsets.left!!.resolve(bounds.width) + margin.left.resolve(bounds.width),
        if (starts) bounds.top + offsets.top!!.resolve(bounds.height) + margin.top.resolve(bounds.width) else rect.top,
        bounds.right - offsets.right!!.resolve(bounds.width) - margin.right.resolve(bounds.width),
        if (ends) bounds.bottom - offsets.bottom!!.resolve(bounds.height) - margin.bottom.resolve(bounds.width) else rect.bottom,
    )
}

/** 全局固定定位误用于双层框唯一的居中文字时，保留文字盒，让它在原文处撑开外框。 */
internal fun StyledElement.isFramedCaption(parent: StyledElement): Boolean {
    if (style.position != CssPosition.Fixed || style.display != CssDisplay.Block ||
        style.textAlign != CssTextAlign.Center || style.width != null || style.height != null ||
        (children.singleOrNull() as? StyledText)?.text.isNullOrBlank()) return false
    val offsets = style.positionOffsets ?: return false
    if (offsets.top == null || offsets.bottom != null || offsets.left == null || offsets.right == null ||
        parent.style.position != CssPosition.Relative || parent.style.height != null ||
        parent.style.border.horizontal == 0f || parent.style.border.vertical == 0f) return false
    var framed = false
    for (child in parent.children) {
        if (child === this) continue
        if (child is StyledText && child.text.isBlank()) continue
        if (child !is StyledElement || !child.isStretchDecoration(borderOnly = true)) return false
        framed = true
    }
    return framed
}
