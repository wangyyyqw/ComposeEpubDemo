package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer

/** 仅当前纸面和翻页相邻纸面持有，不改原页、命中用 TLR 或章节缓存。 */
internal class ReaderPagePaint(
    val palette: ReaderPaintPalette,
    private val layouts: Map<TextLayoutResult, TextLayoutResult>,
) {
    fun layoutFor(original: TextLayoutResult): TextLayoutResult = layouts[original] ?: original
}

internal fun prepareReaderPagePaint(page: ReaderPage, palette: ReaderPaintPalette): ReaderPagePaint {
    val originals = page.textSlices.map { it.layout } + page.rubies.map { it.layout } + (page.lines + page.tableLines).flatMap { line ->
        line.verticalGlyphs.map { it.layout } + line.verticalRubies.flatMap { ruby -> ruby.glyphs.map { it.layout } } +
            line.emphasisRuns.mapNotNull { it.item.mark?.layout } +
            line.verticalGlyphs.mapNotNull { it.emphasis?.mark?.layout }
    }
    val layouts = originals.distinct().associateWith { original ->
        val input = original.layoutInput
        val text = input.text.paintText(palette, page.authorPageBackground != null)
        if (text == input.text) original else {
            // 不复用只改 layoutInput 的假副本：让新 MultiParagraph 真实接收颜色。
            val measurer = TextMeasurer(input.fontFamilyResolver, input.density, input.layoutDirection, cacheSize = 0)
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
