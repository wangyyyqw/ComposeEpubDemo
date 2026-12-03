package dev.composeepub.demo.capture

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.TextUnit
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderPage
import java.util.Locale

internal fun captureChapter(
    chapter: EpubChapter,
    pages: List<ReaderPage>,
    paint: (ReaderPage, String) -> Unit,
): CaptureJson {
    val records = pages.mapIndexed { index, page ->
        val name = String.format(Locale.ROOT, "s%03d-p%03d.png", chapter.spineIndex, index)
        paint(page, name)
        capturePage(page, index, name)
    }
    val original = pages.joinToString("") { it.sourceText }
    return mapOf(
        "index" to chapter.spineIndex,
        "path" to chapter.path,
        "sourceText" to original,
        "utf16Length" to original.length,
        "pageCount" to pages.size,
        "pages" to records,
    )
}

private fun capturePage(page: ReaderPage, index: Int, png: String): CaptureJson {
    val images = page.images.groupBy { it.resourcePath }
    return mapOf(
        "index" to index,
        "startCfi" to page.firstCfi,
        "endCfi" to page.endCfi,
        "sourceRange" to listOf(page.firstOffset, page.endOffset),
        "lines" to page.lines.map(::captureLine),
        "objects" to page.images.map { image ->
            mapOf("kind" to "image", "cfi" to image.cfi, "anchorOffset" to image.anchorOffset,
                "ref" to image.resourcePath, "rect" to image.rect.values())
        },
        "images" to images.map { (path, placements) ->
            mapOf("ref" to path, "decoded" to placements.any { it.bitmap != null })
        },
        "warnings" to images.mapNotNull { (path, placements) ->
            if (placements.none { it.bitmap != null }) "W_CAPTURE_IMAGE_UNAVAILABLE: ${path ?: "无有效资源路径"}" else null
        },
        "png" to png,
    )
}

private fun captureLine(line: ReaderLine): CaptureJson {
    val input = line.textLayout.layoutInput
    val text = input.text.text
    val generated = mutableListOf<CaptureJson>()
    var cursor = line.layoutStart
    for (run in line.sourceRuns) {
        generated += generatedIn(text, cursor, run.layoutStart, line.layoutStart)
        cursor = run.layoutEnd
    }
    generated += generatedIn(text, cursor, line.layoutEnd, line.layoutStart)
    val displayed = text.substring(line.layoutStart, line.layoutEnd)
    return mapOf(
        "sourceRanges" to sourceRanges(line),
        "displayText" to displayed.removeSuffix("\n"),
        "startCfi" to line.firstCfi,
        "endCfi" to line.endCfi,
        "hardBreak" to line.hardBreak,
        "rect" to line.rect.values(),
        "baseline" to line.baseline,
        "writingMode" to "horizontalTb",
        "rtl" to (input.style.textDirection == TextDirection.Rtl),
        "generated" to generated,
        "style" to measuredStyle(input.style),
        "runs" to input.text.spanStyles.mapNotNull { span ->
            val start = maxOf(span.start, line.layoutStart)
            val end = minOf(span.end, line.layoutEnd)
            if (start >= end) null else mapOf(
                "displayRange" to listOf(start - line.layoutStart, end - line.layoutStart),
                "style" to measuredSpan(span.item, input.style.fontSize.cssPx()),
            )
        },
        "sourceMarkers" to line.sourceMarkers.map { marker ->
            mapOf("kind" to marker.kind.name, "range" to listOf(marker.firstOffset, marker.endOffset))
        },
    )
}

private fun measuredStyle(style: TextStyle): CaptureJson = measuredSpan(style.toSpanStyle()) + mapOf(
    "lineHeight" to style.lineHeight.cssPx(),
    "textAlign" to style.textAlign.toString().replaceFirstChar { it.lowercaseChar() },
    "direction" to if (style.textDirection == TextDirection.Rtl) "rtl" else "ltr",
    "textIndent" to style.textIndent?.firstLine?.cssPx(),
)

private fun measuredSpan(span: SpanStyle, baseFontSize: Float? = null): CaptureJson = mapOf(
    "usedFontSize" to when {
        span.fontSize.isSp -> span.fontSize.value
        span.fontSize.isEm -> baseFontSize?.times(span.fontSize.value)
        else -> baseFontSize
    },
    "fontWeight" to span.fontWeight?.weight,
    "fontStyle" to span.fontStyle?.toString()?.lowercase(Locale.ROOT),
    "letterSpacing" to span.letterSpacing.cssPx(),
    "colorArgb" to span.color.takeIf { it.isSpecified }?.toArgb()?.toUInt()?.toLong(),
    "backgroundArgb" to span.background.takeIf { it.isSpecified }?.toArgb()?.toUInt()?.toLong(),
)

private fun TextUnit.cssPx(): Float? = if (isSp) value else null

private fun sourceRanges(line: ReaderLine): List<List<Int>> {
    val ranges = mutableListOf<IntRange>()
    for (run in line.sourceRuns) {
        val previous = ranges.lastOrNull()
        if (previous != null && previous.last + 1 == run.firstOffset) {
            ranges[ranges.lastIndex] = previous.first until run.endOffset
        } else {
            ranges.add(run.firstOffset until run.endOffset)
        }
    }
    return ranges.map { listOf(it.first, it.last + 1) }
}

private val generatedText = Regex("[^\n\r\uFFFC]+")

private fun generatedIn(text: String, start: Int, end: Int, lineStart: Int): List<CaptureJson> =
    generatedText.findAll(text.substring(start, end)).map { fragment ->
        mapOf("at" to start + fragment.range.first - lineStart, "text" to fragment.value, "kind" to "text")
    }.toList()

private fun Rect.values(): List<Float> = listOf(left, top, width, height)
