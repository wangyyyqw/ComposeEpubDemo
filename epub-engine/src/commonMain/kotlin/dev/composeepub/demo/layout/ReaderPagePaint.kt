package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssTextDecorationLine

internal class ReaderDecorationOverrides(
    val background: (DrawScope.(ReaderBackground) -> Boolean)?,
    val border: (DrawScope.(ReaderBorder) -> Boolean)?,
    val outline: (DrawScope.(ReaderBackground) -> Boolean)?,
    val image: (DrawScope.(ReaderImage, Rect) -> Boolean)?,
)

/** 仅当前纸面和翻页相邻纸面持有，不改原页、命中用 TLR 或章节缓存。 */
class ReaderPagePaint internal constructor(
    val palette: ReaderPaintPalette,
    private val layouts: Map<TextLayoutResult, TextLayoutResult>,
    internal val underlines: Map<TextLayoutResult, List<ReaderUnderline>> = emptyMap(),
    internal val paperBounds: Rect? = null,
    internal val bleedBounds: Rect? = null,
    internal val decorations: ReaderDecorationOverrides? = null,
    internal val shadows: Map<TextLayoutResult, ReaderTextShadowPaint> = emptyMap(),
    internal val fixedBackgroundViewport: Rect? = null,
    internal val hasFixedBackground: Boolean = false,
    internal val suppressedGroupIds: Set<Int> = emptySet(),
) {
    internal fun onPaper(bleed: Rect?, viewport: Rect?) =
        ReaderPagePaint(palette, layouts, underlines, paperBounds, bleed, decorations, shadows, viewport,
            hasFixedBackground, suppressedGroupIds)

    internal fun withDecorations(overrides: ReaderDecorationOverrides) =
        ReaderPagePaint(palette, layouts, underlines, paperBounds, bleedBounds, overrides, shadows,
            fixedBackgroundViewport, hasFixedBackground, suppressedGroupIds)

    /** 连续滚动会在视口叠层单独重绘该组，避免原切片重复显示。 */
    fun withoutStickyGroup(groupId: Int): ReaderPagePaint =
        ReaderPagePaint(palette, layouts, underlines, paperBounds, bleedBounds, decorations, shadows,
            fixedBackgroundViewport, hasFixedBackground, suppressedGroupIds + groupId)

    /** 为滚动切片绑定当前可见 CSS 视口；没有 fixed 背景时返回 null。 */
    fun withFixedBackgroundViewport(viewport: Rect): ReaderPagePaint? {
        if (!hasFixedBackground) return null
        require(viewport.left.isFinite() && viewport.top.isFinite() && viewport.right.isFinite() &&
            viewport.bottom.isFinite() && viewport.width > 0f && viewport.height > 0f) {
            "固定背景视口必须是正面积的有限矩形"
        }
        return ReaderPagePaint(palette, layouts, underlines, paperBounds, bleedBounds, decorations,
            shadows, viewport, hasFixedBackground, suppressedGroupIds)
    }

    fun layoutFor(original: TextLayoutResult): TextLayoutResult = layouts[original] ?: original
}

private data class ReaderTextMeasurerKey(
    val fontFamilyResolver: FontFamily.Resolver,
    val density: Density,
    val layoutDirection: LayoutDirection,
)

/** 先登记实际绘制带，再处理仅供来源映射或其他装饰使用的布局。图集只遍历当前帧。 */
private fun ReaderPage.visitLayouts(visit: (TextLayoutResult, Boolean, Boolean) -> Unit) {
    val preserve = authorPageBackground != null || authorPageBackgroundImage != null || authorPageGradient != null || hasBleed
    fun auxiliary(layout: TextLayoutResult) = visit(layout, preserve, false)
    fun collectLine(line: ReaderLine) {
        if (line.paintHyphenTail) line.hyphenTail?.let { auxiliary(it.layout) }
        for (glyph in line.verticalGlyphs) {
            auxiliary(glyph.layout)
            glyph.emphasis?.mark?.layout?.let(::auxiliary)
        }
        for (ruby in line.verticalRubies) for (glyph in ruby.glyphs) auxiliary(glyph.layout)
        for (run in line.emphasisRuns) run.item.mark?.layout?.let(::auxiliary)
    }
    for (slice in textSlices) {
        val column = slice.repeatedColumn
        if (column == null) visit(slice.layout, preserve, true) else collectLine(column)
    }
    for (slice in textSlices) slice.sourceLayout?.let(::auxiliary)
    for (ruby in rubies) auxiliary(ruby.layout)
    for (line in lines) collectLine(line)
    for (line in tableLines) collectLine(line)
    for (gallery in galleries) gallery.visibleFrame?.pages?.forEach { it.visitLayouts(visit) }
}

/** 先消除 CSS 接管的线，平台只需测量剩下的普通下划线。 */
private fun TextLayoutResult.prepareDecorations(
    text: AnnotatedString, waves: ReaderWaves, palette: ReaderPaintPalette, preserveExplicit: Boolean,
    underlines: MutableMap<TextLayoutResult, List<ReaderUnderline>>,
): AnnotatedString {
    val custom = cssDecorations(text, waves, palette, preserveExplicit)
    val native = text.withoutDecorations(custom)
    val platform = platformUnderlines(this, native)
    if (platform.isEmpty() && custom.isEmpty()) return text
    underlines[this] = when {
        platform.isEmpty() -> custom
        custom.isEmpty() -> platform
        else -> platform + custom
    }
    return native.withoutDecorations(platform)
}

/** 跨子样式覆盖可能仍露出原生线，直接清除原跨度。字间距等后追加的跨度可能回到段首。 */
private fun AnnotatedString.withoutDecorations(strokes: List<ReaderUnderline>): AnnotatedString {
    if (strokes.isEmpty()) return this
    val sorted = strokes.sortedBy { it.start }
    var index = 0
    var lastStart = 0
    return mapAnnotations { range ->
        val span = range.item as? SpanStyle
        if (span?.textDecoration == null) return@mapAnnotations range
        if (range.start < lastStart) index = 0
        lastStart = range.start
        while (index < sorted.size && sorted[index].end <= range.start) index++
        if (index == sorted.size || sorted[index].start >= range.end) range
        else AnnotatedString.Range(span.copy(textDecoration = null), range.start, range.end, range.tag)
    }
}

fun prepareReaderPagePaint(page: ReaderPage, palette: ReaderPaintPalette): ReaderPagePaint =
    prepareReaderPagePaint(page, palette, null)

/** 安全区使用画布物理像素，随绘制结果进入快照键，不参与分页。 */
fun prepareReaderPagePaint(page: ReaderPage, palette: ReaderPaintPalette, safeBounds: Rect?): ReaderPagePaint {
    val layouts = mutableMapOf<TextLayoutResult, TextLayoutResult>()
    val measurers = mutableMapOf<ReaderTextMeasurerKey, TextMeasurer>()
    val normalColors = mutableMapOf<String, SpanStyle?>()
    val authorColors = mutableMapOf<String, SpanStyle?>()
    val underlines = mutableMapOf<TextLayoutResult, List<ReaderUnderline>>()
    val waves = ReaderWaves()
    var shadows: MutableMap<TextLayoutResult, ReaderTextShadowPaint>? = null
    page.visitLayouts { original, preserveExplicit, isSlice ->
        layouts.getOrPut(original) {
            val input = original.layoutInput
            val colored = input.text.paintText(palette, preserveExplicit, if (preserveExplicit) authorColors else normalColors)
            val text = if (isSlice) original.prepareDecorations(colored, waves, palette, preserveExplicit, underlines) else colored
            val result = if (text == input.text) original else {
                val key = ReaderTextMeasurerKey(input.fontFamilyResolver, input.density, input.layoutDirection)
                val measurer = measurers.getOrPut(key) {
                    TextMeasurer(key.fontFamilyResolver, key.density, key.layoutDirection, cacheSize = 0)
                }
                measurer.restyle(input, text)
            }
            if (isSlice) result.textShadowPaint(underlines[original].orEmpty())?.let { shadow ->
                val entries = shadows ?: mutableMapOf<TextLayoutResult, ReaderTextShadowPaint>().also { shadows = it }
                entries[original] = shadow
            }
            result
        }
    }
    val fullscreen = page.isStandaloneImage || page.images.singleOrNull()?.fullPagePaint?.contain == false ||
        page.authorPageBackground != null || page.authorPageBackgroundImage != null || page.authorPageGradient != null || page.hasBleed
    // 负上边距允许装饰进入顶部安全区，仍由盒子的实际范围决定画到哪里。
    val bounds = when {
        fullscreen || safeBounds == null -> null
        page.backgrounds.any { it.marginEdges.top } || page.borders.any { it.marginEdges.top } -> safeBounds.copy(top = 0f)
        else -> safeBounds
    }
    return ReaderPagePaint(palette, layouts, underlines, bounds, shadows = shadows.orEmpty(),
        hasFixedBackground = page.hasFixedBackground)
}

/** 仅替换文字样式，沿用排版时的宽度、断行规则和字体解析器。 */
internal fun TextMeasurer.restyle(input: TextLayoutInput, text: AnnotatedString): TextLayoutResult =
    withTextStyleCache { measure(
        text = text, style = input.style, overflow = input.overflow, softWrap = input.softWrap,
        maxLines = input.maxLines, placeholders = input.placeholders, constraints = input.constraints,
        layoutDirection = input.layoutDirection, density = input.density,
        fontFamilyResolver = input.fontFamilyResolver, skipCache = true,
    ) }

/** 追加纯色样式不能覆盖已有文字画刷，墨水屏在原跨度上换回纯色。 */
private fun AnnotatedString.inkText(
    palette: ReaderPaintPalette, sources: List<AnnotatedString.Range<String>>,
): AnnotatedString {
    if (!palette.inkMode || spanStyles.none { it.item.brush is ReaderTextGradient }) return this
    return mapAnnotations { range ->
        val span = range.item as? SpanStyle ?: return@mapAnnotations range
        val brush = span.brush as? ReaderTextGradient ?: return@mapAnnotations range
        val source = sources.lastOrNull { range.start in it.start until it.end }?.let { ReaderPaintStyle.decode(it.item) }
        val ink = if (brush.gradient.stops.all { (it.color shr 24) == 0u }) Color.Transparent
            else palette.inkColor(source?.background)
        AnnotatedString.Range(span.copy(color = ink), range.start, range.end, range.tag)
    }
}

private fun AnnotatedString.paintText(
    palette: ReaderPaintPalette, preserveExplicit: Boolean, overrides: MutableMap<String, SpanStyle?>,
): AnnotatedString {
    val sources = getStringAnnotations(ReaderPaintAnnotation, 0, length)
    val base = inkText(palette, sources)
    if (sources.isEmpty()) return base
    // 同一页的相同字色与底色复用对比度结果，null 表示保留原色。
    for (range in sources) {
        if (range.item in overrides) continue
        val source = ReaderPaintStyle.decode(range.item)
        val color = palette.textColor(source, preserveExplicit)
        overrides[range.item] = if (color == Color(source.color.toInt())) null else SpanStyle(color = color)
    }
    if (sources.none { overrides[it.item] != null }) return base
    val builder = AnnotatedString.Builder(base)
    val spans = base.paintBoundarySpans()
    val boundaries = IntArray(2 * (spans.size + sources.size))
    var index = 0
    fun add(range: AnnotatedString.Range<*>) {
        boundaries[index++] = range.start
        boundaries[index++] = range.end
    }
    spans.forEach(::add)
    sources.forEach(::add)
    boundaries.sort()
    for (i in 1 until boundaries.size) {
        val start = boundaries[i - 1]
        val end = boundaries[i]
        if (start == end) continue
        val style = sources.lastOrNull { it.start <= start && it.end >= end }
            ?.let { overrides[it.item] } ?: continue
        // Skiko 按起点加入活动跨度；保留间距处理等运行期追加的有效透明前景。
        val foreground = spans.lastOrNull {
            it.start <= start && it.end >= end && (it.item.color.isSpecified || it.item.brush != null)
        }?.item
        if (foreground?.brush is ReaderTextGradient || foreground?.color?.alpha == 0f) continue
        // 作者用阴影衬托同色文字时保留原色，墨水模式仍按主题绘制。
        if (!palette.inkMode && foreground?.color == palette.background && foreground.shadow?.let {
                it.blurRadius > 0f && it.color.alpha > 0f && it.color != foreground.color
            } == true) continue
        // 不跨原跨度合并：后启动的字体、字号或字重跨度会再次覆盖宽颜色跨度。
        builder.addStyle(style, start, end)
    }
    return builder.toAnnotatedString()
}

private fun AnnotatedString.paintBoundarySpans(): List<AnnotatedString.Range<SpanStyle>> {
    val spans = ArrayList<AnnotatedString.Range<SpanStyle>>()
    var previousGap: SpanStyle? = null
    for (range in spanStyles) {
        // 两端对齐会复用相邻字距的样式实例，每个连续区间只需构造一次对照样式。
        if (range.item === previousGap) continue
        previousGap = range.item.takeIf { it.isCjkGapStyle() }
        if (previousGap == null) spans += range
    }
    // 稳定排序，保留相同起点的原注解顺序。
    spans.sortBy { it.start }
    return spans
}

/** CJK 对齐只追加字距和固定连字开关；颜色映射无需在这些纯字距跨度处分段。 */
private fun SpanStyle.isCjkGapStyle(): Boolean =
    fontFeatureSettings == CjkGapFontFeatureSettings && letterSpacing.isSp &&
        this == SpanStyle(letterSpacing = letterSpacing, fontFeatureSettings = CjkGapFontFeatureSettings)

internal data class ReaderUnderline(
    val start: Int, val end: Int, val rect: Rect, val color: Color,
    val style: dev.composeepub.demo.css.CssTextDecorationStyle = dev.composeepub.demo.css.CssTextDecorationStyle.Solid,
    val cssLine: CssTextDecorationLine? = null,
    val autoThickness: Boolean = false,
    val underlineOffset: Float? = null,
    val wave: ReaderWave? = null,
    val fontAscent: Float = 0f,
) {
    val tint = if (wave == null) null else ColorFilter.tint(color)
    val behindText: Boolean get() = cssLine == CssTextDecorationLine.Underline || cssLine == CssTextDecorationLine.Overline
}
