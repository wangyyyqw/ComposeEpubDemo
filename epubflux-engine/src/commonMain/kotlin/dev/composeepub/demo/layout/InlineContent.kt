package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssObjectFit
import dev.composeepub.demo.css.CssObjectPosition
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssRubyAlign
import dev.composeepub.demo.css.CssRubyPosition
import dev.composeepub.demo.css.CssTextCombineUpright
import dev.composeepub.demo.css.CssTextOrientation
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.overlaid
import dev.composeepub.demo.css.firstLine
import dev.composeepub.demo.css.superscriptShift
import kotlin.jvm.JvmOverloads

internal const val INLINE_INSET = "inline-inset"

/** 只在行内构流期间保留祖先。每层相对父级计算一次偏移，文字和替换盒共享累计值。 */
internal class InlineScope(
    private val node: StyledElement,
    private val parent: InlineScope?,
    private val paragraph: CssStyle,
    layout: ParagraphLayout,
    inherited: InlineDecoration? = if (parent == null) layout.decorations(paragraph) else parent.decorations,
) {
    private val parentStyle get() = parent?.node?.style ?: paragraph
    val bidi: InlineBidiScope? = if (paragraph.writingMode == CssWritingMode.HorizontalTb &&
        node.style.display == CssDisplay.Inline && node.style.components.text.bidiEmbed
    ) InlineBidiScope(parent?.bidi, node.style.direction) else parent?.bidi
    val authored: CssStyle? = if (node.createsAuthoredInlineRun()) node.style else parent?.authored
    private val localShift = node.style.run { verticalAlignShift(parentStyle.fontSize, lineHeight ?: fontSize) }
    private val baselineOffset: Float = (parent?.baselineOffset ?: 0f) + localShift
    val decorations = layout.decorations(node.style, inherited, baselineOffset)
    val background: InlineBackgroundStyle? = when {
        paragraph.writingMode != CssWritingMode.HorizontalTb || node.style.display != CssDisplay.Inline -> null
        node.style.hasInlineBackgroundBox(paragraph, decorations?.style, parent?.background) ->
            InlineBackgroundStyle(node.style, layout.backgroundFont(node.style), baselineOffset, parent?.background)
        else -> parent?.background
    }
    val textStyle: CssStyle = if (localShift == 0f && baselineOffset == 0f) node.style else
        node.style.copy(verticalAlignOffset = CssLength(-baselineOffset))

    /** 替换盒以直接父元素的基线定位，普通链接等无位移包装不重复计入上标偏移。 */
    fun objectAlignment(imageHeight: Float? = null, span: (CssStyle) -> SpanStyle): InlineImageAlignment {
        val css = node.style
        val align = if (css.verticalAlignOffset != null) CssVerticalAlign.Baseline else css.verticalAlign
        // 多看上标图若再贴行框顶部，会悬到上一行。以正文一字高为顶沿，保留外层文字位移。
        val sup = parent?.parent
        if (align == CssVerticalAlign.Top && imageHeight != null && paragraph.writingMode == CssWritingMode.HorizontalTb &&
            sup?.node?.tag == "sup" && parent.node.tag == "a" &&
            "duokan-footnote" in parent.node.attributes["class"].orEmpty().split(' ', '\t', '\n', '\r')
        ) {
            val outer = sup.parent?.wrapper(span)
            return InlineImageAlignment(CssVerticalAlign.Baseline, imageHeight - noteFontSize() + (outer?.offset ?: 0f), outer)
        }
        val shift = if (align == CssVerticalAlign.Middle) {
            -parentStyle.fontSize * (parentStyle.fontSizeAdjust ?: .5f) / 2f
        } else localShift
        val wrapper = if (paragraph.writingMode == CssWritingMode.HorizontalTb) parent?.wrapper(span) else null
        return InlineImageAlignment(align, shift + (wrapper?.offset ?: 0f), wrapper)
    }

    private fun wrapper(span: (CssStyle) -> SpanStyle): InlineWrapper? {
        val outer = parent?.wrapper(span)
        val css = node.style
        if (localShift == 0f && css.sameLineFont(parentStyle)) return outer
        val font = span(css).copy(baselineShift = null)
        return InlineWrapper(font, css.lineHeight, baselineOffset, outer)
    }

    /** 注号只跳过直接包裹图片的链接和上标，保留外层正文的实际阅读字号。 */
    fun noteFontSize(): Float {
        var wrapper = parent
        if (wrapper?.node?.tag == "a") wrapper = wrapper.parent
        if (wrapper?.node?.tag == "sup") wrapper = wrapper.parent
        return wrapper?.node?.style?.fontSize ?: paragraph.fontSize
    }
}

internal class InlineWrapper(
    val font: SpanStyle, val lineHeight: Float?, val offset: Float, val outer: InlineWrapper?,
)

internal data class InlineImage(
    val layoutOffset: Int,
    val anchorOffset: Int,
    val domPath: List<Int>?,
    val image: ResolvedImage,
    val alignment: InlineImageAlignment,
    val margins: InlineImageMargins = InlineImageMargins(),
) {
    val outerWidth: Float get() = (image.size.width + margins.left + margins.right).coerceAtLeast(0f)
    val outerHeight: Float get() = (image.size.height + margins.top + margins.bottom).coerceAtLeast(0f)
}

internal class InlineImageFrame(val style: CssStyle, val box: ReaderBackgroundBox)

/** 从图片内容框到占位外沿的距离。只有作者图框参与装饰，注号留白仍只参与排版。 */
internal data class InlineImageMargins(
    val top: Float = 0f,
    val right: Float = 0f,
    val bottom: Float = 0f,
    val left: Float = 0f,
    val frame: InlineImageFrame? = null,
)

internal fun CssStyle.inlineImageMargins(width: Float): InlineImageMargins {
    if (writingMode != CssWritingMode.HorizontalTb) return InlineImageMargins()
    val background = readerBackgroundBox(width)
    val box = background ?: ReaderBackgroundBox(border, padding, backgroundClip, null, containingWidth = width)
    val edge = box.outerForImage(Rect.Zero)
    val decorated = edge != Rect.Zero || backgroundColor != null || background != null || borderImage != null
    return InlineImageMargins(
        margin.top.resolve(width) - edge.top, margin.right.resolve(width) + edge.right,
        margin.bottom.resolve(width) + edge.bottom, margin.left.resolve(width) - edge.left,
        if (decorated) InlineImageFrame(this, box) else null,
    )
}

internal data class InlineImageAlignment(
    val align: CssVerticalAlign = CssVerticalAlign.Baseline,
    val shift: Float = 0f,
    val wrapper: InlineWrapper? = null,
) {
    fun ascent(height: Float): Float = (if (align == CssVerticalAlign.Middle) height / 2f else height) - shift
}

internal data class ResolvedImage(
    val path: String?,
    val bitmap: ImageBitmap?,
    val size: Size,
    val objectFit: CssObjectFit = CssObjectFit.Fill,
    val objectPosition: CssObjectPosition = CssObjectPosition(),
    val intrinsicSize: Size? = null,
    val icon: SvgPathIcon? = null,
    val roundedBox: ReaderBackgroundBox? = null,
)

internal data class InlineStyle(
    val span: SpanStyle,
    val lineHeight: Float? = null,
    val trimTextEdges: Boolean = true,
    val isImage: Boolean = false,
    val paint: ReaderPaintStyle? = null,
    val textOrientation: CssTextOrientation = CssTextOrientation.Mixed,
    val textCombineUpright: CssTextCombineUpright = CssTextCombineUpright.None,
    val emphasis: ReaderTextEmphasis? = null,
    val wordSpacing: Float = 0f,
    val autospace: Boolean = false,
    val autospaceSpacing: Float = 0f,
    val hasAuthoredProseSpacing: Boolean = false,
    val computedFontSize: Float? = null,
    /** 每个真实字符所属的 CSS；供标点挤压与字体几何比较，切片时保留。 */
    val spacingCss: CssStyle? = null,
    /** 该 run 是否由真实作者行内元素发起；首字伪元素不能覆盖它。 */
    val isAuthoredRun: Boolean = false,
    val backgroundBoxStyle: InlineBackgroundStyle? = null,
    val decorations: InlineDecoration? = null,
    val baselineOffset: Float = 0f,
)

internal data class RubyStyle(
    val inline: InlineStyle,
    val position: CssRubyPosition,
    val align: CssRubyAlign,
    val direction: CssDirection,
)

internal data class InlineRuby(val start: Int, val end: Int, val text: String, val style: RubyStyle)

internal data class InlineParagraph(
    val text: AnnotatedString,
    val firstOffset: Int,
    val sourceText: String,
    val sourceRuns: List<ReaderSourceRun>,
    val sourceMarkers: List<ReaderSourceMarker>,
    val images: List<InlineImage>,
    val styles: List<AnnotatedString.Range<InlineStyle>>,
    val rubies: List<InlineRuby> = emptyList(),
    val boxes: List<InlineBox> = emptyList(),
    val hasAuthoredInlineRuns: Boolean = false,
    val layoutMap: Utf16TextMap? = null,
    val proseLineFillOwner: ProseLineFillOwner? = null,
    /** 冻结竖排块的原背景来源；独立于已合成的文字绘制底色。 */
    val rootDecorationPaint: ReaderPaintStyle? = null,
    /** 仅原始块首段携带，绕排续片不再套用。 */
    val firstLineStyle: CssStyle? = null,
    val hasInlineGradient: Boolean = false,
    val isHeading: Boolean = false,
    val bidiRuns: List<InlineBidiRun> = emptyList(),
    val hasBidiControls: Boolean = false,
)

/** 按布局字符区间切片；首字下沉等二次排版需要保留绝对原文偏移与全部注记。 */
internal fun InlineParagraph.slice(start: Int, end: Int): InlineParagraph {
    if (start == 0 && end == text.length) return this
    val textEnd = end.coerceIn(start, text.length)
    val builder = AnnotatedString.Builder()
    for (range in text.spanStyles) {
        val from = maxOf(range.start, start)
        val until = minOf(range.end, textEnd)
        if (from < until) builder.addStyle(range.item, from - start, until - start)
    }
    for (range in text.getStringAnnotations(0, text.length)) {
        val from = maxOf(range.start, start)
        val until = minOf(range.end, textEnd)
        if (from < until) builder.addStringAnnotation(range.tag, range.item, from - start, until - start)
    }
    builder.append(text.text.substring(start, textEnd))
    val sourceStart = sourceBoundaryAt(start) - firstOffset
    val sourceEnd = sourceBoundaryAt(textEnd) - firstOffset
    return InlineParagraph(
        builder.toAnnotatedString(),
        firstOffset + sourceStart,
        sourceText.substring(sourceStart, sourceEnd),
        sourceRuns.mapNotNull { it.intersectLayout(start, textEnd, start) },
        sourceMarkers.mapNotNull { marker ->
            if (marker.layoutOffset !in start until textEnd) null
            else marker.copy(layoutOffset = marker.layoutOffset - start)
        },
        images.mapNotNull { image ->
            if (image.layoutOffset !in start until textEnd) null
            else image.copy(layoutOffset = image.layoutOffset - start)
        },
        styles.mapNotNull { range ->
            val from = maxOf(range.start, start)
            val until = minOf(range.end, textEnd)
            if (from < until) AnnotatedString.Range(range.item, from - start, until - start) else null
        },
        rubies.mapNotNull { ruby ->
            val from = maxOf(ruby.start, start)
            val until = minOf(ruby.end, textEnd)
            if (from < until) ruby.copy(start = from - start, end = until - start) else null
        },
        boxes.filter { it.layoutOffset in start until textEnd }.map { it.copy(layoutOffset = it.layoutOffset - start) },
        hasAuthoredInlineRuns,
        layoutMap?.window(start, textEnd),
        proseLineFillOwner,
        rootDecorationPaint,
        hasInlineGradient = hasInlineGradient,
        isHeading = isHeading,
        bidiRuns = bidiRuns.mapNotNull { it.slice(start, textEnd) },
        hasBidiControls = hasBidiControls,
    )
}

/** 布局对象和生成内容不消耗来源码元；切片必须按真实来源区间求边界。 */
internal fun InlineParagraph.sourceBoundaryAt(layoutOffset: Int): Int {
    var offset = firstOffset
    for (run in sourceRuns) if (run.layoutStart < layoutOffset) {
        offset = maxOf(offset, run.firstOffset + run.sourceBoundary(minOf(layoutOffset, run.layoutEnd)))
    }
    for (marker in sourceMarkers) if (marker.layoutOffset < layoutOffset) offset = maxOf(offset, marker.endOffset)
    return offset.coerceIn(firstOffset, firstOffset + sourceText.length)
}

/** 固定聚合器先建 mark，最终解析器仅保留有本地显式计算属性的区间。 */
internal fun StyledElement.createsAuthoredInlineRun(): Boolean = style.hasLocalDeclarations &&
    (style.display == CssDisplay.InlineBlock || attributes.isNotEmpty() || tag in authoredStyleMarkTags)

private val authoredStyleMarkTags = setOf("b", "strong", "em", "i", "u", "s", "strike", "del", "ins", "code",
    "sub", "sup", "small", "big", "mark", "font", "cite", "q", "span", "ruby")

internal class InlineContent @JvmOverloads constructor(private val firstOffset: Int,
    private val atomicSources: Boolean = false,
    private val precedingSource: Boolean = false,
    private val leadingSourceSpace: Boolean = false,
    private val rubyText: RubyTextBuffer = RubyTextBuffer(),
) {
    private val text = StringBuilder()
    private var previousLayoutStyle: InlineStyle? = null
    private var previousSourceCharacter = false
    private var wordBreakAt = -1
    private val spacingExtras = mutableMapOf<Int, Float>()
    private var textInsets: MutableMap<Int, Float>? = null
    private val sourceText = StringBuilder()
    private val spans = mutableListOf<AnnotatedString.Range<InlineStyle>>()
    private val sourceRuns = mutableListOf<SourceRun>()
    private var authoredInlineRuns = false
    private var hasInlineGradient = false
    private val sourceMarkers = mutableListOf<ReaderSourceMarker>()
    private val images = mutableListOf<InlineImage>()
    val sourceOffset get() = firstOffset + sourceText.length
    val hasPrecedingSource get() = sourceText.isNotEmpty() || precedingSource
    val allowsLeadingSourceSpace get() = if (sourceText.isEmpty()) leadingSourceSpace else
        sourceText.last() != '\n' && (sourceText.last() != ' ' || inlineBoxBoundary)
    private val boxes = mutableListOf<InlineBox>()
    private var hasSourceText = false
    private var pendingSpace: PendingSpace? = null
    private var inlineBoxBoundary = false
    private var currentStyle: InlineStyle? = null
    private var spanStart = 0
    private val paintSpans = mutableListOf<AnnotatedString.Range<ReaderPaintStyle>>()
    private var currentPaint: ReaderPaintStyle? = null
    private var paintStart = 0
    private val rubies = mutableListOf<InlineRuby>()
    private val rubyStack = mutableListOf<RubyCapture>()
    private var paragraphAutospace: ParagraphAutospace? = null
    private var verticalParagraph = false
    private var authoredStyle: CssStyle? = null
    var bidi: InlineBidiScope? = null
    private var bidiRuns: MutableList<InlineBidiRun>? = null

    val isEmpty: Boolean get() = text.isEmpty()

    fun setParagraphStyle(style: CssStyle, width: Float) {
        paragraphAutospace = ParagraphAutospace(style, width)
        verticalParagraph = style.writingMode != CssWritingMode.HorizontalTb
    }

    fun openInlineMark() = emitSpace()

    fun openTextInset(): Int {
        emitSpace()
        return text.length
    }

    // 按元素的真实起止位置累加，不随内层样式、字体回退或换行重复占宽。
    fun closeTextInset(start: Int, before: Float, after: Float) {
        if (text.length <= start) return
        val widths = textInsets ?: mutableMapOf<Int, Float>().also { textInsets = it }
        if (before > 0f) widths[start] = (widths[start] ?: 0f) + before
        if (after > 0f) widths[text.lastIndex] = (widths[text.lastIndex] ?: 0f) + after
    }

    /** 盒内尾空白不流向盒外；盒后空白拥有独立的原文与 DOM 来源。 */
    fun endInlineBox() {
        pendingSpace = null
        inlineBoxBoundary = true
    }

    fun openRuby() {
        // 不提前输出空格，继续让 ruby 内外空白合并；起点越过最终可能输出的前导空格。
        rubyStack += RubyCapture(text.length + if (pendingSpace != null) 1 else 0)
    }

    fun captureRubyText(raw: String, style: RubyStyle) {
        val value = raw.trim().takeIf { it.isNotEmpty() } ?: return
        if (rubyText.parts.isEmpty()) rubyText.style = style
        rubyText.parts += value
    }

    fun closeRuby() {
        val capture = rubyStack.removeAt(rubyStack.lastIndex)
        val style = rubyText.style
        val annotation = rubyText.parts.joinToString(" ")
        rubyText.parts.clear()
        rubyText.style = null
        if (style == null) return
        // 每次收口按自身基文范围消费共享缓冲；内外层依次保留真实注音。
        if (text.length > capture.start) {
            rubies += InlineRuby(capture.start, text.length, annotation, style)
        }
    }

    inline fun addText(node: StyledText, css: CssStyle, path: List<Int>?, scope: InlineScope?, span: (CssStyle) -> InlineStyle) {
        val base = scope?.textStyle ?: css
        val pieces = node.pieces
        if (pieces == null || path == null) {
            addText(node.text, span(base), css, path, scope)
            return
        }
        val previous = authoredStyle
        authoredStyle = scope?.authored
        for (piece in pieces) {
            val adjusted = piece.overlay?.let { base.overlaid(it) } ?: base
            addText(node.text, span(adjusted).scoped(css, scope), css.whiteSpace, path, piece.range)
        }
        authoredStyle = previous
    }

    fun addText(raw: String, style: InlineStyle, css: CssStyle, path: List<Int>?, scope: InlineScope? = null) {
        val previous = authoredStyle
        authoredStyle = scope?.authored
        addText(raw, style.scoped(css, scope), css.whiteSpace, path)
        authoredStyle = previous
    }

    private fun InlineStyle.scoped(css: CssStyle, scope: InlineScope?): InlineStyle {
        // 水平装饰继续传播祖先，竖排逐字消费当前文字自身的装饰。
        val spacing = if (!verticalParagraph) spacingCss else
            spacingCss?.copy(textDecorationLines = css.textDecorationLines, textDecorationColor = css.textDecorationColor)
        val decoration = scope?.background
        val painted = if (decoration == null) span else span.copy(background = androidx.compose.ui.graphics.Color.Unspecified)
        return copy(span = painted, isAuthoredRun = scope?.authored != null, spacingCss = spacing, backgroundBoxStyle = decoration)
    }

    fun addText(raw: String, style: InlineStyle, whiteSpace: CssWhiteSpace, path: List<Int>?, range: IntRange? = null) {
        if (raw.isNotEmpty() && style.isAuthoredRun) authoredInlineRuns = true
        val preserve = whiteSpace == CssWhiteSpace.Pre || whiteSpace == CssWhiteSpace.PreWrap
        var start = range?.first ?: 0
        val limit = range?.let { it.last + 1 } ?: raw.length
        // 等到后续文字出现才插入排版断点。空标签、段尾和折叠空白不产生原文或额外的行。
        if (wordBreakAt == text.length && start < limit && !raw[start].isWhitespace() && pendingSpace == null) {
            append('\u200B', style, null, 0, 0)
        }
        while (start < limit) {
            val c = raw[start]
            val end = if (c == '\r' && raw.getOrNull(start + 1) == '\n') start + 2 else start + 1
            val ch = if (c == '\r' || c == '\u000C') '\n' else c
            when {
                ch == '\n' && (preserve || whiteSpace == CssWhiteSpace.PreLine) -> {
                    emitSpace()
                    // 冻结解析器在当前文本块为空时丢弃原文中保留的换行。
                    if (text.isNotEmpty()) marker('\n', style, path, start, end)
                }
                !preserve && (ch == ' ' || ch == '\t' || ch == '\n') -> {
                    queueSpace(style, path, start, end)
                }
                else -> {
                    emitSpace()
                    append(ch, style, path, start, end)
                }
            }
            start = end
        }
    }

    fun addWordBreak(whiteSpace: CssWhiteSpace) {
        if (whiteSpace == CssWhiteSpace.NoWrap || whiteSpace == CssWhiteSpace.Pre) return
        if (previousSourceCharacter && pendingSpace == null && !text.last().isWhitespace()) wordBreakAt = text.length
    }

    fun addBreak(style: InlineStyle, path: List<Int>?) {
        pendingSpace = null
        marker('\n', style, path)
    }

    fun addNoteImage(image: ResolvedImage, style: InlineStyle, path: List<Int>?, fontSize: Float) {
        val side = fontSize / 2f
        val shift = InlineImageAlignment(CssVerticalAlign.Baseline, superscriptShift(fontSize))
        // 居中留白计入方形占位，使非方形注号等比缩放且不改变基线。
        val size = image.size * (side / maxOf(image.size.width, image.size.height))
        val x = (side - size.width) / 2f
        val y = (side - size.height) / 2f
        addImage(image.copy(size = size), style, path, shift, InlineImageMargins(y, x, y, x))
    }

    // 浮图只在原文占位，布局串保留两侧各自折叠的空格。末尾图片随前一字归入该行。
    fun addFloatSource(path: List<Int>): Int {
        emitSpace()
        val anchor = sourceOffset
        sourceText.append('\uFFFC')
        sourceMarkers += ReaderSourceMarker(ReaderSourceMarkerKind.Image, text.lastIndex.coerceAtLeast(0),
            anchor, sourceOffset, path)
        inlineBoxBoundary = true
        previousSourceCharacter = false
        return anchor
    }

    fun addImage(
        image: ResolvedImage,
        style: InlineStyle,
        path: List<Int>?,
        alignment: InlineImageAlignment = InlineImageAlignment(),
        margins: InlineImageMargins = InlineImageMargins(),
    ) {
        emitSpace()
        images += InlineImage(text.length, sourceOffset, path, image, alignment, margins)
        // 图片是替换内容，链接的文字装饰不能穿过占位符和图片外边距。
        val span = when {
            // 图框已单独上色，原生占位符的底色会横穿边框。
            margins.frame != null -> style.span.copy(background = Color.Unspecified, textDecoration = TextDecoration.None)
            style.span.textDecoration != null -> style.span.copy(textDecoration = TextDecoration.None)
            else -> style.span
        }
        marker('\uFFFC', style.copy(span = span, isImage = true), path)
    }

    fun addBox(box: InlineBox, style: InlineStyle, sourceBoundary: Boolean = true) {
        if (sourceBoundary) emitSpace()
        val position = text.length
        boxes += box.copy(layoutOffset = position)
        val start = sourceOffset
        box.content?.paragraph?.let { paragraph ->
            sourceText.append(paragraph.sourceText)
            if (paragraph.sourceText.any { !it.isWhitespace() && it != '\uFFFC' }) hasSourceText = true
        }
        sourceMarkers += ReaderSourceMarker(ReaderSourceMarkerKind.InlineBox, position,
            start, sourceOffset, box.domPath)
        // 真实排版对象的占位仅存在于布局串；原文与 CFI 不增加任何虚构码元。
        append('\uFFFC', style.copy(isImage = true), null, 0, 0)
    }

    private fun addSpacing(
        builder: AnnotatedString.Builder, finishedSpans: List<AnnotatedString.Range<InlineStyle>>, autospaceAllowed: Boolean,
    ) {
        val extras = when {
            !autospaceAllowed && textInsets == null -> return
            !autospaceAllowed -> mutableMapOf()
            textInsets == null -> spacingExtras
            else -> spacingExtras.toMutableMap()
        }
        // 首尾可能落在同一字簇。只调整字距，保留布局串和原文之间的映射。
        val ends = textInsets?.let { widths ->
            val boundaries = justifyGraphemeBoundaries(text.toString()) {}
            val limits = mutableMapOf<Int, Int>()
            for ((index, extra) in widths) {
                val found = boundaries.binarySearch(index)
                val from = if (found < 0) -found - 2 else found
                val start = boundaries[from]
                limits[start] = boundaries[from + 1]
                extras[start] = (extras[start] ?: 0f) + extra
            }
            for ((start, end) in limits) builder.addStringAnnotation(INLINE_INSET, "", start, end)
            limits
        }
        for ((offset, extra) in extras) {
            val base = finishedSpans.lastOrNull { offset >= it.start && offset < it.end }?.item?.span ?: SpanStyle()
            val current = base.letterSpacing.takeIf { it.isSp }?.value ?: 0f
            builder.addStyle(base.copy(letterSpacing = (current + extra).sp), offset, ends?.get(offset) ?: (offset + 1))
        }
    }

    fun finish(preserveObjectSources: Boolean = false): InlineParagraph {
        closeSpan()
        closePaint()
        val autospaceAllowed = paragraphAutospace?.allowed != false
        val finishedSpans = if (autospaceAllowed) spans else spans.map {
            AnnotatedString.Range(it.item.copy(autospace = false, autospaceSpacing = 0f), it.start, it.end)
        }
        val builder = AnnotatedString.Builder(AnnotatedString(text.toString(), finishedSpans.map { AnnotatedString.Range(it.item.span, it.start, it.end) }))
        addSpacing(builder, finishedSpans, autospaceAllowed)
        for (range in paintSpans) builder.addReaderPaint(range.item, range.start, range.end)
        if (!verticalParagraph) builder.addCssDecorations(finishedSpans)
        for (range in finishedSpans) builder.addTextShadowLayers(range.item.spacingCss, range.start, range.end)
        val measuredText = builder.toAnnotatedString()
        if (hasSourceText || preserveObjectSources) return InlineParagraph(
            measuredText, firstOffset, sourceText.toString(), sourceRuns.map(SourceRun::freeze), sourceMarkers, images, finishedSpans, rubies.toList(), boxes.toList(), authoredInlineRuns,
            hasInlineGradient = hasInlineGradient, bidiRuns = bidiRuns.orEmpty(),
        )
        // 纯图或空白段落仍可排版。它们的对象位置锚定在同一个章内插入点。
        val markers = sourceMarkers.map { it.copy(firstOffset = firstOffset, endOffset = firstOffset) }
        return InlineParagraph(measuredText, firstOffset, "", emptyList(), markers,
            images.map { it.copy(anchorOffset = firstOffset) }, finishedSpans, rubies.toList(), boxes.map { it.withObjectSources(firstOffset) }, authoredInlineRuns,
            hasInlineGradient = hasInlineGradient, bidiRuns = bidiRuns.orEmpty())
    }

    private fun marker(ch: Char, style: InlineStyle, path: List<Int>?, start: Int? = null, end: Int? = null) {
        val kind = if (ch == '\n') ReaderSourceMarkerKind.HardBreak else ReaderSourceMarkerKind.Image
        val layoutOffset = text.length
        val offset = sourceOffset
        // 段首的 br 只提供一个空行。来自文本节点的换行按原文保留。
        val consumesSource = if (atomicSources && kind == ReaderSourceMarkerKind.HardBreak) hasPrecedingSource
            else kind == ReaderSourceMarkerKind.Image || start != null || sourceText.isNotEmpty()
        if (path != null && consumesSource) {
            sourceText.append(ch)
        }
        sourceMarkers += ReaderSourceMarker(kind, layoutOffset, offset, sourceOffset, path, start, end)
        append(ch, style, null, 0, 0)
    }

    private fun queueSpace(style: InlineStyle, path: List<Int>?, start: Int, end: Int) {
        if (isEmpty && !inlineBoxBoundary && !leadingSourceSpace || text.lastOrNull() == '\n') return
        val pending = pendingSpace ?: PendingSpace(style, bidi).also { pendingSpace = it }
        if (path == null) return
        val previous = pending.sources.lastOrNull()
        if (previous != null && previous.domPath === path && previous.domEnd == start) {
            pending.sources[pending.sources.lastIndex] = previous.copy(domEnd = end)
        } else {
            pending.sources += ReaderSourceAlias(text.length, path, start, end)
        }
    }

    private fun emitSpace() {
        val pending = pendingSpace ?: return
        pendingSpace = null
        // 内部排版去掉起点折叠空白，但宿主已有正文时仍保留其真实来源码元。
        if (atomicSources && text.isEmpty()) {
            if (leadingSourceSpace && pending.sources.isNotEmpty()) sourceText.append(' ')
            return
        }
        if (text.lastOrNull() == '\n' || text.lastOrNull() == ' ' && !inlineBoxBoundary) return
        val source = pending.sources.firstOrNull()
        // 延迟空白可能在作者 mark 关闭后才落盘，不能把排队时的空标记算作真实 run。
        append(' ', pending.style, source?.domPath, source?.domStart ?: 0, source?.domEnd ?: 0, pending.bidi)
        if (pending.sources.size > 1) sourceRuns.last().aliases += pending.sources.drop(1)
    }

    private fun append(ch: Char, style: InlineStyle, path: List<Int>?, start: Int, end: Int, scope: InlineBidiScope? = bidi) {
        authoredStyle?.let { paragraphAutospace?.include(it) }
        val layoutStyle = style.withWordSpacing(ch)
        val index = text.length
        val previous = previousLayoutStyle
        if (path != null && previousSourceCharacter && previous?.autospace == true &&
            autospaceBoundary(text[index - 1], ch) && rubyStack.isEmpty() && rubies.lastOrNull()?.end != index
        ) {
            val amount = previous.autospaceSpacing
            if (amount != 0f) spacingExtras[index - 1] = (spacingExtras[index - 1] ?: 0f) + amount
        }
        // 同一个不可变样式的连续字符沿用上次合并结果，词距变化会生成新样式。
        if (previous !== layoutStyle) changeStyle(layoutStyle, index)
        text.append(ch)
        if (scope != null && ch != '\n') recordBidi(scope, index)
        previousSourceCharacter = path != null
        inlineBoxBoundary = false
        if (path == null) return

        val previousRun = sourceRuns.lastOrNull()
        if (previousRun != null && previousRun.canExtend(path, index, start, end)) {
            previousRun.layoutEnd++
            previousRun.domEnd = end
        } else {
            sourceRuns += SourceRun(index, index + 1, sourceOffset, path, start, end)
        }
        sourceText.append(ch)
        if (!hasSourceText && !ch.isWhitespace()) hasSourceText = true
    }

    private fun recordBidi(scope: InlineBidiScope, offset: Int) {
        val runs = bidiRuns ?: mutableListOf<InlineBidiRun>().also { bidiRuns = it }
        val last = runs.lastOrNull()
        if (last != null && last.scope === scope && last.end == offset) last.end++
        else runs += InlineBidiRun(scope, offset, offset + 1)
    }

    private fun changeStyle(style: InlineStyle, index: Int) {
        if (!style.sameLayoutStyle(currentStyle, verticalParagraph)) {
            closeSpan()
            currentStyle = style
            spanStart = index
        }
        if (currentPaint != style.paint) {
            closePaint()
            currentPaint = style.paint
            paintStart = index
        }
        previousLayoutStyle = style
    }

    private fun closeSpan() {
        val style = currentStyle ?: return
        if ((style.span.brush as? ReaderTextGradient)?.scope != null) hasInlineGradient = true
        spans += AnnotatedString.Range(style, spanStart, text.length)
    }

    private fun closePaint() {
        val paint = currentPaint ?: return
        if (paintStart < text.length) paintSpans += AnnotatedString.Range(paint, paintStart, text.length)
    }
}

/** 纯图片／纯空白段落沿用零长度章锚点，内部几何与真实图片元素 CFI 保留。 */
private fun InlineBox.withObjectSources(offset: Int): InlineBox = copy(anchorOffset = offset,
    content = content?.let { content ->
        content.copy(paragraph = content.paragraph.copy(firstOffset = offset, sourceText = "", sourceRuns = emptyList(),
            sourceMarkers = content.paragraph.sourceMarkers.map { it.copy(firstOffset = offset, endOffset = offset) },
            images = content.paragraph.images.map { it.copy(anchorOffset = offset) },
            boxes = content.paragraph.boxes.map { it.withObjectSources(offset) }),
            lines = content.lines.map { measured ->
                measured.copy(sourceText = "", line = measured.line.copy(firstOffset = offset, endOffset = offset,
                    sourceRuns = emptyList(), sourceMarkers = measured.line.sourceMarkers.map {
                        it.copy(firstOffset = offset, endOffset = offset)
                    }), images = measured.images.map { it.withSource(anchorOffset = offset) },
                    boxes = measured.boxes.map { it.copy(box = it.box.withObjectSources(offset)) })
            })
    })

/** 同一块聚合器的暂存注音可跨正文片段；子块使用自己的缓冲，收口即消费。 */
internal class RubyTextBuffer {
    val parts = mutableListOf<String>()
    var style: RubyStyle? = null
}

private class RubyCapture(val start: Int)

// 专名线按每行的文字范围绘制，不把整段行内文字提升成不可断行的标签。
internal fun CssStyle.hasInlineBottomBorder(): Boolean =
    border.bottom.effectiveWidth > 0f && border.horizontal == 0f && border.top.effectiveWidth == 0f &&
        borderImage == null && border.bottom.color?.shr(24) != 0u

/** 正文底色按字体框绘制。表格的普通底色保留原生跨度，自绘装饰仍须先分离底色。 */
private fun CssStyle.hasInlineBackgroundBox(
    paragraph: CssStyle, decoration: CssStyle?, outer: InlineBackgroundStyle?,
): Boolean {
    if (backgroundLayers.isNotEmpty() || hasInlineBottomBorder()) return true
    if (backgroundColor == null || backgroundColor shr 24 == 0u) return false
    return outer != null || paragraph.display != CssDisplay.TableCell && paragraph.display != CssDisplay.TableCaption ||
        hasBorderRadius || padding != dev.composeepub.demo.css.CssInsets() || decoration?.needsCssDecoration() == true
}

private fun InlineStyle.sameLayoutStyle(other: InlineStyle?, vertical: Boolean): Boolean = other != null &&
    span == other.span && lineHeight == other.lineHeight && trimTextEdges == other.trimTextEdges && isImage == other.isImage &&
    textOrientation == other.textOrientation && textCombineUpright == other.textCombineUpright &&
    emphasis == other.emphasis && wordSpacing == other.wordSpacing && autospace == other.autospace &&
    autospaceSpacing == other.autospaceSpacing && hasAuthoredProseSpacing == other.hasAuthoredProseSpacing &&
    computedFontSize == other.computedFontSize &&
    isAuthoredRun == other.isAuthoredRun && backgroundBoxStyle === other.backgroundBoxStyle &&
    (vertical || decorations === other.decorations) &&
    sameSpacingLayoutStyle(spacingCss, other.spacingCss, vertical)

internal fun CssStyle.sameLineFont(other: CssStyle): Boolean = this === other ||
    fontSize == other.fontSize &&
    lineHeight == other.lineHeight && fontFamilies == other.fontFamilies &&
    fontWeight == other.fontWeight && italic == other.italic &&
    fontVariantCaps == other.fontVariantCaps && fontVariantLigatures == other.fontVariantLigatures &&
    fontKerning == other.fontKerning && fontFeatureSettings == other.fontFeatureSettings &&
    fontStretch == other.fontStretch && fontSizeAdjust == other.fontSizeAdjust

private fun sameSpacingLayoutStyle(first: CssStyle?, second: CssStyle?, vertical: Boolean): Boolean = when {
    first == null || second == null -> first == second
    first === second -> true
    else -> first.components.text.fill?.scope === second.components.text.fill?.scope &&
        first.firstLine === second.firstLine && first.textSpacingTrim == second.textSpacingTrim && first.direction == second.direction &&
        first.writingMode == second.writingMode && first.verticalAlign == second.verticalAlign &&
        first.verticalAlignOffset == second.verticalAlignOffset && first.sameLineFont(second) &&
        first.textOrientation == second.textOrientation && first.textCombineUpright == second.textCombineUpright &&
        (vertical || first.textDecorationStyle == second.textDecorationStyle &&
            first.components.decoration.thickness == second.components.decoration.thickness &&
            first.components.decoration.underlineOffset == second.components.decoration.underlineOffset) &&
        first.textDecorationLines == second.textDecorationLines && first.textDecorationColor == second.textDecorationColor
}

internal fun autospaceBoundary(left: Char, right: Char): Boolean =
    left.isAutospaceCjk() && right.isAutospaceLatin() || left.isAutospaceLatin() && right.isAutospaceCjk()

internal fun Char.isAutospaceCjk(): Boolean =
    code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0x3040..0x30FF || code in 0xAC00..0xD7AF

internal fun Char.isAutospaceLatin(): Boolean =
    code in 0x41..0x5A || code in 0x61..0x7A || code in 0x30..0x39 || code in 0xC0..0x24F

/** 只给可软断行的 Unicode Zs 空白加词距；折叠态空白先规范为 U+0020。 */
private fun Char.isWordSeparator(): Boolean = this == ' ' || this in WORD_SPACING_SEPARATORS

private val WORD_SPACING_SEPARATORS = setOf(
    '\u1680', '\u2000', '\u2001', '\u2002', '\u2003', '\u2004', '\u2005',
    '\u2006', '\u2008', '\u2009', '\u200A', '\u205F', '\u3000',
)

internal fun InlineStyle.withWordSpacing(ch: Char): InlineStyle {
    if (wordSpacing == 0f || !ch.isWordSeparator()) return this
    val current = span.letterSpacing.takeIf { it.isSp }?.value ?: 0f
    return copy(span = span.copy(letterSpacing = (current + wordSpacing).sp), wordSpacing = 0f)
}

private class PendingSpace(val style: InlineStyle, val bidi: InlineBidiScope?) {
    val sources = mutableListOf<ReaderSourceAlias>()
}

private class SourceRun(
    val layoutStart: Int,
    var layoutEnd: Int,
    val firstOffset: Int,
    val domPath: List<Int>,
    val domStart: Int,
    var domEnd: Int,
) {
    val aliases = mutableListOf<ReaderSourceAlias>()

    fun canExtend(path: List<Int>, index: Int, start: Int, end: Int): Boolean =
        domPath === path && domEnd == start && layoutEnd == index &&
            domEnd - domStart == layoutEnd - layoutStart && end - start == 1

    fun freeze(): ReaderSourceRun = ReaderSourceRun(
        layoutStart, layoutEnd, firstOffset, firstOffset + layoutEnd - layoutStart, domPath, domStart, domEnd, aliases.toList(),
    )
}
