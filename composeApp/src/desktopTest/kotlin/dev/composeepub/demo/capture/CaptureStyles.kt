package dev.composeepub.demo.capture

import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.layout.FontRunResolver
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.composeFamily
import dev.composeepub.demo.layout.toSpanStyle
import dev.composeepub.demo.layout.usedFontSize
import dev.composeepub.demo.ui.BookFontResolution

/** 只索引本次分页已消费的样式树；不解析 CSS，也不补造无法观测的渲染字段。 */
internal class CaptureStyles(
    chapter: StyledChapter?,
    private val resolutionFor: (FontFamily) -> BookFontResolution? = { null },
    private val resolver: FontRunResolver? = null,
) {
    private data class Source(val owner: StyledElement, val block: StyledElement?)
    private val sources = mutableMapOf<List<Int>, Source>()
    private val objectStyles = mutableMapOf<List<Int>, CssStyle>()
    private val unsupported = linkedSetOf<String>()

    init {
        fun visit(node: StyledNode, owner: StyledElement?, block: StyledElement?) {
            when (node) {
                is StyledText -> if (owner != null) node.sourcePath?.let { sources[it] = Source(owner, block) }
                is StyledElement -> {
                    if (node.style.display == CssDisplay.TableCell || node.style.display == CssDisplay.InlineBlock ||
                        node.tag == "td" || node.tag == "th") {
                        node.sourcePath?.let { objectStyles[it] = node.style }
                    }
                    val next = if (node.style.display in textBlocks) node else block
                    node.children.forEach { visit(it, node, next) }
                }
            }
        }
        chapter?.let { visit(it.root, null, null) }
    }

    val limitations: List<String> get() = unsupported.toList()

    /** 对象样式取自自身节点，不能借用首行或子元素的样式。 */
    fun box(path: List<Int>?): CaptureJson? = path?.let { objectStyles[it] }?.let(::objectStyle)

    fun objectStyle(css: CssStyle): CaptureJson {
        val family = resolver?.resolve(css.fontFamilies, css.fontStretch) ?: css.fontFamilies.composeFamily()
        val ratio = css.fontSizeAdjust?.let {
            resolver?.xHeightRatio(css.fontFamilies, FontWeight(css.fontWeight), if (css.italic) FontStyle.Italic else FontStyle.Normal)
        }
        val base = css.toSpanStyle(null, family, css.usedFontSize(ratio))
        val span = if (css.color == null) base.copy(color = capturePalette.text) else base
        return style(css, span, css.fontSize, css.fontFamilies, css.writingMode.name.replaceFirstChar(Char::lowercaseChar))
    }

    fun detached(layout: TextLayoutResult, writingMode: String): CaptureJson {
        unsupported += "ruby/glyph.style：生产载荷未携带独立计算样式，只导出真实绘制TLR可观测字段"
        val input = layout.layoutInput
        val span = input.text.spanStyles.filter { it.start == 0 && it.end == input.text.length }
            .fold(input.style.toSpanStyle()) { value, range -> value.merge(range.item) }
        return style(null, span, input.style.fontSize.cssPx(), null, writingMode)
    }

    fun line(line: ReaderLine, painted: TextLayoutResult): CaptureJson {
        val blocks = line.sourceRuns.mapNotNull { sources[it.domPath]?.block }.distinct()
        val css = blocks.singleOrNull()?.style
        val input = painted.layoutInput
        val colors = segments(line, painted).map { it.third.color }.distinct()
        val base = input.style.toSpanStyle().let { span ->
            if (colors.size == 1) span.copy(color = colors.single()) else span
        }
        return style(css, base, input.style.fontSize.cssPx(), line.baseFontFamilies,
            line.writingMode.name.replaceFirstChar(Char::lowercaseChar))
    }

    fun runs(line: ReaderLine, painted: TextLayoutResult): List<CaptureJson> {
        val result = mutableListOf<CaptureJson>()
        for ((start, end, span) in segments(line, painted)) {
            val source = line.sourceRuns.firstOrNull { it.layoutStart <= start && it.layoutEnd > start }
                ?.let { sources[it.domPath] }
            val css = source?.owner?.style
            // 行保留作者声明，区间读取排版选中的单族，未投影时仍保留原请求。
            val families = span.fontFamily?.let(resolutionFor)?.declared ?: css?.fontFamilies
            val shift = span.baselineShift?.multiplier
            val baseline = if (shift == null || shift == 0f) 0f else null.also {
                unsupported += "runs.baselineShift：TLR仅保留相对ascent的倍率，缺少实际glyph-run基线；倍率保留于layoutSpans"
            }
            val record = mapOf("displayRange" to listOf(start - line.layoutStart, end - line.layoutStart),
                "style" to style(css, span, painted.layoutInput.style.fontSize.cssPx(), families,
                    line.writingMode.name.replaceFirstChar(Char::lowercaseChar)), "baselineShift" to baseline)
            val previous = result.lastOrNull()
            if (previous != null && previous["style"] == record["style"] && previous["baselineShift"] == baseline &&
                (previous["displayRange"] as List<*>)[1] == start - line.layoutStart
            ) {
                result[result.lastIndex] = previous + ("displayRange" to listOf(
                    (previous["displayRange"] as List<*>)[0], end - line.layoutStart))
            } else result += record
        }
        return result
    }

    /** 原生跨度保留叠加顺序；手动两端对齐、word-spacing 和绘制 palette 的覆盖不丢失。 */
    fun layoutSpans(line: ReaderLine, painted: TextLayoutResult): List<CaptureJson> =
        painted.layoutInput.text.spanStyles.mapNotNull { range ->
            val start = maxOf(range.start, line.layoutStart)
            val end = minOf(range.end, line.layoutEnd)
            if (start >= end) null else mapOf("displayRange" to listOf(start - line.layoutStart, end - line.layoutStart),
                "style" to rawSpan(range.item, painted.layoutInput.style.fontSize.cssPx()))
        }

    private fun segments(line: ReaderLine, layout: TextLayoutResult): List<Triple<Int, Int, SpanStyle>> {
        val spans = layout.layoutInput.text.spanStyles
        val boundaries = (listOf(line.layoutStart, line.layoutEnd) + spans.flatMap { listOf(it.start, it.end) } +
            line.sourceRuns.flatMap { listOf(it.layoutStart, it.layoutEnd) })
            .filter { it in line.layoutStart..line.layoutEnd }.distinct().sorted()
        return boundaries.zipWithNext().map { (start, end) ->
            val effective = spans.filter { it.start <= start && it.end >= end }
                .fold(layout.layoutInput.style.toSpanStyle()) { value, range -> value.merge(range.item) }
            Triple(start, end, effective)
        }
    }

    private fun style(css: CssStyle?, span: SpanStyle, baseSize: Float?, families: List<String>?, writingMode: String): CaptureJson {
        val size = span.fontSize.usedSize(baseSize)
        val weight = span.fontWeight?.weight
        val fontStyle = span.fontStyle
        val plan = span.fontFamily?.let(resolutionFor)?.variants?.singleOrNull {
            it.weight == weight && it.style == fontStyle
        }
        if (css == null) unsupported += "style：部分行或生成文本缺少唯一的正式样式节点，CSS字段为空"
        if (plan == null) unsupported += "style.fontFamily/fontFallback：未取得该请求变体的真实lease记录"
        if (!span.color.isSpecified) unsupported += "style.colorArgb：TLR无统一基础颜色，不能用首个子跨度冒充"
        return mapOf(
            "fontFamilies" to families, "fontSize" to css?.fontSize, "usedFontSize" to size,
            "fontWeight" to weight, "fontStyle" to fontStyle?.toString()?.lowercase(),
            // 此处是本次真实请求链，不宣称该族提供了实际glyph。
            "fontFamily" to plan?.requested?.firstOrNull(), "fontFallback" to plan?.requested?.drop(1),
            "lineHeight" to css?.lineHeight, "direction" to css?.direction?.name?.lowercase(),
            "writingMode" to writingMode, "textAlign" to css?.textAlign?.name?.lowercase(),
            "textJustify" to css?.textJustify?.name?.replaceFirstChar(Char::lowercaseChar),
            "textIndent" to css?.textIndentLength?.pixels("textIndent"),
            "whiteSpace" to css?.whiteSpace?.let { if (it == CssWhiteSpace.NoWrap) "nowrap" else it.name.replaceFirstChar(Char::lowercaseChar) },
            "letterSpacing" to (css?.letterSpacing ?: span.letterSpacing.cssPx()), "wordSpacing" to css?.wordSpacing,
            "margin" to css?.margin?.edges("margin"), "padding" to css?.padding?.edges("padding"),
            "colorArgb" to span.color.takeIf { it.isSpecified }?.toArgb()?.toUInt()?.toLong(),
            "backgroundArgb" to css?.let { (it.backgroundColor ?: 0u).toLong() },
            "textDecoration" to css?.textDecorationLines?.let { lines ->
                lines.joinToString(" ") { it.name.replaceFirstChar(Char::lowercaseChar) }.ifEmpty { "none" }
            },
        )
    }

    private fun CssInsets.edges(field: String): List<Float?> {
        unsupported += "style.$field：来自正式节点局部盒；生产行未携带Flutter祖先投影后的盒属性"
        return listOf(left, top, right, bottom).map { it.pixels(field) }
    }

    private fun CssLength.pixels(field: String): Float? = if (unit == CssLengthUnit.Px && calculation == null) value else null.also {
        unsupported += "style.$field：百分比或calc的真实包含块尺寸未由生产行携带，不能按视口代算"
    }

    companion object {
        private val textBlocks = setOf(CssDisplay.Block, CssDisplay.ListItem, CssDisplay.TableCell, CssDisplay.TableCaption, CssDisplay.InlineBlock)
    }
}

internal fun rawSpan(span: SpanStyle, baseSize: Float?): CaptureJson = mapOf(
    "fontSize" to span.fontSize.value.takeIf { span.fontSize.isSp || span.fontSize.isEm },
    "fontSizeUnit" to when { span.fontSize.isSp -> "sp"; span.fontSize.isEm -> "em"; else -> null },
    "usedFontSize" to span.fontSize.usedSize(baseSize).takeIf { span.fontSize.isSp || span.fontSize.isEm },
    "fontWeight" to span.fontWeight?.weight,
    "fontStyle" to span.fontStyle?.toString()?.lowercase(), "letterSpacing" to span.letterSpacing.cssPx(),
    "colorArgb" to span.color.takeIf { it.isSpecified }?.toArgb()?.toUInt()?.toLong(),
    "backgroundArgb" to span.background.takeIf { it.isSpecified }?.toArgb()?.toUInt()?.toLong(),
    "baselineShiftMultiplier" to span.baselineShift?.multiplier,
    "textDecoration" to span.textDecoration?.let { decoration -> listOfNotNull(
        "underline".takeIf { decoration.contains(TextDecoration.Underline) },
        "lineThrough".takeIf { decoration.contains(TextDecoration.LineThrough) },
    ).joinToString(" ").ifEmpty { "none" } },
)

private fun TextUnit.usedSize(baseSize: Float?): Float? = when { isSp -> value; isEm -> baseSize?.times(value); else -> baseSize }
private fun TextUnit.cssPx(): Float? = if (isSp) value else null
