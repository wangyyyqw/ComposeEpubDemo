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
import kotlin.test.assertTrue

class ScrollChapterLayoutTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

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

    private fun chapter(css: String, content: List<EpubNode>): EpubChapter {
        val path = "EPUB/scroll.xhtml"
        val body = EpubElement("body", emptyMap(), content)
        return EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(EpubStyleSheet(path, css)))
    }

    private fun chapter(css: String, content: () -> List<EpubNode>): EpubChapter = chapter(css, content())
}
