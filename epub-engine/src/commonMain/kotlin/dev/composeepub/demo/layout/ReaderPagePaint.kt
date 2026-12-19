package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection

internal class ReaderDecorationOverrides(
    val background: (DrawScope.(ReaderBackground) -> Boolean)?,
    val border: (DrawScope.(ReaderBorder) -> Boolean)?,
    val outline: (DrawScope.(ReaderBackground) -> Boolean)?,
)

/** 仅当前纸面和翻页相邻纸面持有，不改原页、命中用 TLR 或章节缓存。 */
class ReaderPagePaint internal constructor(
    val palette: ReaderPaintPalette,
    private val layouts: Map<TextLayoutResult, TextLayoutResult>,
    internal val underlines: Map<TextLayoutResult, List<ReaderUnderline>> = emptyMap(),
    internal val paperBounds: Rect? = null,
    internal val bleedBounds: Rect? = null,
    internal val decorations: ReaderDecorationOverrides? = null,
) {
    internal fun onPaper(bounds: Rect) = ReaderPagePaint(palette, layouts, underlines, paperBounds, bounds, decorations)

    internal fun withDecorations(overrides: ReaderDecorationOverrides) =
        ReaderPagePaint(palette, layouts, underlines, paperBounds, bleedBounds, overrides)

    fun layoutFor(original: TextLayoutResult): TextLayoutResult = layouts[original] ?: original
}

private data class ReaderTextMeasurerKey(
    val fontFamilyResolver: FontFamily.Resolver,
    val density: Density,
    val layoutDirection: LayoutDirection,
)

private fun pageLayouts(page: ReaderPage) = buildList {
    fun collect(current: ReaderPage) {
        val preserveExplicit = current.authorPageBackground != null || current.authorPageBackgroundImage != null ||
            current.authorPageGradient != null || current.hasBleed
        for (slice in current.textSlices) {
            add(slice.layout to preserveExplicit)
            slice.sourceLayout?.let { add(it to preserveExplicit) }
        }
        addAll(current.rubies.map { it.layout to preserveExplicit })
        for (line in current.lines + current.tableLines) {
            if (line.paintHyphenTail) line.hyphenTail?.let { add(it.layout to preserveExplicit) }
            addAll(line.verticalGlyphs.map { it.layout to preserveExplicit })
            addAll(line.verticalRubies.flatMap { ruby -> ruby.glyphs.map { it.layout to preserveExplicit } })
            addAll(line.emphasisRuns.mapNotNull { it.item.mark?.layout?.let { layout -> layout to preserveExplicit } })
            addAll(line.verticalGlyphs.mapNotNull { it.emphasis?.mark?.layout?.let { layout -> layout to preserveExplicit } })
        }
        for (gallery in current.galleries) {
            // 只为选中帧准备配色，避免重测不可见内容。
            gallery.visibleFrame?.pages?.forEach(::collect)
        }
    }
    collect(page)
}.distinctBy { it.first }

fun prepareReaderPagePaint(page: ReaderPage, palette: ReaderPaintPalette): ReaderPagePaint =
    prepareReaderPagePaint(page, palette, null)

/** 安全区使用画布物理像素，随绘制结果进入快照键，不参与分页。 */
fun prepareReaderPagePaint(page: ReaderPage, palette: ReaderPaintPalette, safeBounds: Rect?): ReaderPagePaint {
    val originals = pageLayouts(page)
    val measurers = mutableMapOf<ReaderTextMeasurerKey, TextMeasurer>()
    val underlines = mutableMapOf<TextLayoutResult, List<ReaderUnderline>>()
    val layouts = originals.associate { (original, preserveExplicit) ->
        val input = original.layoutInput
        val colored = input.text.paintText(palette, preserveExplicit)
        val custom = original.cssDecorations(colored)
        val strokes = platformUnderlines(original, colored).filterNot { line ->
            custom.any { it.start < line.end && it.end > line.start }
        } + custom
        val text = if (strokes.isEmpty() || page.textSlices.none { it.layout === original }) colored else {
            underlines[original] = strokes
            AnnotatedString.Builder(colored).apply {
                for (stroke in strokes) addStyle(SpanStyle(textDecoration = TextDecoration.None), stroke.start, stroke.end)
            }.toAnnotatedString()
        }
        original to if (text == input.text) original else {
            // 不复用只改 layoutInput 的假副本：让新 MultiParagraph 真实接收颜色。
            val key = ReaderTextMeasurerKey(input.fontFamilyResolver, input.density, input.layoutDirection)
            val measurer = measurers.getOrPut(key) {
                TextMeasurer(key.fontFamilyResolver, key.density, key.layoutDirection, cacheSize = 0)
            }
            measurer.measure(
                text = text, style = input.style, overflow = input.overflow, softWrap = input.softWrap,
                maxLines = input.maxLines, placeholders = input.placeholders, constraints = input.constraints,
                layoutDirection = input.layoutDirection, density = input.density,
                fontFamilyResolver = input.fontFamilyResolver, skipCache = true,
            )
        }
    }
    val fullscreen = page.images.singleOrNull()?.fullPagePaint?.contain == false ||
        page.authorPageBackground != null || page.authorPageBackgroundImage != null || page.authorPageGradient != null || page.hasBleed
    return ReaderPagePaint(palette, layouts, underlines, if (fullscreen) null else safeBounds)
}

private fun AnnotatedString.paintText(palette: ReaderPaintPalette, preserveExplicit: Boolean): AnnotatedString {
    val sources = getStringAnnotations(ReaderPaintAnnotation, 0, length)
    if (sources.isEmpty()) return this
    // 一个原文字色区间会被两端对齐切成很多字距跨度，颜色解码和对比度只算一次。
    val overrides = sources.distinctBy { it.item }.associate { range ->
        val source = ReaderPaintStyle.decode(range.item)
        val color = palette.textColor(source, preserveExplicit)
        range.item to color.takeIf { it != Color(source.color.toInt()) }
    }
    if (overrides.values.all { it == null }) return this
    val builder = AnnotatedString.Builder(this)
    val spans = spanStyles.sortedBy { it.start }
    val boundaries = (listOf(0, length) + spanStyles.flatMap { listOf(it.start, it.end) } +
        sources.flatMap { listOf(it.start, it.end) }).distinct().sorted()
    for ((start, end) in boundaries.zipWithNext()) {
        val color = sources.lastOrNull { it.start <= start && it.end >= end }
            ?.let { overrides[it.item] } ?: continue
        // Skiko 按起点加入活动跨度；保留间距处理等运行期追加的有效透明前景。
        val foreground = spans.lastOrNull { it.start <= start && it.end >= end && it.item.color.isSpecified }?.item?.color
        if (foreground?.alpha == 0f) continue
        // 不跨原跨度合并：后启动的字体、字号或字重跨度会再次覆盖宽颜色跨度。
        builder.addStyle(SpanStyle(color = color), start, end)
    }
    return builder.toAnnotatedString()
}

internal data class ReaderUnderline(
    val start: Int, val end: Int, val rect: Rect, val color: Color,
    val style: dev.composeepub.demo.css.CssTextDecorationStyle = dev.composeepub.demo.css.CssTextDecorationStyle.Solid,
)
