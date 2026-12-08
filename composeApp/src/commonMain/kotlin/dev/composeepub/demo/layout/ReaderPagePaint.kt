package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection

/** 仅当前纸面和翻页相邻纸面持有，不改原页、命中用 TLR 或章节缓存。 */
internal class ReaderPagePaint(
    val palette: ReaderPaintPalette,
    private val layouts: Map<TextLayoutResult, TextLayoutResult>,
) {
    fun layoutFor(original: TextLayoutResult): TextLayoutResult = layouts[original] ?: original
}

private data class ReaderTextMeasurerKey(
    val fontFamilyResolver: FontFamily.Resolver,
    val density: Density,
    val layoutDirection: LayoutDirection,
)

internal fun prepareReaderPagePaint(page: ReaderPage, palette: ReaderPaintPalette): ReaderPagePaint {
    val originals = buildList {
        fun collect(current: ReaderPage) {
            val preserveExplicit = current.authorPageBackground != null
            addAll(current.textSlices.map { it.layout to preserveExplicit })
            addAll(current.rubies.map { it.layout to preserveExplicit })
            for (line in current.lines + current.tableLines) {
                if (line.paintHyphenTail) line.hyphenTail?.let { add(it.layout to preserveExplicit) }
                addAll(line.verticalGlyphs.map { it.layout to preserveExplicit })
                addAll(line.verticalRubies.flatMap { ruby -> ruby.glyphs.map { it.layout to preserveExplicit } })
                addAll(line.emphasisRuns.mapNotNull { it.item.mark?.layout?.let { layout -> layout to preserveExplicit } })
                addAll(line.verticalGlyphs.mapNotNull { it.emphasis?.mark?.layout?.let { layout -> layout to preserveExplicit } })
            }
            for (gallery in current.galleries) {
                // ReaderGallery 当前绘制器只显示首帧；其余帧保持原始载荷，避免为不可见内容重测。
                gallery.frames.firstOrNull()?.pages?.forEach(::collect)
            }
        }
        collect(page)
    }.distinctBy { it.first }
    val measurers = mutableMapOf<ReaderTextMeasurerKey, TextMeasurer>()
    val layouts = originals.associate { (original, preserveExplicit) ->
        val input = original.layoutInput
        val text = input.text.paintText(palette, preserveExplicit)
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
    return ReaderPagePaint(palette, layouts)
}

private fun AnnotatedString.paintText(palette: ReaderPaintPalette, preserveExplicit: Boolean): AnnotatedString {
    val builder = AnnotatedString.Builder(this)
    for (range in getStringAnnotations(ReaderPaintAnnotation, 0, length)) {
        val source = ReaderPaintStyle.decode(range.item)
        val color = palette.textColor(source, preserveExplicit)
        if (color.value != androidx.compose.ui.graphics.Color(source.color.toInt()).value) {
            builder.addStyle(SpanStyle(color = color), range.start, range.end)
        }
    }
    return builder.toAnnotatedString()
}
