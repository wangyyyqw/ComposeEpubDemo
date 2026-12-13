package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import dev.composeepub.demo.css.CssBackgroundSize
import dev.composeepub.demo.css.CssBleed
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.defaultBleed
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledText
import kotlin.math.abs

internal val noBleed = defaultBleed
internal val allEdges = CssBleed(left = true, right = true, top = true, bottom = true)

/** 仅独立且实际铺满正文的封面盒可以隐式扩展。普通卡片和多页长盒保留原框。 */
internal fun StyledElement.coverSurface(): StyledElement? {
    val body = if (tag == "body") this else children.filterIsInstance<StyledElement>().firstOrNull { it.tag == "body" }
    if (body == null || body.children.any { it is StyledText && it.text.isNotBlank() }) return null
    val child = body.children.filterIsInstance<StyledElement>().singleOrNull() ?: return null
    val style = child.style
    if (child.isImage() || style.height == null || style.backgroundImageUrl == null ||
        style.backgroundSize != CssBackgroundSize.Cover ||
        style.position in setOf(CssPosition.Fixed, CssPosition.Absolute) || style.float != CssFloat.None ||
        style.hasBorderRadius || style.transforms.isNotEmpty() || style.clipPath != null) return null
    return child
}

internal fun PageBand.decorationBleed(rect: Rect, width: Int, height: Int, whole: Boolean): CssBleed {
    if (cover && whole && margin == CssInsets() &&
        abs(rect.width - width) < .01f && abs(rect.height - height) < .01f
    ) return allEdges
    return bleed
}

/** 负外边距仅放宽对应侧的裁剪，不拉伸背景，也不让续页重画首片顶边。 */
internal fun PageBand.marginEdges(rect: Rect, width: Int): CssBleed {
    if (rect.left >= 0f && rect.right <= width && rect.top >= 0f) return noBleed
    return CssBleed(
        left = rect.left < 0f && margin.left.resolve(width.toFloat()) < 0f,
        right = rect.right > width && margin.right.resolve(width.toFloat()) < 0f,
        top = rect.top < 0f && margin.top.resolve(width.toFloat()) < 0f,
    )
}

internal fun CssBleed.withMargins(margins: CssBleed) = if (!margins.any) this else
    CssBleed(left || margins.left, right || margins.right, top || margins.top, bottom)

internal fun Rect.expandedTo(paper: Rect, bleed: CssBleed): Rect = Rect(
    if (bleed.left) paper.left else left,
    if (bleed.top) paper.top else top,
    if (bleed.right) paper.right else right,
    if (bleed.bottom) paper.bottom else bottom,
)

/** 图片可以借用静态祖先的出血。新定位上下文截断投影，普通文字永远只读自己的声明。 */
internal fun StyledElement.imageBleed(ancestor: CssBleed): CssBleed = when {
    !isImage() && style.position != CssPosition.Static -> noBleed
    tag == "html" || tag == "body" || tag == "ol" || tag == "ul" || tag == "li" -> ancestor
    style.hasDeclaredBleed -> style.bleed
    style.position == CssPosition.Absolute || style.position == CssPosition.Fixed -> noBleed
    else -> ancestor
}

internal val ReaderPage.contentBounds get() = Rect(0f, 0f, viewportWidth.toFloat(), viewportHeight.toFloat())

/** 只放宽当前元素声明的方向，避免同页负边距和文字一起越出正文。 */
internal inline fun ReaderPage.clipContent(
    scope: DrawScope, paper: Rect?, edges: CssBleed, draw: DrawScope.() -> Unit,
) {
    if (paper == null || edges == allEdges) return scope.draw()
    val clip = contentBounds.expandedTo(paper, edges)
    scope.clipRect(clip.left, clip.top, clip.right, clip.bottom, block = draw)
}
