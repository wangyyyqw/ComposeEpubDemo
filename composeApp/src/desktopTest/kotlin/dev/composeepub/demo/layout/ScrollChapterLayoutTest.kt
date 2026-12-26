package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import dev.composeepub.demo.css.CssBorderSide
import dev.composeepub.demo.css.CssBorderStyle
import dev.composeepub.demo.css.CssBorders
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubLayoutExtension
import dev.composeepub.demo.epub.EpubLayoutType
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.DocumentPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ScrollChapterLayoutTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `单调页的行间隙和下沿选择下一行且页尾同顶部保留首个来源`() {
        val (chapter, page) = anchorPage(listOf(0f to 10f, 20f to 30f, 35f to 45f, 35f to 50f))
        val index = ChapterScrollIndex(chapter, ScrollChapterLayout.fromPages(0, listOf(page)))
        val checks = mapOf(0f to 0, 9.99f to 0, 10f to 1, 19.99f to 1,
            30f to 2, 45f to 3, 49.99f to 3, 50f to 2, 100f to 2)
        for ((offset, line) in checks) {
            assertEquals(assertNotNull(page.lines[line].firstCfi), index.cfiAt(0, offset), "偏移 $offset")
        }
        assertNull(index.cfiAt(0, Float.NaN))
    }

    @Test
    fun `非单调混排按实际可见高度选源且不误用普通页顺序`() {
        val cases = listOf(
            listOf(20f to 40f, 0f to 30f, 10f to 35f, 30f to 50f) to mapOf(0f to 1, 30f to 2, 35f to 0, 40f to 3),
            listOf(0f to 40f, 10f to 15f, 20f to 25f, 30f to 50f) to mapOf(0f to 0, 20f to 0, 39f to 0, 40f to 3),
        )
        for ((ranges, checks) in cases) {
            val (chapter, page) = anchorPage(ranges)
            val index = ChapterScrollIndex(chapter, ScrollChapterLayout.fromPages(0, listOf(page)))
            for ((offset, line) in checks) {
                assertEquals(assertNotNull(page.lines[line].firstCfi), index.cfiAt(0, offset), "行框 $ranges，偏移 $offset")
            }
        }
    }

    @Test
    fun `增量替换末片同步更新二分边界并保留末端并列顺序`() {
        val (chapter, page) = anchorPage(listOf(0f to 10f, 20f to 30f, 35f to 45f, 35f to 50f), tailTrim = 8f)
        val scroll = ScrollChapterLayout.fromPages(0, listOf(page))
        val index = ChapterScrollIndex(chapter, scroll)
        val earlier = assertNotNull(page.lines[2].firstCfi)
        val last = assertNotNull(page.lines[3].firstCfi)
        assertEquals(earlier, index.cfiAt(0, 51f))
        val changed = scroll.appendPublished(listOf(page, page))
        assertEquals(0, changed)
        index.updateFrom(changed)
        assertEquals(last, index.cfiAt(0, 51f))
        assertEquals(earlier, index.cfiAt(0, 58f))
    }

    @Test
    fun `分页追加跨空页只调整原末片且接缝和来源与完整排版一致`() {
        val chapter = chapter("p {margin:0;font-size:16px;line-height:40px}") {
            listOf(EpubElement("p", emptyMap(), listOf(EpubText("滚动😀正文与接缝".repeat(40)))))
        }
        val pages = paginate(chapter, 105, 105)
        val empty = ReaderPage(0, chapter.path, 105, 105, 0, 0, "", null, null,
            emptyList(), emptyList(), emptyList(), emptyList())
        val input = listOf(empty, pages[0], pages[1], empty) + pages.drop(2)
        val layout = ScrollChapterLayout.fromPages(0, input.take(3))
        val index = ChapterScrollIndex(chapter, layout)
        val first = assertNotNull(layout.segmentAt(1))
        val tail = assertNotNull(layout.segmentAt(2))
        assertEquals(2, layout.appendPublished(input.take(4)))
        assertSame(tail, layout.segmentAt(2))
        index.updateFrom(layout.appendPublished(input))
        assertSame(first, layout.segmentAt(1))
        assertNull(layout.segmentAt(0))
        assertNull(layout.segmentAt(3))
        assertEquals(layout.offsetOfPage(3), layout.offsetOfPage(4))
        assertEquals(4, layout.pageAtOffset(layout.offsetOfPage(4)))
        assertTrue(assertNotNull(layout.segmentAt(2)).extent > tail.extent)
        val full = ScrollChapterLayout.fromPages(0, input)
        val expected = ChapterScrollIndex(chapter, full)
        assertEquals(full.extent, layout.extent)
        for (segment in full.segments) {
            val page = segment.pageIndex
            val actual = assertNotNull(layout.segmentAt(page))
            assertEquals(segment.extent, actual.extent)
            assertEquals(segment.content.lines, actual.content.lines)
            assertEquals(full.offsetOfPage(page), layout.offsetOfPage(page))
            val cfi = assertNotNull(expected.cfiAt(page, 0f))
            assertEquals(cfi, index.cfiAt(page, 0f))
            assertEquals(expected.positionForCfi(cfi), index.positionForCfi(cfi))
        }
    }

    @Test
    fun `连续切片复用分页行并在接缝恢复基线间距`() {
        val chapter = chapter("p { margin:0; font-size:16px; line-height:40px }") {
            listOf(EpubElement("p", emptyMap(), listOf(EpubText("A sentence with enough words to wrap over many pages. ".repeat(12)))))
        }
        val pages = paginate(chapter, width = 105, height = 105)
        assertTrue(pages.size > 1)
        val scroll = ScrollChapterLayout.fromPages(chapter.spineIndex, pages)
        assertEquals(pages.map { it.lines.map { line -> line.layoutStart to line.layoutEnd } },
            scroll.segments.map { it.content.lines.map { line -> line.layoutStart to line.layoutEnd } })
        val seam = scroll.segments.zipWithNext().first { (first, second) ->
            first.content.lines.isNotEmpty() && second.content.lines.isNotEmpty()
        }
        val (first, second) = seam
        val previousBaseline = scroll.offsetOfPage(first.pageIndex) + first.content.lines.last().baseline
        val nextBaseline = scroll.offsetOfPage(second.pageIndex) + second.content.lines.first().baseline
        assertEquals(40f, nextBaseline - previousBaseline, 0.05f)
        assertTrue(scroll.segments.all { it.content.chapterPath == chapter.path })
    }

    @Test
    fun `滚动切片同时平移边框及表格分片裁剪下沿`() {
        val chapter = chapter("p{margin:0;line-height:40px}") {
            listOf(EpubElement("p", emptyMap(), listOf(EpubText("word ".repeat(80)))))
        }
        val side = CssBorderSide(1f, CssBorderStyle.Solid, 0xFF666666u)
        val border = ReaderBorder(CssBorders(side, side, side, side),
            Rect(0f, 10f, 80f, 80.75f), true, true, tableCell = true, clipBottom = 80.75f, decorationClip = Rect(0f, 10f, 105f, 80.75f))
        val pages = paginate(chapter, 105, 105).map { page -> ReaderPage(
            spineIndex = page.spineIndex, chapterPath = page.chapterPath,
            viewportWidth = page.viewportWidth, viewportHeight = page.viewportHeight,
            firstOffset = page.firstOffset, endOffset = page.endOffset, sourceText = page.sourceText,
            firstCfi = page.firstCfi, endCfi = page.endCfi,
            lines = page.lines.map { it.copy(textTopTrim = 3.25f) },
            images = emptyList(), backgrounds = listOf(ReaderBackground(Color.Red, border.rect,
                decorationClip = border.decorationClip)), textSlices = emptyList(), borders = listOf(border),
        ) }
        assertTrue(pages.size > 1)
        val segments = ScrollChapterLayout.fromPages(chapter.spineIndex, pages).segments
        for ((index, segment) in segments.withIndex()) {
            val shift = if (index == 0) 0f else 3.25f
            val actual = segment.content.borders.single()
            assertEquals(border.rect.bottom + shift, actual.rect.bottom)
            assertEquals(border.clipBottom!! + shift, actual.clipBottom)
            assertEquals(border.decorationClip!!.translate(Offset(0f, shift)), actual.decorationClip)
            assertEquals(actual.decorationClip, segment.content.backgrounds.single().decorationClip)
        }
    }

    @Test
    fun `短末页压缩且空章无伪造切片`() {
        val chapter = chapter("p { margin:0; line-height:32px }") {
            listOf(EpubElement("p", emptyMap(), listOf(EpubText("one two three four five six seven eight nine ten"))))
        }
        val pages = paginate(chapter, width = 100, height = 160)
        val scroll = ScrollChapterLayout.fromPages(chapter.spineIndex, pages)
        assertTrue(scroll.segments.last().extent < pages.last().viewportHeight)
        assertEquals(pages.lastIndex, scroll.pageAtOffset(scroll.extent))
        assertEquals(0f, scroll.offsetOfPage(0))

        val empty = chapter("", emptyList())
        assertTrue(ScrollChapterLayout.fromPages(empty.spineIndex, paginate(empty, 300, 180)).segments.isEmpty())
    }

    @Test
    fun `纯图保留命中来源且透明效果按真实流高紧凑`() {
        val imageChapter = chapter("img { display:block; width:45px; height:60px; margin:0 }") {
            listOf(EpubElement("img", mapOf("id" to "figure", "src" to "figure.png"), emptyList()))
        }
        val imagePage = paginate(imageChapter, 300, 180).single()
        val imageLayout = ScrollChapterLayout.fromPages(imageChapter.spineIndex, listOf(imagePage))
        val imageSegment = imageLayout.segments.single()
        assertEquals(60f, imageSegment.extent)
        assertEquals(imagePage.images.single().cfi, imageSegment.content.images.single().cfi)
        assertNotNull(ChapterScrollIndex(imageChapter, imageLayout).positionForCfi(assertNotNull(imagePage.images.single().cfi)))

        val hardBreakChapter = chapter("p { margin:0; white-space:pre-wrap }") {
            listOf(EpubElement("p", emptyMap(), listOf(
                EpubText("before"), EpubElement("br", emptyMap(), emptyList()), EpubText("after"),
            )))
        }
        val hardBreakPages = paginate(hardBreakChapter, 300, 180)
        val hardBreak = hardBreakPages.flatMap { it.lines }.flatMap { it.sourceMarkers }.first {
            it.kind == dev.composeepub.demo.layout.ReaderSourceMarkerKind.HardBreak
        }
        val hardBreakCfi = assertNotNull(ChapterCfiIndex(hardBreakChapter).pointAt(checkNotNull(hardBreak.domPath)))
        val hardBreakLayout = ScrollChapterLayout.fromPages(hardBreakChapter.spineIndex, hardBreakPages)
        assertNotNull(ChapterScrollIndex(hardBreakChapter, hardBreakLayout).positionForCfi(hardBreakCfi))

        val effectChapter = chapter("p { margin:0; opacity:.8; line-height:30px }") {
            listOf(EpubElement("p", emptyMap(), listOf(EpubText("decorated"))))
        }
        val page = paginate(effectChapter, 300, 180).single()
        assertTrue(page.paintGroups.isNotEmpty())
        val segment = ScrollChapterLayout.fromPages(effectChapter.spineIndex, listOf(page)).segments.single()
        assertEquals(page.lines.single().rect.bottom, segment.extent, .05f)
        assertTrue(segment.extent < page.viewportHeight)

        val fixedChapter = effectChapter.copy(
            layoutExtension = EpubLayoutExtension(layout = EpubLayoutType.FixedPage),
        )
        val fixedPage = paginate(fixedChapter, 300, 180).single()
        val fixedSegment = ScrollChapterLayout.fromPages(fixedChapter.spineIndex, listOf(fixedPage)).segments.single()
        assertEquals(180f, fixedSegment.extent)
    }

    @Test
    fun `CFI中段范围元素和代理对定位可往返`() {
        val text = "prefix😀middle words and more text for wrapping across the chapter. ".repeat(6)
        val chapter = chapter("p { margin:0; line-height:34px }") {
            listOf(EpubElement("p", mapOf("id" to "body-text"), listOf(EpubText(text))))
        }
        val pages = paginate(chapter, width = 100, height = 100)
        val layout = ScrollChapterLayout.fromPages(chapter.spineIndex, pages)
        val scrollIndex = ChapterScrollIndex(chapter, layout)
        val cfi = ChapterCfiIndex(chapter)
        val textPath = listOf(0, 0, 0)
        val mid = text.indexOf("middle")
        val point = assertNotNull(cfi.pointAt(textPath, mid))
        val position = assertNotNull(scrollIndex.positionForCfi(point))
        val visibleCfi = assertNotNull(scrollIndex.cfiAt(position.pageIndex, position.offset))
        assertEquals(position, scrollIndex.positionForCfi(visibleCfi))

        val lowSurrogate = assertNotNull(cfi.pointAt(textPath, text.indexOf("😀") + 1))
        val lowPosition = assertNotNull(scrollIndex.positionForCfi(lowSurrogate))
        val safe = assertNotNull(scrollIndex.cfiAt(lowPosition.pageIndex, lowPosition.offset))
        assertEquals(lowPosition, scrollIndex.positionForCfi(safe))
        assertNotEquals(text.indexOf("😀") + 1, cfi.resolve(safe)?.offset)

        val range = assertNotNull(cfi.rangeAt(
            DocumentPoint(textPath, mid), DocumentPoint(textPath, mid + 4),
        ))
        assertEquals(position, scrollIndex.positionForCfi(range))
        val element = assertNotNull(cfi.pointAt(listOf(0, 0)))
        assertNotNull(scrollIndex.positionForCfi(element))
        assertNull(scrollIndex.positionForCfi("not-a-cfi"))
    }

    @Test
    fun `未排版的来源不能用最近锚点判为可见`() {
        val chapter = chapter("p { margin:0; font-size:16px; line-height:40px }") {
            listOf(EpubElement("p", emptyMap(), listOf(EpubText(
                "A sentence with enough words to wrap over many pages. ".repeat(12),
            ))))
        }
        val pages = paginate(chapter, 180, 100)
        assertTrue(pages.size > 1)
        val complete = ChapterScrollIndex(chapter, ScrollChapterLayout.fromPages(chapter.spineIndex, pages))
        val prefix = ChapterScrollIndex(chapter, ScrollChapterLayout.fromPages(chapter.spineIndex, pages.take(1)))
        val lastCfi = assertNotNull(complete.cfiAt(pages.lastIndex, 0f))
        assertEquals(pages.lastIndex, assertNotNull(complete.positionForCfi(lastCfi, allowNearest = false)).pageIndex)
        assertNull(prefix.positionForCfi(lastCfi, allowNearest = false))
        assertEquals(0, assertNotNull(prefix.positionForCfi(lastCfi)).pageIndex)
        val firstCfi = assertNotNull(prefix.cfiAt(0, 0f))
        assertNotNull(prefix.positionForCfi(firstCfi, allowNearest = false))
    }

    private fun paginate(chapter: EpubChapter, width: Int, height: Int) = paginateChapter(
        chapter, styleChapter(chapter), width, height, measurer,
    )

    private fun anchorPage(ranges: List<Pair<Float, Float>>, tailTrim: Float = 0f): Pair<EpubChapter, ReaderPage> {
        val chapter = chapter("p{margin:0}") {
            ranges.indices.map { EpubElement("p", emptyMap(), listOf(EpubText("正文第${it + 1}行"))) }
        }
        val original = paginate(chapter, 260, 220).single()
        assertEquals(ranges.size, original.lines.size)
        val lines = original.lines.zip(ranges).map { (line, range) ->
            line.copy(rect = line.rect.copy(top = range.first, bottom = range.second))
        }
        return chapter to ReaderPage(
            0, chapter.path, 260, 220, original.firstOffset, original.endOffset, original.sourceText,
            original.firstCfi, original.endCfi, lines, emptyList(), emptyList(), emptyList(),
            tailTextTrim = tailTrim,
        )
    }

    private fun chapter(css: String, content: List<EpubNode>): EpubChapter {
        val path = "EPUB/scroll.xhtml"
        val body = EpubElement("body", emptyMap(), content)
        return EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(EpubStyleSheet(path, css)))
    }

    private fun chapter(css: String, content: () -> List<EpubNode>): EpubChapter = chapter(css, content())
}
