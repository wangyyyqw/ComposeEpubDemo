package dev.composeepub.demo.capture

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import dev.composeepub.demo.layout.ReaderPaintPalette
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderPagePaint
import dev.composeepub.demo.layout.prepareReaderPagePaint
import dev.composeepub.demo.layout.ReaderSourceMarkerKind
import dev.composeepub.demo.layout.ReaderRuby
import dev.composeepub.demo.layout.ReaderVerticalGlyph
import dev.composeepub.demo.layout.ReaderVerticalRuby
import dev.composeepub.demo.layout.translated
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.verticalPositionRect
import java.util.Locale
import okio.ByteString.Companion.encodeUtf8

internal val capturePalette = ReaderPaintPalette(Color.White, Color.Black)

internal fun captureChapter(chapter: EpubChapter, pages: List<ReaderPage>, paint: (ReaderPage, String) -> Unit): CaptureJson =
    captureChapter(chapter, pages, null, paint = paint)

internal fun captureChapter(
    chapter: EpubChapter,
    pages: List<ReaderPage>,
    styles: CaptureStyles?,
    layoutWarnings: List<String> = emptyList(),
    paint: (ReaderPage, String) -> Unit,
): CaptureJson {
    val cfi = ChapterCfiIndex(chapter)
    val observed = styles ?: CaptureStyles(null)
    val records = pages.mapIndexed { index, page ->
        val name = String.format(Locale.ROOT, "s%03d-p%03d.png", chapter.spineIndex, index)
        paint(page, name)
        capturePage(page, index, name, cfi, observed)
    }
    val original = pages.joinToString("") { it.sourceText }
    return mapOf(
        "index" to chapter.spineIndex,
        "path" to chapter.path,
        "sourceText" to original,
        "utf16Length" to original.length,
        "pageCount" to pages.size,
        "pages" to records,
        "warnings" to layoutWarnings,
        "unsupportedStyleFields" to observed.limitations,
    )
}

private fun capturePage(page: ReaderPage, index: Int, png: String, cfi: ChapterCfiIndex,
    styles: CaptureStyles): CaptureJson {
    val images = page.captureImages().mapKeys { it.key.resourceRef() }
    val original = capturePaintedLines(page)
    val lines = original.map { it.captureHostLine(cfi) }
    // 页边界来自宿主行时跳过纯盒行，独立图片等其他来源保留原锚点。
    val start = if (page.firstCfi != null && page.firstCfi == original.firstNotNullOfOrNull { it.firstCfi })
        lines.firstNotNullOfOrNull { it.firstCfi } else page.firstCfi
    val end = if (page.endCfi != null && page.endCfi == original.lastOrNull { it.endCfi != null }?.endCfi)
        lines.lastOrNull { it.endCfi != null }?.endCfi else page.endCfi
    val painted = prepareReaderPagePaint(page, capturePalette)
    val objects = captureObjects(page, lines, cfi, styles, painted)
    // 按最终绘制顺序关联同页对象，同文注音和非文字对象都不会干扰索引。
    val diagnostics = objects.mapIndexedNotNull { index, item ->
        item.verticalRuby?.plus("objectIndex" to index)
    }
    return mapOf(
        "index" to index,
        "startCfi" to start,
        "endCfi" to end,
        "sourceRange" to listOf(page.firstOffset, page.endOffset),
        "lines" to lines.map { captureLine(it, styles, painted) },
        "objects" to objects.map { it.fields },
        "images" to images.map { (path, decoded) -> mapOf("ref" to path, "decoded" to decoded) },
        "warnings" to images.filterValues { !it }.keys.map { "W_CAPTURE_IMAGE_UNAVAILABLE: ${it ?: "无有效资源路径"}" },
        "png" to png,
    ) + if (diagnostics.isEmpty()) emptyMap() else mapOf("verticalRubyDiagnostics" to diagnostics)
}

private data class PageObject(
    val order: Int, val offset: Int, val fields: CaptureJson, val verticalRuby: CaptureJson? = null,
)

/** 同行先按宿主标记排列行内盒与图片，再导出注音。格框先于格内图片，空格保持表格遍历顺序。 */
private fun captureObjects(
    page: ReaderPage, lines: List<ReaderLine>, cfi: ChapterCfiIndex, styles: CaptureStyles, painted: ReaderPagePaint,
): List<PageObject> {
    val markers = buildMap {
        for (line in page.lines) for (marker in line.sourceMarkers) {
            marker.domPath?.let { put(it, line.paintOrder to marker.layoutOffset) }
        }
    }
    val objects = mutableListOf<PageObject>()
    fun inline(path: List<Int>?, order: Int, fields: CaptureJson) {
        val marker = path?.let(markers::get)
        objects += PageObject(marker?.first ?: order, marker?.second ?: 0, fields)
    }
    for (flow in page.tableFlowLines) for (cell in flow.cells) {
        objects += PageObject(cell.order, -1, mapOf("kind" to "cell", "cfi" to cfi.pointAt(cell.sourcePath),
            "rect" to cell.rect.values(), "style" to styles.box(cell.sourcePath)))
    }
    val inlineGroups = page.inlineBoxes.mapNotNull { it.paintGroupId }.toSet()
    val parents = page.paintGroups.associate { it.id to it.parentId }
    for (box in page.inlineBoxes) {
        var ancestor = parents[box.paintGroupId]
        var guard = 0
        var nested = false
        while (ancestor != null && guard++ < 128) {
            if (ancestor in inlineGroups) { nested = true; break }
            ancestor = parents[ancestor]
        }
        if (nested) continue
        inline(box.domPath, box.paintOrder, mapOf("kind" to "inlineBox", "cfi" to box.contentCfi,
            "rect" to box.rect.values(), "style" to styles.box(box.domPath)))
    }
    for (image in page.images) {
        inline(image.domPath, image.paintOrder, mapOf("kind" to "image", "cfi" to image.cfi,
            "anchorOffset" to image.anchorOffset, "ref" to image.resourcePath.resourceRef(), "rect" to image.rect.values()))
    }
    for (ruby in page.rubies) {
        val line = page.lines[ruby.lineIndex]
        objects += PageObject(line.paintOrder, Int.MAX_VALUE,
            captureRuby(ruby.copy(lineIndex = lines.indexOf(line)), line, cfi, styles, painted))
    }
    lines.forEachIndexed { index, line ->
        for (ruby in line.verticalRubies) objects += line.captureVerticalRuby(ruby, index, cfi, styles, painted)
    }
    return objects.sortedWith(compareBy({ it.order }, { it.offset }))
}

/** paintOrder 来自正式流遍历的 nextOrder；保留格内行序，不按几何重排同一行上的多个单元格。 */
internal fun capturePaintedLines(page: ReaderPage): List<ReaderLine> {
    val inlineGroups = page.inlineBoxes.mapNotNull { it.paintGroupId }.toSet()
    val parents = page.paintGroups.associate { it.id to it.parentId }
    fun insideInlineBox(groupId: Int?): Boolean {
        var current = groupId
        var guard = 0
        while (current != null && guard++ < 128) {
            if (current in inlineGroups) return true
            current = parents[current]
        }
        return false
    }
    val lines = (page.lines + page.tableLines.filterNot { insideInlineBox(it.paintGroupId) }).toMutableList()
    for (slice in page.textSlices) {
        // 正式行与其 slice 共用绘制次序；已有来源时不得把同 TLR 的其他行再次投影。
        if (page.tableLines.any { it.textLayout === slice.layout && it.layoutOrigin == slice.origin &&
                it.paintOrder == slice.paintOrder && it.paintGroupId == slice.paintGroupId }) continue
        // 重复表头和续格只投影生成该 slice 的真实源行，不从共享 TLR 或几何交集猜来源。
        for (source in slice.tableSources) {
            val line = source.translated(slice.origin - source.layoutOrigin)
            lines += line.copy(paintOrder = slice.paintOrder, paintGroupId = slice.paintGroupId)
        }
    }
    return lines.sortedBy { it.paintOrder }
}

/** 内嵌资源按冻结采集格式记录原始 URL 摘要，避免把整段图片载荷写入警告。 */
private fun String?.resourceRef(): String? =
    if (this != null && startsWith("data:")) "data:sha256:${encodeUtf8().sha256().hex()}" else this

/** 背景与正文复用同一资源时只记录一次，保留实际解码状态。 */
private fun ReaderPage.captureImages(): Map<String?, Boolean> = buildMap {
    authorPageBackgroundImage?.resourcePath?.let { put(it, true) }
    for (background in backgrounds) background.image?.resourcePath?.let { put(it, true) }
    for (image in images) put(image.resourcePath, image.bitmap != null || get(image.resourcePath) == true)
}

private fun captureRuby(ruby: ReaderRuby, line: ReaderLine, cfi: ChapterCfiIndex,
    styles: CaptureStyles, painted: ReaderPagePaint): CaptureJson {
    val layout = painted.layoutFor(ruby.layout)
    val text = layout.layoutInput.text
    check(text.isNotEmpty()) { "正式 ruby 注音不可为空" }
    val boxes = text.indices.map(layout::getBoundingBox)
    val bounds = Rect(boxes.minOf { it.left }, boxes.minOf { it.top }, boxes.maxOf { it.right }, boxes.maxOf { it.bottom })
    val sources = line.sourceRuns.filter { it.layoutStart < ruby.baseEnd && it.layoutEnd > ruby.baseStart }
    val first = sources.firstOrNull()
    val last = sources.lastOrNull()
    val start = first?.let { cfi.pointAt(it.domPath, it.domStart + (ruby.baseStart - it.layoutStart).coerceAtLeast(0)) }
    val end = last?.let {
        cfi.pointAt(it.domPath, if (ruby.baseEnd >= it.layoutEnd) it.domEnd else it.domStart + ruby.baseEnd - it.layoutStart)
    }
    return mapOf(
        "kind" to "ruby", "text" to text.text, "cfi" to start, "endCfi" to end,
        "lineIndex" to ruby.lineIndex, "baseLayoutRange" to listOf(ruby.baseStart, ruby.baseEnd),
        // rect 是注音真实 TLR 字符框，不是字形墨迹；baseLineRect 另记宿主行框。
        "rect" to bounds.translate(ruby.origin).values(), "baseLineRect" to line.rect.values(),
        "baseline" to ruby.origin.y + layout.firstBaseline,
        "layoutOrigin" to listOf(ruby.origin.x, ruby.origin.y),
        "position" to ruby.style?.rubyPosition?.name?.lowercase(),
        "style" to (ruby.style?.let(styles::objectStyle)
            ?: styles.detached(layout, line.writingMode.name.replaceFirstChar(Char::lowercaseChar))),
        "runs" to text.spanStyles.map { span ->
            mapOf("displayRange" to listOf(span.start, span.end),
                "style" to rawSpan(span.item, layout.layoutInput.style.fontSize.value))
        },
    )
}

/** 对照数据的行锚点只描述宿主原文，盒内 CFI 单独随对象导出。阅读器仍使用原行定位。 */
private fun ReaderLine.captureHostLine(cfi: ChapterCfiIndex): ReaderLine {
    if (sourceMarkers.none { it.kind == ReaderSourceMarkerKind.InlineBox }) return this
    val first = sourceRuns.firstOrNull()
    val last = sourceRuns.lastOrNull()
    val images = sourceMarkers.filter { it.kind == ReaderSourceMarkerKind.Image && it.domPath != null }
    val start = images.firstOrNull()?.takeIf { first == null || it.layoutOffset < first.layoutStart }
        ?.domPath?.let { cfi.pointAt(it) } ?: first?.let { cfi.pointAt(it.domPath, it.domStart) }
    val end = images.lastOrNull()?.takeIf { last == null || it.layoutOffset >= last.layoutEnd }
        ?.domPath?.let { cfi.pointAt(it) } ?: last?.let { run ->
            val alias = run.aliases.lastOrNull { it.layoutOffset == run.layoutEnd - 1 }
            if (alias == null) cfi.pointAt(run.domPath, run.domEnd) else cfi.pointAt(alias.domPath, alias.domEnd)
        }
    return copy(firstCfi = start, endCfi = end)
}

private fun captureLine(line: ReaderLine, styles: CaptureStyles, painted: ReaderPagePaint): CaptureJson {
    val input = line.textLayout.layoutInput
    val text = input.text.text
    // 普通行内盒仅在测量串插入占位符，图片则复用原文中的占位符。
    val boxes = line.sourceMarkers.filter { it.kind == ReaderSourceMarkerKind.InlineBox }.map { it.layoutOffset }
    fun offset(index: Int) = index - line.layoutStart - boxes.count { it < index }
    val raw = text.substring(line.layoutStart, line.layoutEnd).removeSuffix("\n")
    val displayed = if (boxes.isEmpty()) raw else raw.filterIndexed { i, _ -> line.layoutStart + i !in boxes }
    val projection = styles.runFields(line, painted, ::offset, raw.takeIf { boxes.isNotEmpty() })
    return mapOf(
        "sourceRanges" to sourceRanges(line),
        "displayText" to displayed,
        "startCfi" to line.firstCfi,
        "endCfi" to line.endCfi,
        "hardBreak" to line.hardBreak,
        "rect" to line.rect.values(),
        "baseline" to line.baseline.takeIf { line.writingMode == CssWritingMode.HorizontalTb },
        "writingMode" to line.writingMode.name.replaceFirstChar { it.lowercaseChar() },
        "rtl" to (input.style.textDirection == TextDirection.Rtl),
        "generated" to generatedContent(line, text, ::offset),
        "style" to styles.line(line, painted),
        "typographyDiagnostics" to styles.typography(line),
        "layoutSpans" to styles.layoutSpans(line, painted.layoutFor(line.textLayout)),
        "sourceMarkers" to line.sourceMarkers.map { marker ->
            mapOf("kind" to marker.kind.name, "range" to listOf(marker.firstOffset, marker.endOffset))
        },
    ) + projection + if (line.writingMode == CssWritingMode.HorizontalTb) emptyMap() else mapOf(
        "columnRect" to line.rect.values(),
        "glyphs" to line.verticalGlyphs.map { captureVerticalGlyph(it, text, styles, painted,
            line.writingMode.name.replaceFirstChar(Char::lowercaseChar)) },
    )
}

private fun ReaderLine.captureVerticalRuby(
    ruby: ReaderVerticalRuby, lineIndex: Int, cfi: ChapterCfiIndex, styles: CaptureStyles, painted: ReaderPagePaint,
): PageObject {
    val first = sourceRuns.firstOrNull { it.layoutEnd > ruby.baseStart && it.layoutStart < ruby.baseEnd }
    val last = sourceRuns.lastOrNull { it.layoutEnd > ruby.baseStart && it.layoutStart < ruby.baseEnd }
    val start = first?.let { cfi.pointAt(it.domPath, it.domStart + (ruby.baseStart - it.layoutStart).coerceAtLeast(0)) }
    val end = last?.let {
        cfi.pointAt(it.domPath, if (ruby.baseEnd >= it.layoutEnd) it.domEnd else it.domStart + ruby.baseEnd - it.layoutStart)
    }
    val mode = writingMode.name.replaceFirstChar { it.lowercaseChar() }
    val fields = mapOf(
        "kind" to "ruby", "cfi" to start, "baseLineRect" to rect.values(),
        "text" to ruby.glyphs.joinToString("") { it.layout.layoutInput.text.text },
        "position" to ruby.style?.rubyPosition?.name?.lowercase(),
        "style" to ruby.style?.let(styles::objectStyle),
    )
    val diagnostics = mapOf(
        "endCfi" to end, "lineIndex" to lineIndex,
        "baseLayoutRange" to listOf(ruby.baseStart, ruby.baseEnd),
        "writingMode" to mode,
        "rect" to enclosingRect(ruby.glyphs.map { it.rect }).values(),
        "drawBounds" to enclosingRect(ruby.glyphs.map(::verticalDrawBounds)).values(),
        // 注音只有显示位置，不导出可被误当成正文来源的码元映射。
        "glyphs" to ruby.glyphs.map { captureVerticalGlyph(it, null, styles, painted, mode) },
    )
    return PageObject(paintOrder, Int.MAX_VALUE, fields, diagnostics)
}

private fun captureVerticalGlyph(glyph: ReaderVerticalGlyph, hostText: String?,
    styles: CaptureStyles, painted: ReaderPagePaint, writingMode: String): CaptureJson {
    val layout = painted.layoutFor(glyph.layout)
    val input = layout.layoutInput
    val cells = mutableListOf<CaptureJson>()
    if (hostText != null) {
        var offset = glyph.layoutStart
        while (offset < glyph.layoutEnd) {
            val length = if (hostText[offset].isHighSurrogate() && hostText.getOrNull(offset + 1)?.isLowSurrogate() == true) 2 else 1
            cells += mapOf("layoutRange" to listOf(offset, offset + length),
                "rect" to glyph.verticalPositionRect(offset, hostText).values())
            offset += length
        }
    }
    return mapOf(
        "text" to input.text.text, "layoutRange" to listOf(glyph.layoutStart, glyph.layoutEnd),
        "rect" to glyph.rect.values(), "drawBounds" to verticalDrawBounds(glyph).values(),
        "origin" to listOf(glyph.origin.x, glyph.origin.y),
        "rotationDegrees" to glyph.rotationDegrees, "scale" to glyph.scale,
        "combined" to glyph.combined,
        "decoration" to glyph.decoration?.let { decoration -> listOfNotNull(
            "underline".takeIf { decoration.contains(TextDecoration.Underline) },
            "line-through".takeIf { decoration.contains(TextDecoration.LineThrough) },
        ) },
        "positionCells" to cells, "style" to styles.detached(layout, writingMode),
        "runs" to input.text.spanStyles.map { span ->
            mapOf("displayRange" to listOf(span.start, span.end), "style" to rawSpan(span.item, input.style.fontSize.value))
        },
    )
}

/** 与正式绘制同序：scale → 绕零点旋转 → origin 平移；这里记录 TLR 字符框而非墨迹。 */
private fun verticalDrawBounds(glyph: ReaderVerticalGlyph): Rect {
    val layout = glyph.layout
    val bounds = enclosingRect(layout.layoutInput.text.indices.map(layout::getBoundingBox))
    val scaled = Rect(bounds.left * glyph.scale, bounds.top * glyph.scale, bounds.right * glyph.scale, bounds.bottom * glyph.scale)
    val rotated = if (glyph.rotationDegrees == 90f) Rect(-scaled.bottom, scaled.left, -scaled.top, scaled.right) else scaled
    return rotated.translate(glyph.origin)
}

private fun enclosingRect(rects: List<Rect>): Rect = if (rects.isEmpty()) Rect.Zero else Rect(
    rects.minOf { it.left }, rects.minOf { it.top }, rects.maxOf { it.right }, rects.maxOf { it.bottom },
)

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

private fun generatedContent(line: ReaderLine, text: String, offset: (Int) -> Int): List<CaptureJson> {
    val generated = mutableListOf<CaptureJson>()
    var cursor = line.layoutStart
    for (run in line.sourceRuns) {
        generated += generatedIn(text, cursor, run.layoutStart, offset)
        cursor = run.layoutEnd
    }
    generated += generatedIn(text, cursor, line.layoutEnd, offset)
    line.listMarker?.let { marker ->
        generated += mapOf("at" to 0, "text" to marker.text, "kind" to "listMarker")
    }
    return generated
}

private val generatedText = Regex("[^\n\r\uFFFC]+")

private fun generatedIn(text: String, start: Int, end: Int, offset: (Int) -> Int): List<CaptureJson> =
    generatedText.findAll(text.substring(start, end)).map { fragment ->
        mapOf("at" to offset(start + fragment.range.first), "text" to fragment.value, "kind" to "text")
    }.toList()

private fun Rect.values(): List<Float> = listOf(left, top, width, height)
