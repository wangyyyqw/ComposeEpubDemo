package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.epub.directNoteAttributes
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.resolveBoxHeight
import dev.composeepub.demo.css.resolveBoxWidth

/** 原子盒在宿主布局串中只占一个对象；内部来源和测量结果独立保留。 */
internal data class InlineBox(
    val layoutOffset: Int,
    val anchorOffset: Int,
    val domPath: List<Int>?,
    val style: CssStyle,
    val width: Float,
    val height: Float,
    val marginLeft: Float,
    val marginRight: Float,
    val marginTop: Float,
    val marginBottom: Float,
    val alignment: InlineImageAlignment,
    val content: InlineBoxContent? = null,
) {
    val outerWidth get() = (marginLeft + width + marginRight).coerceAtLeast(0f)
    val outerHeight get() = (marginTop + height + marginBottom).coerceAtLeast(0f)
    val ascent get() = if (alignment.align == CssVerticalAlign.Baseline) (content?.baseline?.plus(marginTop) ?: outerHeight) - alignment.shift
        else alignment.ascent(outerHeight)

    fun placed(left: Float, baseline: Float, line: LineBox): MeasuredInlineBox {
        val top = when (alignment.align) {
            CssVerticalAlign.Top -> baseline - line.ascent
            CssVerticalAlign.Bottom -> baseline - line.ascent + line.height - outerHeight
            else -> baseline - ascent
        }
        return MeasuredInlineBox(this, Rect(left + marginLeft, top + marginTop,
            left + marginLeft + width, top + marginTop + height))
    }
}

internal data class MeasuredInlineBox(val box: InlineBox, val rect: Rect)

/** 内部内容坐标以边框盒左上角为原点，来源偏移仍属于原章节。 */
internal data class InlineBoxContent(
    val paragraph: InlineParagraph,
    val lines: List<MeasuredLine>,
    val left: Float,
    val top: Float,
    val baseline: Float,
    val clip: Rect? = null,
)

/** 与绘制共享的实际边框盒，用于零长度正文的链接／脚注命中。 */
data class ReaderInlineBox(
    val anchorOffset: Int,
    val domPath: List<Int>?,
    val cfi: String?,
    val rect: Rect,
    /** 非空盒的文字和图片有独立命中几何，盒背景只作为空隙命中的回退。 */
    val hasContent: Boolean = false,
    val paintGroupId: Int? = null,
    /** 盒内首行来源与元素命中 CFI 分开，空盒没有文字锚点。 */
    internal val contentCfi: String? = null,
    internal val paintOrder: Int = 0,
)

internal fun StyledElement.measureEmptyInlineBox(
    containing: FlowBox, alignment: InlineImageAlignment, anchorOffset: Int,
): InlineBox {
    val style = markerStyle()
    val reference = containing.width
    val left = style.padding.left.resolve(reference) + style.border.left.effectiveWidth
    val right = style.padding.right.resolve(reference) + style.border.right.effectiveWidth
    val top = style.padding.top.resolve(reference) + style.border.top.effectiveWidth
    val bottom = style.padding.bottom.resolve(reference) + style.border.bottom.effectiveWidth
    val marginLeft = style.margin.left.resolve(reference)
    val marginRight = style.margin.right.resolve(reference)
    val available = minOf(reference, left + right + marginLeft + marginRight)
    val width = style.resolveBoxWidth(reference, available)
    val height = style.resolveBoxHeight(reference, 0f, containing.height)
    val marginTop = style.margin.top.resolve(reference)
    val marginBottom = style.margin.bottom.resolve(reference)
    return InlineBox(0, anchorOffset, sourcePath, style, width + left + right, height + top + bottom,
        marginLeft, marginRight, marginTop, marginBottom, alignment)
}

/** 只缩放固定背景注号，普通链接、百分比盒和直接图片保留原有排版路径。 */
private fun StyledElement.markerStyle(): CssStyle {
    val width = style.width ?: return style
    val height = style.height ?: return style
    if (isImage() || style.backgroundImageUrl == null ||
        width.unit != CssLengthUnit.Px || height.unit != CssLengthUnit.Px ||
        width.calculation != null || height.calculation != null || width.value <= 0f || height.value <= 0f ||
        directNoteAttributes.none { !attributes[it].isNullOrBlank() }) return style
    return style.copy(width = width.copy(value = width.value * 1.4f), height = height.copy(value = height.value * 1.4f))
}
