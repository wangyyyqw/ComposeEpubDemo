package dev.composeepub.demo.capture

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.layout.FontRunResolver
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderPagePaint
import dev.composeepub.demo.layout.ReaderSourceMarkerKind
import dev.composeepub.demo.layout.composeFamily
import dev.composeepub.demo.layout.createsAuthoredInlineRun
import dev.composeepub.demo.layout.isImage
import dev.composeepub.demo.layout.toSpanStyle
import dev.composeepub.demo.layout.usedFontSize
import dev.composeepub.demo.ui.BookFontResolution

private val latinWord = Regex("[A-Za-z]{2,}")

/** 只索引本次分页已消费的样式树；不解析 CSS，也不补造无法观测的渲染字段。 */
internal class CaptureStyles(
    chapter: StyledChapter?,
    private val resolutionFor: (FontFamily) -> BookFontResolution? = { null },
    private val resolver: FontRunResolver? = null,
    contentWidth: Int? = null,
    private val embedded: Map<String, CaptureFontNames> = emptyMap(),
) {
    private class Style(val css: CssStyle, val margin: List<Double>? = null, val runDirection: CssDirection = css.direction)
    private class Block(val node: StyledElement, val style: Style)
    private class Source(val style: Style, val block: Block?)
    private val sources = mutableMapOf<List<Int>, Source>()
    private val objectStyles = mutableMapOf<List<Int>, CssStyle>()
    private val unsupported = linkedSetOf<String>()

    init {
        fun visit(node: StyledElement, parent: Block?, margins: CaptureMargins?, inherited: Style? = null) {
            if (node.style.display in objectDisplays || node.tag == "td" || node.tag == "th") {
                node.sourcePath?.let { objectStyles[it] = node.style }
            }
            val block = if (node.style.display in textBlocks) Block(node, Style(node.style, margins?.project(node))) else parent
            // 横排无声明节点沿用最近的有效样式。竖排保留字形和注音基文的原始来源。
            val owner = when {
                block?.node === node -> block.style
                inherited != null && block?.style?.css?.writingMode == CssWritingMode.HorizontalTb &&
                    node.source == StyledElementSource.Document && !node.createsAuthoredInlineRun() -> inherited
                // 冻结端行内级联读取 CSS 声明，单独的 HTML dir 不覆盖父级区间方向。
                else -> Style(node.style, runDirection = node.style.declaredDirection ?: inherited?.runDirection ?: node.style.direction)
            }
            val nested = if (node.children.any { it is StyledElement }) margins?.descendants(node) else null
            for (child in node.children) when (child) {
                is StyledText -> child.sourcePath?.let { sources[it] = Source(owner, block) }
                is StyledElement -> {
                    // 图片和行内盒的占位符属于宿主，盒自身仍由 objectStyles 独立采集。
                    if (block != null && (child.isImage() || child.style.display == CssDisplay.InlineBlock)) {
                        child.sourcePath?.let { sources[it] = Source(block.style, block) }
                    }
                    visit(child, block, nested, owner)
                }
            }
        }
        chapter?.let { visit(it.root, null, contentWidth?.let { width -> CaptureMargins(width.toDouble()) }) }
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
        return style(Style(css), span, css.fontSize, css.fontFamilies.map(::groupName),
            css.writingMode.name.replaceFirstChar(Char::lowercaseChar))
    }

    fun detached(layout: TextLayoutResult, writingMode: String): CaptureJson {
        unsupported += "ruby/glyph.style：生产载荷未携带独立计算样式，只导出真实绘制TLR可观测字段"
        val input = layout.layoutInput
        val span = input.text.spanStyles.filter { it.start == 0 && it.end == input.text.length }
            .fold(input.style.toSpanStyle()) { value, range -> value.merge(range.item) }
        return style(null, span, input.style.fontSize.cssPx(), null, writingMode)
    }

    fun line(line: ReaderLine, painted: ReaderPagePaint): CaptureJson {
        val block = line.block()
        // 浮动行已由浮动盒定位，文字区间仍保留原段落投影。
        val observed = block?.style?.let { if (it.css.float == CssFloat.None) it else Style(it.css) }
        // 整行只含链接时也保留段落的继承色，子区间的前景色单独采集。
        val input = painted.layoutFor(line.textLayout).layoutInput
        val color = observed?.css?.baseColor(painted) ?: segments(line, painted).map { it.third.color }.distinct().singleOrNull()
        val base = input.style.toSpanStyle().let { if (color == null) it else it.copy(color = color) }
        return style(observed, base, input.style.fontSize.cssPx(), line.baseFontFamilies?.map(::groupName),
            line.writingMode.name.replaceFirstChar(Char::lowercaseChar))
    }

    // 独立诊断保留排版输入，避免旧布局对照把新增字段视作样式变化。
    fun typography(line: ReaderLine): CaptureJson {
        val input = line.textLayout.layoutInput
        return mapOf(
            "wordCenters" to wordCenters(line),
            "fontStretch" to line.block()?.style?.css?.fontStretch,
            "fontFeatureSettings" to input.style.fontFeatureSettings,
            "featureSpans" to input.text.spanStyles.mapNotNull { range ->
                val settings = range.item.fontFeatureSettings ?: return@mapNotNull null
                val start = maxOf(range.start, line.layoutStart)
                val end = minOf(range.end, line.layoutEnd)
                if (start >= end) null else mapOf(
                    "layoutRange" to listOf(start - line.layoutStart, end - line.layoutStart),
                    "fontFeatureSettings" to settings,
                )
            },
        )
    }

    // 记录横排拉丁词首尾字形框中心的局部坐标，排除整行对齐与词间空格的影响。
    private fun wordCenters(line: ReaderLine): List<CaptureJson> {
        if (line.writingMode != CssWritingMode.HorizontalTb) return emptyList()
        val layout = line.textLayout
        val text = layout.layoutInput.text.text.substring(line.layoutStart, line.layoutEnd)
        return latinWord.findAll(text).map { word ->
            val start = word.range.first
            val end = word.range.last
            mapOf(
                "layoutRange" to listOf(start, end + 1),
                "firstX" to layout.getBoundingBox(line.layoutStart + start).center.x,
                "lastX" to layout.getBoundingBox(line.layoutStart + end).center.x,
            )
        }.toList()
    }

    private fun CssStyle.baseColor(painted: ReaderPagePaint): Color {
        val base = color?.let { Color(it.toInt()) } ?: painted.palette.text
        return if (visibility == CssVisibility.Visible) base else base.copy(alpha = 0f)
    }

    private fun ReaderLine.block(): Block? {
        val blocks = sourceRuns.mapNotNull { sources[it.domPath]?.block }
        return blocks.ifEmpty { sourceMarkers.mapNotNull { sources[it.domPath]?.block } }.distinct().singleOrNull()
    }

    private fun ReaderLine.runStyle(start: Int, end: Int, block: Block?): Style? {
        sourceRuns.firstOrNull { it.layoutStart <= start && it.layoutEnd > start }
            ?.let { return sources[it.domPath]?.style }
        sourceMarkers.firstOrNull { it.layoutOffset == start && it.kind != ReaderSourceMarkerKind.HardBreak }
            ?.let { return sources[it.domPath]?.style }
        // 生成文字没有原文路径，只接受与宿主边界和实际显示串同时匹配的伪元素。
        val text = textLayout.layoutInput.text.text
        val pseudo = block?.node?.children?.filterIsInstance<StyledElement>()?.singleOrNull {
            val content = (it.children.singleOrNull() as? StyledText)?.text ?: return@singleOrNull false
            val offset = when (it.source) {
                StyledElementSource.Before -> 0
                StyledElementSource.After -> text.length - content.length
                else -> return@singleOrNull false
            }
            start >= offset && end <= offset + content.length && text.startsWith(content, offset)
        }
        return pseudo?.let { Style(it.style) }
    }

    fun runFields(line: ReaderLine, painted: ReaderPagePaint, offset: (Int) -> Int, layoutText: String?): CaptureJson {
        val native = runs(line, painted, null)
        // 冻结端重分列时只传入块文字和样式，原生区间仍供核查。
        if (line.verticalFragment?.recolumned == true) return mapOf("runs" to emptyList<CaptureJson>(), "layoutRuns" to native)
        val project = layoutText != null || line.sourceMarkers.any { it.kind == ReaderSourceMarkerKind.Image } ||
            line.sourceRuns.any { run -> sources[run.domPath]?.style?.let { it.runDirection != it.css.direction } == true }
        val displayed = if (project) runs(line, painted, offset) else native
        return buildMap {
            put("runs", displayed)
            if (layoutText != null || displayed != native) put("layoutRuns", native)
            if (layoutText != null) put("layoutText", layoutText)
        }
    }

    private fun runs(line: ReaderLine, painted: ReaderPagePaint, offset: ((Int) -> Int)?): List<CaptureJson> {
        val result = mutableListOf<CaptureJson>()
        val block = line.block()
        val baseSize = painted.layoutFor(line.textLayout).layoutInput.style.fontSize.cssPx()
        var previousSource: Style? = null
        for ((start, end, span) in segments(line, painted)) {
            val from = offset?.invoke(start) ?: (start - line.layoutStart)
            val to = offset?.invoke(end) ?: (end - line.layoutStart)
            if (from == to) continue
            val source = line.runStyle(start, end, block)
            // 行保留作者声明，区间读取排版选中的单族，未投影时仍保留原请求。
            val families = span.fontFamily?.let(resolutionFor)?.declared ?: source?.css?.fontFamilies
            val shift = span.baselineShift?.multiplier
            val baseline = if (shift == null || shift == 0f) 0f else null.also {
                unsupported += "runs.baselineShift：TLR仅保留相对ascent的倍率，缺少实际glyph-run基线；倍率保留于layoutSpans"
            }
            val measured = style(source, span, baseSize, families, line.writingMode.name.replaceFirstChar(Char::lowercaseChar))
            val effective = if (offset == null || source == null) measured else line.displayStyle(start, source, measured, baseSize)
            val record = mapOf("displayRange" to listOf(from, to), "style" to effective, "baselineShift" to baseline)
            val previous = result.lastOrNull()
            // 竖排重分列后不再携带原注音。相同样式只按当前列实际保留的注音基文划界。
            val boundary = if (line.verticalGlyphs.isEmpty()) previousSource !== source
                else line.verticalRubies.any { it.baseStart == start || it.baseEnd == start }
            if (previous != null && !boundary && previous["style"] == record["style"] &&
                previous["baselineShift"] == baseline &&
                (previous["displayRange"] as List<*>)[1] == from
            ) {
                result[result.lastIndex] = previous + ("displayRange" to listOf(
                    (previous["displayRange"] as List<*>)[0], to))
            } else result += record
            previousSource = source
        }
        return result
    }

    private fun ReaderLine.displayStyle(start: Int, source: Style, measured: CaptureJson, baseSize: Float?): CaptureJson {
        // 图片替换掉原行内区间，冻结端按宿主的有效字号记录占位符。上标本身仍使用原测量字号。
        if (baseSize != null && sourceMarkers.any { it.layoutOffset == start && it.kind == ReaderSourceMarkerKind.Image }) {
            val size = if (baseSize == source.css.fontSize) source.css.computedSize() else baseSize
            return measured + ("usedFontSize" to size)
        }
        if (source.runDirection == source.css.direction) return measured
        return measured + ("direction" to source.runDirection.name.lowercase())
    }

    /** 原生跨度保留叠加顺序；手动两端对齐、word-spacing 和绘制 palette 的覆盖不丢失。 */
    fun layoutSpans(line: ReaderLine, painted: TextLayoutResult): List<CaptureJson> =
        painted.layoutInput.text.spanStyles.mapNotNull { range ->
            val start = maxOf(range.start, line.layoutStart)
            val end = minOf(range.end, line.layoutEnd)
            if (start >= end) null else mapOf("displayRange" to listOf(start - line.layoutStart, end - line.layoutStart),
                "style" to rawSpan(range.item, painted.layoutInput.style.fontSize.cssPx()))
        }

    private fun ReaderLine.paintColors(painted: ReaderPagePaint) = buildList {
        // 竖排按字形绘制。只把绘制颜色映射回段落的 UTF-16 区间，保留原字号、字距和装饰。
        for (glyph in verticalGlyphs) {
            val start = glyph.layoutStart
            if (start == glyph.layoutEnd) continue
            val input = painted.layoutFor(glyph.layout).layoutInput
            if (input.style.color.isSpecified) {
                add(AnnotatedString.Range(SpanStyle(color = input.style.color), start, glyph.layoutEnd))
            }
            for (span in input.text.spanStyles) {
                if (span.item.color.isSpecified) {
                    add(AnnotatedString.Range(SpanStyle(color = span.item.color), start + span.start, start + span.end))
                }
            }
        }
        // 对象占位符没有文字笔画，使用宿主段落的颜色，保留相邻链接的独立字色。
        for (marker in sourceMarkers) {
            if (marker.kind == ReaderSourceMarkerKind.HardBreak) continue
            val color = sources[marker.domPath]?.block?.style?.css?.baseColor(painted) ?: continue
            add(AnnotatedString.Range(SpanStyle(color = color), marker.layoutOffset, marker.layoutOffset + 1))
        }
    }

    private fun segments(line: ReaderLine, painted: ReaderPagePaint): List<Triple<Int, Int, SpanStyle>> {
        val layout = painted.layoutFor(line.textLayout)
        val spans = layout.layoutInput.text.spanStyles + line.paintColors(painted)
        // 与 displayText 的 UTF-16 终点一致，原始换行跨度仍由 layoutSpans 记录。
        val text = layout.layoutInput.text.text
        val endOffset = if (line.layoutEnd > line.layoutStart && text[line.layoutEnd - 1] == '\n')
            line.layoutEnd - 1 else line.layoutEnd
        val boundaries = (listOf(line.layoutStart, endOffset) + spans.flatMap { listOf(it.start, it.end) } +
            line.sourceRuns.flatMap { listOf(it.layoutStart, it.layoutEnd) })
            .filter { it in line.layoutStart..endOffset }.distinct().sorted()
        return boundaries.zipWithNext().map { (start, end) ->
            val effective = spans.filter { it.start <= start && it.end >= end }
                .fold(layout.layoutInput.style.toSpanStyle()) { value, range -> value.merge(range.item) }
            Triple(start, end, effective)
        }
    }

    private fun groupName(name: String) = embedded[name.lowercase()]?.family ?: name

    private fun CssStyle.computedSize(): Number =
        relativeFontSizePx?.takeIf { it.toFloat() == fontSize } ?: fontSize

    private fun CssStyle.computedHeight(): Number? {
        val factor = unitlessLineHeight ?: return lineHeight
        // 后续布局若覆盖了字号或行高，仍导出真实覆盖值。
        if (lineHeight != factor.toFloat() * fontSize) return lineHeight
        val size = relativeFontSizePx?.takeIf { it.toFloat() == fontSize } ?: fontSize.toString().toDouble()
        return factor * size
    }

    private fun Style.margins(): List<Number?> {
        val edges = margin ?: css.margin.edges("margin")
        val scaled = css.scaledVerticalMargins ?: return edges
        return listOf(edges[0], scaled.first ?: edges[1], edges[2], scaled.second ?: edges[3])
    }

    private fun style(source: Style?, span: SpanStyle, baseSize: Float?, families: List<String>?, writingMode: String): CaptureJson {
        val css = source?.css
        val size = span.fontSize.usedSize(baseSize)
        val computedSize = css?.computedSize()
        val weight = span.fontWeight?.weight
        val fontStyle = span.fontStyle
        val plan = span.fontFamily?.let(resolutionFor)?.variants?.singleOrNull {
            it.weight == weight && it.style == fontStyle
        }
        val primary = plan?.requested?.firstOrNull()
        val face = primary?.let { embedded[it.lowercase()] }?.faces?.singleOrNull {
            it.key.weight.weight == weight && it.key.style == fontStyle
        }
        val declared = if (face != null && families?.singleOrNull().equals(primary, ignoreCase = true))
            listOf(face.alias) else families
        if (css == null) unsupported += "style：部分行或生成文本缺少唯一的正式样式节点，CSS字段为空"
        if (plan == null) unsupported += "style.fontFamily/fontFallback：未取得该请求变体的真实lease记录"
        if (!span.color.isSpecified) unsupported += "style.colorArgb：TLR无统一基础颜色，不能用首个子跨度冒充"
        return mapOf(
            "fontFamilies" to declared, "fontSize" to computedSize,
            "usedFontSize" to if (css != null && size == css.fontSize) computedSize else size,
            "fontWeight" to weight, "fontStyle" to fontStyle?.toString()?.lowercase(),
            // 别名只标识请求资源，解码结果和原始请求链独立记录，不推断实际供字字体。
            "fontFamily" to (face?.data ?: primary), "fontFallback" to plan?.requested?.drop(1),
            "lineHeight" to css?.computedHeight(), "direction" to css?.direction?.name?.lowercase(),
            "writingMode" to writingMode, "textAlign" to css?.textAlign?.name?.lowercase(),
            "textJustify" to css?.textJustify?.name?.replaceFirstChar(Char::lowercaseChar),
            "textIndent" to css?.textIndentLength?.pixels("textIndent"),
            "whiteSpace" to css?.whiteSpace?.let { if (it == CssWhiteSpace.NoWrap) "nowrap" else it.name.replaceFirstChar(Char::lowercaseChar) },
            "letterSpacing" to (css?.letterSpacing ?: span.letterSpacing.cssPx()), "wordSpacing" to css?.wordSpacing,
            "margin" to source?.margins(), "padding" to css?.padding?.edges("padding"),
            "colorArgb" to span.color.takeIf { it.isSpecified }?.toArgb()?.toUInt()?.toLong(),
            "backgroundArgb" to css?.let { (it.backgroundColor ?: 0u).toLong() },
            "textDecoration" to css?.textDecorationLines?.let { lines ->
                lines.joinToString(" ") { it.name.replaceFirstChar(Char::lowercaseChar) }.ifEmpty { "none" }
            },
        )
    }

    private fun CssInsets.edges(field: String): List<Float?> {
        return listOf(left, top, right, bottom).map { it.pixels(field) }
    }

    private fun CssLength.pixels(field: String): Float? = if (unit == CssLengthUnit.Px && calculation == null) value else null.also {
        unsupported += "style.$field：百分比或calc的真实包含块尺寸未由生产行携带，不能按视口代算"
    }

    companion object {
        private val objectDisplays = setOf(CssDisplay.TableCell, CssDisplay.InlineBlock)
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
