package dev.composeepub.demo.capture

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderSourceMarkerKind
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.DocumentRange
import dev.composeepub.demo.position.ReaderPageHit
import dev.composeepub.demo.position.boundsForDocumentRange
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.verticalPositionRect
import dev.composeepub.demo.ui.BookFonts
import dev.composeepub.demo.ui.PageTarget
import dev.composeepub.demo.ui.ReaderSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull

/** 预期 DOM 点来自正式 sourceRuns，几何和命中分别调用公共位置接口，不以计数代替逐项判定。 */
internal fun captureVerticalPositionProbe(chapter: EpubChapter, pages: List<ReaderPage>, expectedSource: String): CaptureJson {
    val index = ChapterCfiIndex(chapter)
    val records = pages.mapIndexed { pageIndex, page -> PagePositionProbe(page, index).record(pageIndex) }
    val actualSource = pages.joinToString("") { it.sourceText }
    return mapOf("via" to "sourceRuns → Unicode scalar → boundsForRange → hitTest → ChapterCfiIndex.resolve",
        "sourceCoordinates" to "chapter-anchor-utf16", "expectedSourceText" to expectedSource,
        "actualSourceText" to actualSource, "sourceEqual" to (actualSource == expectedSource),
        "pages" to records, "firstFailure" to if (actualSource != expectedSource) mapOf(
            "kind" to "source-text", "expected" to expectedSource, "actual" to actualSource,
        ) else records.firstOrNull { it["passed"] != true },
        "passed" to (actualSource == expectedSource && records.all { it["passed"] == true }))
}

private data class SourceCell(val layoutRange: IntRange, val offset: Int, val point: DocumentPoint, val bounds: List<Rect>)

private class PagePositionProbe(private val page: ReaderPage, private val index: ChapterCfiIndex) {
    private val viewport = Rect(0f, 0f, page.viewportWidth.toFloat(), page.viewportHeight.toFloat())
    private val cells = page.lines.map(::sourceCells)

    fun record(pageIndex: Int): CaptureJson {
        val lines = page.lines.mapIndexed { lineIndex, line -> lineRecord(line, lineIndex) }
        val images = page.images.map { image ->
            val point = image.domPath?.let { DocumentPoint(it, null) }
            val rect = image.rect.intersect(viewport)
            val hit = if (rect.isEmpty) null else page.hitTest(rect.center, index)
            val markers = page.lines.flatMap { it.sourceMarkers }.filter {
                it.kind == ReaderSourceMarkerKind.Image && it.domPath == image.domPath
            }
            val bounds = markers.flatMap { page.boundsForRange(it.firstOffset, it.endOffset) }
            val inline = markers.any { it.endOffset > it.firstOffset }
            mapOf("anchorOffset" to image.anchorOffset, "expectedPoint" to point.record(), "cfi" to image.cfi,
                "rect" to rect.values(), "sourceMarkerRanges" to markers.map { listOf(it.firstOffset, it.endOffset) },
                "rangeBounds" to bounds.map(Rect::values), "actualHit" to hit.record(index),
                "passed" to (point != null && hit?.point == point && hit?.cfi?.let(index::resolve) == point &&
                    if (inline) rect in bounds else bounds.isEmpty()))
        }
        return mapOf("pageIndex" to pageIndex, "sourceRange" to listOf(page.firstOffset, page.endOffset),
            "lines" to lines, "images" to images, "firstFailure" to (lines + images).firstOrNull { it["passed"] != true },
            "passed" to (lines + images).all { it["passed"] == true })
    }

    private fun sourceCells(line: ReaderLine): List<SourceCell> = buildList {
        val text = line.textLayout.layoutInput.text.text
        for (run in line.sourceRuns) {
            var layout = run.layoutStart
            while (layout < run.layoutEnd) {
                val end = text.scalarEnd(layout)
                val delta = layout - run.layoutStart
                val offset = run.firstOffset + delta
                add(SourceCell(layout until end, offset, DocumentPoint(run.domPath, run.domStart + delta),
                    page.boundsForRange(offset, offset + end - layout)))
                layout = end
            }
        }
    }

    private fun lineRecord(line: ReaderLine, lineIndex: Int): CaptureJson {
        val scalars = cells[lineIndex].map { cell -> scalarRecord(cell, line.textLayout.layoutInput.text.text) }
        val generated = generatedRecords(line)
        val rubies = rubyRecords(line, lineIndex)
        val breaks = line.sourceMarkers.filter { it.kind == ReaderSourceMarkerKind.HardBreak }.map { marker ->
            val bounds = page.boundsForRange(marker.firstOffset, marker.endOffset)
            val point = marker.domPath?.let { DocumentPoint(it, marker.domStart) }
            val cfi = point?.let { index.pointAt(it.sourcePath, it.offset) }
            mapOf("sourceRange" to listOf(marker.firstOffset, marker.endOffset), "expectedPoint" to point.record(),
                "cfi" to cfi, "resolved" to cfi?.let(index::resolve).record(), "bounds" to bounds.map(Rect::values),
                "passed" to (bounds.isEmpty() && point != null && cfi?.let(index::resolve) == point))
        }
        val checks = scalars + generated + rubies + breaks
        return mapOf("lineIndex" to lineIndex, "writingMode" to line.writingMode.name, "rect" to line.rect.values(),
            "scalars" to scalars, "generated" to generated, "rubies" to rubies, "hardBreaks" to breaks,
            "sourceRuns" to line.sourceRuns.map { run -> mapOf("layoutRange" to listOf(run.layoutStart, run.layoutEnd),
                "sourceRange" to listOf(run.firstOffset, run.endOffset), "domPath" to run.domPath,
                "domRange" to listOf(run.domStart, run.domEnd), "aliases" to run.aliases.map {
                    mapOf("layoutOffset" to it.layoutOffset, "domPath" to it.domPath, "domRange" to listOf(it.domStart, it.domEnd))
                }) },
            "firstFailure" to checks.firstOrNull { it["passed"] != true }, "passed" to checks.all { it["passed"] == true })
    }

    private fun scalarRecord(cell: SourceCell, text: String): CaptureJson {
        val hit = cell.bounds.singleOrNull()?.let { page.hitTest(it.center, index) }
        val expectedCfi = index.pointAt(cell.point.sourcePath, cell.point.offset)
        return mapOf("layoutRange" to listOf(cell.layoutRange.first, cell.layoutRange.last + 1),
            "displayText" to text.substring(cell.layoutRange), "sourceRange" to listOf(cell.offset, cell.offset + cell.layoutRange.count()),
            "expectedPoint" to cell.point.record(), "expectedCfi" to expectedCfi,
            "expectedCfiResolved" to expectedCfi?.let(index::resolve).record(),
            "bounds" to cell.bounds.map(Rect::values), "actualHit" to hit.record(index),
            "passed" to (cell.bounds.size == 1 && hit?.offset == cell.offset && hit?.point == cell.point &&
                hit?.cfi?.let(index::resolve) == cell.point && expectedCfi?.let(index::resolve) == cell.point))
    }

    private fun generatedRecords(line: ReaderLine): List<CaptureJson> = buildList {
        val text = line.textLayout.layoutInput.text.text
        var layout = line.layoutStart
        while (layout < line.layoutEnd) {
            val end = text.scalarEnd(layout)
            if (text[layout] !in "\n\r\uFFFC" && line.sourceRuns.none { layout in it.layoutStart until it.layoutEnd } &&
                line.sourceMarkers.none { it.layoutOffset == layout }) {
                val rect = if (line.writingMode == CssWritingMode.HorizontalTb) {
                    line.textLayout.getBoundingBox(layout).translate(line.layoutOrigin)
                } else line.verticalGlyphs.firstOrNull { layout in it.layoutStart until it.layoutEnd }
                    ?.verticalPositionRect(layout, text) ?: Rect.Zero
                val visible = rect.intersect(line.rect).intersect(viewport)
                val hit = if (visible.isEmpty) null else page.hitTest(visible.center, index)
                add(mapOf("layoutRange" to listOf(layout, end), "displayText" to text.substring(layout, end),
                    "rect" to visible.values(), "expectedPoint" to null, "actualHit" to hit.record(index),
                    "passed" to (!visible.isEmpty && hit == null)))
            }
            layout = end
        }
    }

    private fun rubyRecords(line: ReaderLine, lineIndex: Int): List<CaptureJson> = line.verticalRubies.map { ruby ->
        val glyphs = ruby.glyphs.map { glyph -> annotationSample(glyph.rect) + mapOf(
            "annotationRange" to listOf(glyph.layoutStart, glyph.layoutEnd), "text" to glyph.layout.layoutInput.text.text) }
        rubyRecord(line, ruby.baseStart, ruby.baseEnd, glyphs)
    } + page.rubies.filter { it.lineIndex == lineIndex }.map { ruby ->
        val text = ruby.layout.layoutInput.text.text
        val glyphs = buildList {
            var offset = 0
            while (offset < text.length) {
                val end = text.scalarEnd(offset)
                add(annotationSample(ruby.layout.getBoundingBox(offset).translate(ruby.origin)) + mapOf(
                    "annotationRange" to listOf(offset, end), "text" to text.substring(offset, end)))
                offset = end
            }
        }
        rubyRecord(line, ruby.baseStart, ruby.baseEnd, glyphs)
    }

    private fun rubyRecord(line: ReaderLine, baseStart: Int, baseEnd: Int, glyphs: List<CaptureJson>): CaptureJson {
        val first = line.sourceRuns.firstOrNull { it.layoutStart < baseEnd && it.layoutEnd > baseStart }
        val last = line.sourceRuns.lastOrNull { it.layoutStart < baseEnd && it.layoutEnd > baseStart }
        val start = first?.let { DocumentPoint(it.domPath, it.domStart + (baseStart - it.layoutStart).coerceAtLeast(0)) }
        val end = last?.let { DocumentPoint(it.domPath,
            if (baseEnd >= it.layoutEnd) it.domEnd else it.domStart + baseEnd - it.layoutStart) }
        val cfi = start?.let { index.pointAt(it.sourcePath, it.offset) }
        val endCfi = end?.let { index.pointAt(it.sourcePath, it.offset) }
        return mapOf("sourceContract" to "annotation-display-only", "baseLayoutRange" to listOf(baseStart, baseEnd),
            "expectedBaseStart" to start.record(), "expectedBaseEnd" to end.record(),
            "baseCfi" to cfi, "baseEndCfi" to endCfi, "baseResolved" to cfi?.let(index::resolve).record(),
            "baseEndResolved" to endCfi?.let { index.resolve(it, preferPrevious = true) }.record(), "glyphs" to glyphs,
            "passed" to (start != null && end != null && cfi?.let(index::resolve) == start &&
                endCfi?.let { index.resolve(it, preferPrevious = true) } == end && glyphs.all { it["passed"] == true }))
    }

    /** 注音不创造来源；只有与既有正文/图片几何重叠时，采样才允许命中该真实来源。 */
    private fun annotationSample(rect: Rect): CaptureJson {
        val visible = rect.intersect(viewport)
        val point = visible.center
        val expected = if (visible.isEmpty) emptyList() else cells.flatten().filter { cell -> cell.bounds.any { it.contains(point) } }
            .map { it.point } + page.images.filter { it.rect.contains(point) }.mapNotNull { it.domPath?.let { path -> DocumentPoint(path, null) } }
        val hit = if (visible.isEmpty) null else page.hitTest(point, index)
        return mapOf("rect" to visible.values(), "expectedOverlappingBodyPoints" to expected.map { it.record() },
            "actualHit" to hit.record(index), "passed" to (!visible.isEmpty &&
                if (expected.isEmpty()) hit == null else hit?.point in expected && hit?.cfi?.let(index::resolve) == hit?.point))
    }
}

internal data class VerticalSessionTarget(
    val chapterIndex: Int, val cfi: String, val sourceLength: Int, val fontFaceCount: Int, val range: DocumentRange,
)

/** 选择实际多页竖排章的内部 scalar；与固定采集字体的页号无绑定。 */
internal fun verticalSessionTarget(chapter: EpubChapter, pages: List<ReaderPage>, fontFaceCount: Int): VerticalSessionTarget? {
    if (pages.size < 2) return null
    val runs = pages.flatMap { it.lines }.filter { it.writingMode != CssWritingMode.HorizontalTb }
        .flatMap { line -> line.sourceRuns.map { line to it } }
    val (line, run) = runs.getOrNull(runs.size * 2 / 3) ?: return null
    val text = line.textLayout.layoutInput.text.text
    var layout = (run.layoutStart + run.layoutEnd) / 2
    if (text[layout].isLowSurrogate()) layout--
    val point = DocumentPoint(run.domPath, run.domStart + layout - run.layoutStart)
    val end = point.copy(offset = checkNotNull(point.offset) + text.scalarEnd(layout) - layout)
    val cfi = ChapterCfiIndex(chapter).pointAt(point.sourcePath, point.offset) ?: return null
    return VerticalSessionTarget(chapter.spineIndex, cfi, pages.sumOf { it.sourceText.length }, fontFaceCount, DocumentRange(point, end))
}

internal suspend fun captureVerticalReaderSession(
    book: EpubBook, target: VerticalSessionTarget, viewport: IntSize, style: CssReaderStyle, context: Context,
): CaptureJson = if (target.fontFaceCount == 0) {
    VerticalReaderSessionProbe(book, target, viewport to style, context).run()
} else mapOf("passed" to false, "status" to "unsupported", "bookFontFaceCount" to target.fontFaceCount,
    "reason" to "系统字体会话探针只适用于没有书内 font-face 的样本")

internal suspend fun attachVerticalReaderSession(
    book: EpubBook, target: VerticalSessionTarget?, records: List<CaptureJson>,
    settings: Pair<IntSize, CssReaderStyle>, context: Context,
): List<CaptureJson> {
    if (target == null) return records
    val session = captureVerticalReaderSession(book, target, settings.first, settings.second, context)
    return records.mapIndexed { index, record ->
        if (index != target.chapterIndex) record else {
            @Suppress("UNCHECKED_CAST")
            val position = record.getValue("positionProbe") as CaptureJson
            record + mapOf("positionProbe" to (position + mapOf("sessionReflow" to session,
                "firstFailure" to (position["firstFailure"] ?: session.takeIf { it["passed"] != true }),
                "passed" to (position["passed"] == true && session["passed"] == true))))
        }
    }
}

private class VerticalReaderSessionProbe(
    private val book: EpubBook, private val target: VerticalSessionTarget,
    private val settings: Pair<IntSize, CssReaderStyle>, context: Context,
) {
    private val fonts = BookFonts { null }
    private val resolver = createFontFamilyResolver(context)
    private val measurer = TextMeasurer(resolver, Density(1f, 1f), LayoutDirection.Ltr)
    private val chapter = book.loadChapter(target.chapterIndex)
    private val index = ChapterCfiIndex(chapter)
    private val saved = mutableListOf<String>()
    private val stageNames = listOf("initial-anchor", "width-change", "font-size-change", "restore-cfi-and-settings")

    suspend fun run(): CaptureJson {
        val job = Job(currentCoroutineContext()[Job])
        val reader = ReaderSession(book, { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() },
            fonts, lazyOf(resolver), CoroutineScope(currentCoroutineContext() + job), target.cfi, saved::add)
        val records = mutableListOf<CaptureJson>()
        try {
            var previous: ReaderPage? = null
            for (stage in stageNames.indices) {
                configure(reader, stage)
                val ready = awaitSession(reader)
                records += stageRecord(reader, stage, ready, previous)
                previous = reader.currentPage
            }
        } finally {
            // 与正式关书一致：先结束并等待分页任务，再关闭其共享字体。
            job.cancelAndJoin()
            fonts.close()
        }
        return mapOf("via" to "ReaderSession.setViewport/restoreCfi → actual currentPage + complete last-page marker",
            "fontSource" to "Android 系统 resolver；BookFonts { null }；没有书内 font-face",
            "fixedCaptureFontUsed" to false, "bookFontFaceCount" to target.fontFaceCount,
            "progressStorage" to "仅隔离内存回调，未写正式阅读进度", "savedPositions" to saved,
            "anchorCfi" to target.cfi, "expectedPoint" to target.range.start.record(), "stages" to records,
            "tasksJoinedBeforeFontsClosed" to true, "firstFailure" to records.firstOrNull { it["passed"] != true },
            "passed" to records.all { it["passed"] == true })
    }

    private fun configure(reader: ReaderSession, stage: Int) {
        val (viewport, style) = stageSettings(stage)
        reader.setViewport(viewport, measurer, style)
        if (stage == 3) reader.restoreCfi(target.cfi)
    }

    private fun stageSettings(stage: Int): Pair<IntSize, CssReaderStyle> {
        val (viewport, style) = settings
        val wider = IntSize(viewport.width + maxOf(24, viewport.width / 5), viewport.height)
        return when (stage) {
            1 -> wider to style
            2 -> wider to style.copy(fontSize = (style.fontSize ?: 18f) + 2f)
            else -> settings
        }
    }

    /** 由 Snapshot 写入唤醒；末页入口自身要求 complete，超时只记失败，不以延时替代完成。 */
    private suspend fun awaitSession(reader: ReaderSession): Boolean {
        val updates = Channel<Unit>(Channel.CONFLATED)
        val observer = Snapshot.registerGlobalWriteObserver { updates.trySend(Unit) }
        return try {
            withTimeoutOrNull(30_000) {
                var ready = false
                while (!ready && !reader.currentChapterFailed) {
                    Snapshot.sendApplyNotifications()
                    ready = reader.currentPage != null && reader.pageAt(PageTarget(target.chapterIndex, null)) != null &&
                        reader.currentCfi == target.cfi && reader.isCfiOnCurrentPage(target.cfi)
                    if (!ready && !reader.currentChapterFailed) updates.receive()
                }
                ready
            } ?: false
        } finally {
            observer.dispose()
            updates.close()
        }
    }

    private fun stageRecord(reader: ReaderSession, stage: Int, ready: Boolean, previous: ReaderPage?): CaptureJson {
        val page = reader.currentPage
        val last = reader.pageAt(PageTarget(target.chapterIndex, null))
        val bounds = page?.boundsForDocumentRange(target.range).orEmpty()
        val hits = bounds.map { page?.hitTest(it.center, index) }
        val anchorPassed = bounds.size == 1 && hits.singleOrNull()?.point == target.range.start &&
            hits.singleOrNull()?.cfi?.let(index::resolve) == target.range.start
        val sameCfi = reader.currentCfi == target.cfi && reader.currentCfi?.let(index::resolve) == target.range.start
        val (viewport, style) = stageSettings(stage)
        val viewportApplied = page?.viewportWidth == viewport.width && page?.viewportHeight == viewport.height
        val fontSize = anchorFontSize(page)
        val previousFontSize = anchorFontSize(previous)
        val fontApplied = when (stage) {
            2 -> fontSize != null && previousFontSize != null && fontSize > previousFontSize
            3 -> fontSize != null && previousFontSize != null && fontSize < previousFontSize
            else -> true
        }
        return mapOf("stage" to stageNames[stage], "readyBeforeTimeout" to ready, "chapterIndex" to reader.currentChapterIndex,
            "currentCfi" to reader.currentCfi, "resolved" to reader.currentCfi?.let(index::resolve).record(),
            "sameAnchorCfi" to sameCfi, "isCfiOnCurrentPage" to reader.isCfiOnCurrentPage(target.cfi),
            "chapterFailed" to reader.currentChapterFailed, "completeLastPageAvailable" to (last != null),
            "pageIdentity" to page?.let(System::identityHashCode), "previousPageIdentity" to previous?.let(System::identityHashCode),
            "newPageInstance" to (page != null && page !== previous),
            "requestedViewport" to listOf(viewport.width, viewport.height), "viewportApplied" to viewportApplied,
            "requestedFontSize" to style.fontSize, "anchorFontSize" to fontSize, "previousAnchorFontSize" to previousFontSize,
            "fontSizeChangeApplied" to fontApplied,
            "viewport" to page?.let { listOf(it.viewportWidth, it.viewportHeight) },
            "measuredFontSizes" to page?.lines?.flatMap { line ->
                if (line.verticalGlyphs.isEmpty()) listOf(line.textLayout.layoutInput.style.fontSize.value)
                else line.verticalGlyphs.map { it.layout.layoutInput.style.fontSize.value }
            }?.distinct(),
            "sourceRange" to page?.let { listOf(it.firstOffset, it.endOffset) }, "sourceText" to page?.sourceText,
            "pageStartCfi" to page?.firstCfi, "pageEndCfi" to page?.endCfi,
            "lastPageSourceRange" to last?.let { listOf(it.firstOffset, it.endOffset) },
            "anchorBounds" to bounds.map(Rect::values), "anchorHits" to hits.map { it.record(index) }, "anchorPassed" to anchorPassed,
            "passed" to (ready && sameCfi && anchorPassed && viewportApplied && fontApplied && page != null && page !== previous && last != null &&
                !reader.currentChapterFailed && reader.isCfiOnCurrentPage(target.cfi)))
    }

    private fun anchorFontSize(page: ReaderPage?): Float? {
        val point = target.range.start
        for (line in page?.lines.orEmpty()) {
            val run = line.sourceRuns.firstOrNull {
                it.domPath == point.sourcePath && point.offset != null && point.offset in it.domStart until it.domEnd
            } ?: continue
            val layout = run.layoutStart + checkNotNull(point.offset) - run.domStart
            return line.verticalGlyphs.firstOrNull { layout in it.layoutStart until it.layoutEnd }
                ?.layout?.layoutInput?.style?.fontSize?.value ?: line.textLayout.layoutInput.style.fontSize.value
        }
        return null
    }
}

private fun String.scalarEnd(offset: Int): Int = offset + if (this[offset].isHighSurrogate() && getOrNull(offset + 1)?.isLowSurrogate() == true) 2 else 1

private fun Rect.values(): List<Float> = listOf(left, top, width, height)

private fun DocumentPoint?.record(): CaptureJson? = this?.let { mapOf("domPath" to sourcePath, "offset" to offset) }

private fun ReaderPageHit?.record(index: ChapterCfiIndex): CaptureJson? = this?.let {
    mapOf("offset" to offset, "point" to point.record(), "cfi" to cfi, "resolved" to cfi?.let(index::resolve).record(), "rect" to rect.values())
}
