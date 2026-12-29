package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import dev.composeepub.demo.css.CssBackgroundAttachment
import dev.composeepub.demo.css.CssBackgroundRepeat
import dev.composeepub.demo.css.CssBackgroundSize
import dev.composeepub.demo.css.CssDisplay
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
internal val bannerEdges = CssBleed(left = true, right = true, top = true)

/** 固定满屏底图与独立标题框共用整纸，带有后续正文的章节仍按阅读区排版。 */
internal fun StyledElement.isVolumeOpening(): Boolean {
    if (tag != "body" || style.backgroundImageUrl == null || style.backgroundSize != CssBackgroundSize.Cover ||
        style.backgroundRepeat != CssBackgroundRepeat.NoRepeat || style.backgroundAttachment != CssBackgroundAttachment.Fixed
    ) return false
    val heading = children.singleOrNull {
        when (it) {
            is StyledText -> it.text.isNotBlank()
            is StyledElement -> it.style.display != CssDisplay.None
        }
    } as? StyledElement ?: return false
    return heading.tag in HEADINGS && heading.style.backgroundImageUrl != null &&
        heading.style.backgroundSize == CssBackgroundSize.Contain && heading.style.backgroundRepeat == CssBackgroundRepeat.NoRepeat
}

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

/** 章首通栏标题仅补齐纯色背景上方的纸面留白，不改变文字、命中范围和滚动片段。 */
internal fun PageBand.backgroundRect(rect: Rect, whole: Boolean): Rect {
    if (!openingHeading || !whole || rect.top >= 0f || rect.top <= paper.top ||
        rect.left > paper.left || rect.right < paper.right || margin.top.resolve(paper.width) >= 0f ||
        margin.left.resolve(paper.width) >= 0f || margin.right.resolve(paper.width) >= 0f) return rect
    return if (hasPlainBackdrop) rect.copy(top = paper.top) else rect
}

private val PageBand.hasPlainBackdrop: Boolean
    get() = color?.alpha == 1f && gradient == null && backgroundImage == null && backgroundBox == null &&
        borderImage == null && (border == null || border.horizontal + border.vertical == 0f) &&
        opacity == 1f && transforms.isEmpty() && clipPath == null && filters.isEmpty() &&
        backdropFilters.isEmpty() && stretchBorders.isEmpty()

/** 正文图可能在分页后才解码，按实际贴边范围判断，不依赖位图或透明通道。 */
internal fun PageBand.canExtendBehindBanner(image: Rect, viewportWidth: Int): Boolean =
    hasPlainBackdrop && !clipOverflow && !backgroundBleed.any &&
        left <= .01f && left + width >= viewportWidth - .01f &&
        image.top <= paper.top + .01f && image.left <= paper.left + .01f && image.right >= paper.right - .01f

internal fun PageBand.decorationBleed(
    rect: Rect, width: Int, height: Int, whole: Boolean, bleed: CssBleed = this.bleed,
): CssBleed {
    if (cover && whole && margin == CssInsets() &&
        abs(rect.width - width) < .01f && abs(rect.height - height) < .01f
    ) return allEdges
    if (!bleed.any || bleed == allEdges) return bleed
    // 页中装饰不得向上覆盖前文。下出血跟随正文流，不延伸到纸面底部。
    val sides = bleed.atSides(rect.left - margin.left.resolve(width.toFloat()),
        rect.right + margin.right.resolve(width.toFloat()), width)
    return sides.inFlow(rect.top <= .01f)
}

/** 全向出血保留整纸行为。普通图文的底边跟随后文，不吸附页脚。 */
internal fun CssBleed.inFlow(atTop: Boolean): CssBleed = when {
    !bottom && (!top || atTop) || this == allEdges -> this
    else -> copy(top = top && atTop, bottom = false)
}

/** 单向贴边要求已贴近对应的正文边界，双向贴边要求左右同时满足。 */
internal fun CssBleed.atSides(start: Float, end: Float, width: Int): CssBleed =
    if ((left && start > .01f) || (right && end < width - .01f)) copy(left = false, right = false) else this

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

internal val ReaderPage.contentBounds get() = openingPaper ?: Rect(0f, 0f, viewportWidth.toFloat(), viewportHeight.toFloat())

/** 只放宽当前元素声明的方向，避免同页负边距和文字一起越出正文。 */
internal inline fun ReaderPage.clipContent(
    scope: DrawScope, paper: Rect?, edges: CssBleed, draw: DrawScope.() -> Unit,
) {
    if (paper == null || edges == allEdges) return scope.draw()
    val clip = contentBounds.expandedTo(paper, edges)
    scope.clipRect(clip.left, clip.top, clip.right, clip.bottom, block = draw)
}
