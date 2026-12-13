package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
import dev.composeepub.demo.css.CssStyle

/** 使用行内相对字符范围，重排、对齐或拆成单行测量后仍读取绘制所用的字形框。 */
internal data class InlineBackgroundRun(
    val style: CssStyle, val from: Int, val until: Int, val first: Boolean, val last: Boolean,
) {
    fun bounds(line: ReaderLine, origin: Offset, width: Float): Rect? {
        val layout = line.textLayout
        val end = minOf(line.layoutStart + until, line.layoutEnd)
        var bounds: Rect? = null
        for (offset in line.layoutStart + from until end) {
            val glyph = layout.getBoundingBox(offset)
            if (glyph.isEmpty) continue
            val old = bounds
            bounds = if (old == null) glyph else Rect(
                minOf(old.left, glyph.left), minOf(old.top, glyph.top),
                maxOf(old.right, glyph.right), maxOf(old.bottom, glyph.bottom),
            )
        }
        val content = bounds?.translate(origin) ?: return null
        val padding = style.padding
        val border = style.border
        return Rect(
            content.left - if (first) padding.left.resolve(width) + border.left.effectiveWidth else 0f,
            content.top - padding.top.resolve(width) - border.top.effectiveWidth,
            content.right + if (last) padding.right.resolve(width) + border.right.effectiveWidth else 0f,
            content.bottom + padding.bottom.resolve(width) + border.bottom.effectiveWidth,
        )
    }
}

internal fun inlineBackgroundRuns(
    styles: List<AnnotatedString.Range<InlineStyle>>, start: Int, end: Int,
): List<InlineBackgroundRun> {
    if (styles.none { it.item.backgroundBoxStyle != null }) return emptyList()
    return styles.mapNotNull { range ->
        val css = range.item.backgroundBoxStyle ?: return@mapNotNull null
        InlineBackgroundRun(css, maxOf(start, range.start) - start, minOf(end, range.end) - start,
            range.start >= start, range.end <= end)
    }
}
