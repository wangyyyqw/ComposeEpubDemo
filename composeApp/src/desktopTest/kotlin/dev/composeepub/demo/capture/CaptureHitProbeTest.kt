package dev.composeepub.demo.capture

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.CssViewport
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.prepareStyledChapter
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.EpubLink
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderPaintStep
import dev.composeepub.demo.layout.ScrollChapterLayout
import dev.composeepub.demo.layout.ScrollPageSegment
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.justifyGraphemeBoundaries
import dev.composeepub.demo.layout.sourceBoundary
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.DocumentRange
import dev.composeepub.demo.position.ReaderPageHit
import dev.composeepub.demo.position.boundsForDocumentRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.localPoint
import dev.composeepub.demo.position.positionLines
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.position.verticalPositionRect
import dev.composeepub.demo.position.visualBounds
import java.io.File
import java.util.Locale
import kotlin.test.Test
import okio.Path.Companion.toPath

class CaptureHitProbeTest {
    @Test
    fun `逐页采集命中原文链接与滚动位置`() {
        val inputs = System.getenv("COMPOSE_EPUB_HIT_INPUTS") ?: return
        val output = File(requireEnv("COMPOSE_EPUB_HIT_OUT"))
        val size = IntSize(requireEnv("COMPOSE_EPUB_HIT_WIDTH").toInt(), requireEnv("COMPOSE_EPUB_HIT_HEIGHT").toInt())
        val style = CssReaderStyle(fontSize = requireEnv("COMPOSE_EPUB_HIT_FONT_SIZE").toFloat(), lineHeightMultiplier = 1.6f)
        val fonts = CaptureFonts(File(requireEnv("COMPOSE_EPUB_CAPTURE_FONTS")))
        val locale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
            val measurer = TextMeasurer(fonts.resolver, cssDensity, LayoutDirection.Ltr)
            val config = HitProbeConfig(size, style, measurer)
            val cases = inputs.lineSequence().filter(String::isNotBlank).map { path ->
                captureHitBook(File(path), fonts, config)
            }.toList()
            require(cases.isNotEmpty()) { "没有需要采集的 EPUB" }
            output.writeText(encodeJson(mapOf("schemaVersion" to 1, "unit" to "css-px / dom-utf16",
                "config" to mapOf("width" to size.width, "height" to size.height, "fontSize" to style.fontSize,
                    "lineHeight" to 1.6f, "fonts" to fonts.records), "cases" to cases,
                "controls" to listOf(captureLinkControl(fonts, config)))) + "\n")
        } finally {
            fonts.close()
            Locale.setDefault(locale)
        }
    }
}

private fun requireEnv(name: String): String = checkNotNull(System.getenv(name)) { "缺少采集参数 $name" }

private data class HitProbeConfig(val size: IntSize, val style: CssReaderStyle, val measurer: TextMeasurer)

private fun captureHitBook(file: File, fonts: CaptureFonts, config: HitProbeConfig): CaptureJson {
    val book = EpubBook.open(file.absolutePath.toPath())
    return try {
        mapOf("name" to file.nameWithoutExtension, "chapters" to captureHitChapters(book, fonts, config))
    } finally {
        book.close()
    }
}

private fun captureHitChapters(book: EpubBook, fonts: CaptureFonts, config: HitProbeConfig): List<CaptureJson> {
    fonts.requests.clear()
    return book.chapters.indices.map { index ->
        val chapter = book.loadChapter(index)
        val styled = prepareStyledChapter(chapter, readerStyle = config.style, baseFontSize = 16f,
            baseLineHeight = null, loadResource = book::readResource, popupContext = null,
            checkCancellation = {}, viewport = CssViewport(config.size))
        val projected = captureProjectedChapter(styled)
        // 正文投影复制根盒，补回附在原根上的指针排除路径，与正式会话分页输入一致。
        val excluded = styled.root.excludedPointerPaths
        projected.root.excludedPointerPaths = excluded
        fonts.withChapter(styled, book::readFont) { resolve ->
            val pages = book.paginateCaptureChapter(chapter, projected, config.size, config.measurer, resolve)
            ChapterHitProbe(chapter, ChapterTextCoordinates(chapter, projected.root), pages, excluded).capture()
        }
    }
}

/** 原例没有链接时，也用正式分页和命中走过可点、拒绝与裁剪三条路径。 */
private fun captureLinkControl(fonts: CaptureFonts, config: HitProbeConfig): CaptureJson {
    val prose = "continuous link text ".repeat(180).trimEnd()
    val body = "<p id='target'>链接目标</p><p class='protected'><a href='#target'>不可点击</a></p>" +
        "<p class='masked'><a href='#target'>不可见</a></p><p class='shift'><a href='#target'>$prose</a></p>"
    val css = "html,body,p{margin:0;padding:0;font:16px/20px monospace}" +
        ".protected a{pointer-events:none}.masked{clip-path:inset(0 100% 0 0)}" +
        ".shift{transform:translateX(5px);clip-path:inset(0 8px 0 0)}" +
        "a{background:#ffffa0;text-decoration:underline}"
    lateinit var chapters: List<CaptureJson>
    withEpubBook(progressBookEntries(listOf(body), css)) { book -> chapters = captureHitChapters(book, fonts, config) }
    return mapOf("name" to "transformed-link-and-pointer-events", "chapters" to chapters)
}

private class ChapterHitProbe(
    private val chapter: EpubChapter, private val coordinates: ChapterTextCoordinates, private val pages: List<ReaderPage>,
    private val excluded: Set<List<Int>>,
) {
    private val cfi = ChapterCfiIndex(chapter)
    private val pageIndex = ChapterPageIndex(chapter, pages)
    private val scroll = ScrollChapterLayout.fromPages(chapter.spineIndex, pages)
    private val scrollIndex = ChapterScrollIndex(chapter, scroll, cfi)
    private val sampledLinks = mutableSetOf<List<Int>>()
    private val linkIndex = chapter.links.associateBy { it.sourcePath }

    fun capture(): CaptureJson = mapOf(
        "index" to chapter.spineIndex,
        "path" to chapter.path,
        "declaredLinks" to chapter.links.size,
        "pages" to pages.mapIndexed(::capturePage),
        "uncoveredLinks" to chapter.links.filterNot { it.sourcePath in sampledLinks }.map { link ->
            mapOf("link" to link.record(), "reason" to "no-direct-visible-candidate")
        },
    )

    private fun capturePage(index: Int, page: ReaderPage): CaptureJson {
        val candidates = page.candidates(linkIndex)
        val segment = scroll.segmentAt(index)
        val scrollCandidates = segment?.content?.candidates(linkIndex).orEmpty()
        val targets = scrollCandidates.groupBy(Candidate::identity)
        val selected = candidates.selectSamples()
        return mapOf("page" to index, "offsets" to listOf(page.firstOffset, page.endOffset),
            "firstCfi" to page.firstCfi, "endCfi" to page.endCfi,
            "scrollSlice" to segment?.let { mapOf("chapterTop" to scroll.offsetOfPage(index), "extent" to it.extent,
                "topCfi" to scrollIndex.cfiAt(index, 0f)) },
            "candidateCount" to candidates.size, "visibleCandidateCount" to candidates.count { it.point != null },
            "uncovered" to buildList {
                if (selected.none { it.kind == "text" && it.point != null }) add("no-visible-text-sample")
                if (selected.none { it.link != null && it.point != null }) add("no-visible-link-sample")
                if (segment == null) add("no-scroll-slice")
                if (page.galleries.isNotEmpty()) add("nested-gallery-not-probed")
            }, "samples" to selected.map { candidate ->
                val expected = candidate.identity.range
                val start = cfi.pointAt(expected.start.sourcePath, expected.start.offset)
                val end = if (candidate.kind == "text") cfi.rangeAt(expected.start, expected.end) else null
                val paged = checkHit(page, candidate)
                if (candidate.point != null) candidate.link?.let { sampledLinks += it.sourcePath }
                val scrollTarget = targets[candidate.identity]?.firstOrNull { it.point != null }
                mapOf("kind" to candidate.kind, "source" to expected.start.sourcePath, "domStart" to expected.start.offset,
                    "domEnd" to expected.end.offset, "cfi" to start, "rangeCfi" to end,
                    "rangeRoundTrip" to if (candidate.kind == "text") end?.let { cfi.resolveRange(it) == expected } == true else null,
                    "link" to candidate.link?.record(), "paged" to paged,
                    "scroll" to checkScroll(segment, scrollTarget, start))
            }) + if (page.paintGroups.any { it.clipPath != null } || segment?.content?.paintGroups?.any { it.clipPath != null } == true) {
            mapOf("clipProbes" to mapOf("paged" to clipProbes(page, candidates),
                "scroll" to segment?.let { clipProbes(it.content, scrollCandidates) }.orEmpty()))
        } else emptyMap()
    }

    private fun clipProbes(page: ReaderPage, candidates: List<Candidate>): List<CaptureJson> = buildList {
        for ((id, groupCandidates) in candidates.filter { it.kind == "text" && !it.local.isEmpty }.groupBy { it.group }) {
            val chain = generateSequence(id?.let(page.paintPlan::group)) { it.group.parentId?.let(page.paintPlan::group) }.toList()
            val clip = chain.firstOrNull { it.group.clipPath != null } ?: continue
            for ((path, glyphs) in groupCandidates.groupBy { it.identity.range.start.sourcePath }) {
                var node: EpubNode? = chapter.root
                for (index in path) node = (node as? EpubElement)?.children?.getOrNull(index)
                val sourceText = (node as? EpubText)?.text ?: continue
                // 长链接只取首尾及中间均匀分布的字形；短文本保留每一个字形。
                val selected = if (glyphs.size <= 8) glyphs else (0..7).map { glyphs[it * glyphs.lastIndex / 7] }
                for (glyph in selected) {
                    val range = glyph.identity.range
                    val start = checkNotNull(range.start.offset)
                    val end = checkNotNull(range.end.offset)
                    add(mapOf("source" to path, "domStart" to start, "domEnd" to end,
                        "text" to sourceText.substring(start, end), "cfi" to cfi.pointAt(path, start),
                        "localBounds" to glyph.local.record(), "clipGroup" to clip.group.id,
                        "borderBox" to clip.group.borderBox.record(), "points" to clipPoints(page, chain, glyph.local)))
                }
            }
        }
    }

    private fun clipPoints(page: ReaderPage, chain: List<ReaderPaintStep.Group>, local: Rect): List<CaptureJson> = buildList {
        // 不查询裁剪后的选区或轮廓。仅施加各组变换，将字形原框的内点送入独立的真实命中入口。
        for (fy in listOf(.1f, .5f, .9f)) for (fx in listOf(.1f, .5f, .9f)) {
            val localPoint = Offset(local.left + local.width * fx, local.top + local.height * fy)
            val point = chain.fold(localPoint) { position, step -> step.matrix?.map(position) ?: position }
            val hit = page.hitTest(point, cfi)
            add(mapOf("point" to listOf(point.x, point.y),
                "actual" to hit?.let { it.record(coordinates.nearestLink(it.point.sourcePath)) },
                "cfiRoundTrip" to (hit != null && hit.cfi?.let { cfi.resolve(it) } == hit.point)))
        }
    }

    private fun checkScroll(segment: ScrollPageSegment?, candidate: Candidate?, expectedCfi: String?): CaptureJson {
        val position = expectedCfi?.let { scrollIndex.positionForCfi(it, allowNearest = false) }
        val result = when {
            segment == null -> uncovered("no-scroll-slice")
            candidate == null -> uncovered("same-source-has-no-visible-scroll-probe")
            else -> checkHit(segment.content, candidate)
        }
        return result + mapOf("anchor" to position?.let {
            mapOf("page" to it.pageIndex, "offset" to it.offset, "extent" to it.extent,
                "chapterOffset" to scroll.offsetOfPage(it.pageIndex) + it.offset,
                "viewportCfi" to scrollIndex.cfiAt(it.pageIndex, it.offset))
        })
    }

    private fun checkHit(page: ReaderPage, candidate: Candidate): CaptureJson {
        val point = candidate.point ?: return uncovered("outside-visible-clip-or-no-inner-point")
        val range = candidate.identity.range
        val hit = page.hitTest(point, cfi)
        val link = hit?.let { coordinates.nearestLink(it.point.sourcePath) }
        val actualCfi = hit?.cfi
        val roundTrip = hit != null && actualCfi != null && cfi.resolve(actualCfi) == hit.point
        val cfiPage = actualCfi?.let(pageIndex::pageForCfi)
        val selection = if (candidate.kind == "text") page.boundsForDocumentRange(range) else listOf(candidate.visible)
        val selectionContainsPoint = selection.any { it.contains(point) }
        val samePoint = hit?.point?.let { range.contains(it) } == true
        val sameSource = hit?.point?.sourcePath == range.start.sourcePath
        val sameLink = candidate.link?.sourcePath == link?.sourcePath && candidate.link?.href == link?.href &&
            candidate.link?.kind == link?.kind
        val pointerExcluded = range.start.sourcePath in excluded
        val pointerProjected = range.start.sourcePath in page.excludedPointerPaths
        val (status, reason) = when {
            pointerExcluded != pointerProjected -> "mismatch" to "pointer-projection-mismatch"
            pointerExcluded && !sameSource -> "rejected" to "pointer-events"
            pointerExcluded -> "mismatch" to "pointer-events-returned-excluded-source"
            hit == null -> "mismatch" to "visible-point-returned-no-hit"
            !samePoint -> "mismatch" to "different-source"
            !sameLink -> "mismatch" to "different-link"
            !roundTrip -> "mismatch" to "cfi-did-not-resolve-to-hit"
            cfiPage == null -> "mismatch" to "cfi-has-no-page"
            !selectionContainsPoint -> "mismatch" to "selection-excludes-hit-point"
            else -> "hit" to null
        }
        return mapOf("status" to status, "reason" to reason, "point" to listOf(point.x, point.y),
            "bounds" to candidate.visible.record(), "selection" to selection.map { it.record() },
            "localBounds" to candidate.local.record(),
            "localCenterHitsSameRange" to if (candidate.group == null) null else
                (page.hitTest(candidate.local.center, cfi)?.point?.let(range::contains) == true),
            "actual" to hit?.record(link), "cfiRoundTrip" to roundTrip, "pointerExcluded" to pointerExcluded,
            "pointerProjected" to pointerProjected,
            "cfiPage" to cfiPage)
    }
}

private data class ProbeIdentity(val kind: String, val range: DocumentRange)

private data class Candidate(
    val identity: ProbeIdentity, val link: EpubLink?, val visible: Rect, val point: Offset?,
    val local: Rect, val group: Int?,
) {
    val kind get() = identity.kind
}

private fun ReaderPage.candidates(links: Map<List<Int>, EpubLink>): List<Candidate> = buildList {
    val viewport = Rect(0f, 0f, viewportWidth.toFloat(), viewportHeight.toFloat())
    fun append(kind: String, range: DocumentRange, local: Rect, group: Int?) {
        val screen = visualBounds(local, group).intersect(viewport).takeUnless { it.isEmpty } ?: Rect.Zero
        val point = interiorProbe(screen) { candidate ->
            val projected = localPoint(candidate, group)
            projected.isSpecified && local.contains(projected)
        }
        val path = range.start.sourcePath
        val link = (path.size downTo 1).firstNotNullOfOrNull { links[path.take(it)] }
        add(Candidate(ProbeIdentity(kind, range), link, screen, point, local, group))
    }
    for (line in positionLines()) line.glyphSamples { range, local -> append("text", range, local, line.paintGroupId) }
    for (image in images) image.domPath?.let { path ->
        val point = DocumentPoint(path, null)
        append("image", DocumentRange(point, point), image.contentRect, image.paintGroupId)
    }
    for (box in inlineBoxes) if (!box.hasContent) box.domPath?.let { path ->
        val point = DocumentPoint(path, null)
        append("inline-box", DocumentRange(point, point), box.rect, box.paintGroupId)
    }
}

private fun ReaderLine.glyphSamples(visit: (DocumentRange, Rect) -> Unit) {
    val text = textLayout.layoutInput.text.text
    val fragment = text.substring(layoutStart, layoutEnd)
    val boundaries = justifyGraphemeBoundaries(fragment) {}
    for (run in sourceRuns) {
        val offsets = boundaries.zipWithNext().filter { (start, end) ->
            layoutStart + start >= run.layoutStart && layoutStart + end <= run.layoutEnd &&
                fragment.substring(start, end).any { !it.isWhitespace() && it != '\uFFFC' }
        }
        for ((start, end) in offsets) {
            val from = layoutStart + start
            val until = layoutStart + end
            val first = run.sourceBoundary(from)
            val last = run.sourceBoundary(until, ceiling = true)
            if (first >= last) continue
            val bounds = if (writingMode == CssWritingMode.HorizontalTb) {
                textLayout.getBoundingBox(from).translate(layoutOrigin)
            } else {
                val glyph = verticalGlyphs.firstOrNull { from in it.layoutStart until it.layoutEnd } ?: continue
                glyph.verticalPositionRect(from, text)
            }
            val range = DocumentRange(DocumentPoint(run.domPath, run.domStart + first),
                DocumentPoint(run.domPath, if (last == run.endOffset - run.firstOffset) run.domEnd else run.domStart + last))
            val local = bounds.intersect(rect)
            visit(range, verticalFragment?.clip?.let(local::intersect) ?: local)
        }
    }
}

private fun interiorProbe(rect: Rect, accepts: (Offset) -> Boolean): Offset? {
    if (rect.isEmpty || !rect.width.isFinite() || !rect.height.isFinite()) return null
    for (y in listOf(.5f, .25f, .75f)) for (x in listOf(.5f, .25f, .75f)) {
        val point = Offset(rect.left + rect.width * x, rect.top + rect.height * y)
        if (accepts(point)) return point
    }
    return null
}

private fun List<Candidate>.selectSamples(): List<Candidate> = buildList {
    // 同一页的各个绘制组可能有不同的变换，按组取样避免中间的旋转或缩放块被跳过。
    val groups = this@selectSamples.groupBy { it.link?.sourcePath ?: (it.kind to it.group) }
    for (group in groups.values) {
        val visible = group.filter { it.point != null }
        if (visible.isEmpty()) add(group.first())
        else {
            listOf(0, visible.lastIndex / 2, visible.lastIndex).distinct().forEach { add(visible[it]) }
            group.firstOrNull { it.point == null }?.let(::add)
        }
    }
}

private fun DocumentRange.contains(point: DocumentPoint): Boolean {
    if (point.sourcePath != start.sourcePath) return false
    val offset = point.offset ?: return start.offset == null
    val first = start.offset ?: return false
    val last = end.offset ?: return false
    return offset in first until last
}

private fun uncovered(reason: String): CaptureJson = mapOf("status" to "uncovered", "reason" to reason)

private fun EpubLink.record(): CaptureJson = mapOf("source" to sourcePath, "href" to href, "kind" to kind.name)

private fun ReaderPageHit.record(link: EpubLink?): CaptureJson = mapOf("source" to point.sourcePath, "offset" to point.offset,
    "cfi" to cfi, "bounds" to rect.record(), "link" to link?.record())

private fun Rect.record(): List<Float> = listOf(left, top, right, bottom)
