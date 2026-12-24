package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 冻结 Flutter 格内 _appendText 保留分隔码元；分隔没有 DOM 来源与独立 CFI。 */
class TableSourceBoundaryTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val css = "html,body,p,div,table,td,th,caption {margin:0;padding:0} " +
        "body {font-family:monospace;font-size:20px;line-height:40px} table{border-spacing:0} rt,rtc{font-size:10px}"

    @Test
    fun 单元格内块级说明按自身字号计算继承的行高() {
        val body = "<table><tr><td>2<span>AB<br/>CD</span></td></tr></table>"
        val rules = "td{font-size:20px;line-height:1.8;text-align:right}" +
            "span{display:block;font-size:.8em;margin-top:4px}"
        fixture(body, extraCss = rules) { chapter, pages, coordinates ->
            val lines = pages.single().tableLines
            assertEquals(3, lines.size)
            assertEquals(36f, lines.first().rect.height, .1f)
            assertEquals(4f, lines[1].rect.top - lines.first().rect.bottom, .1f)
            assertEquals(28.8f, lines[2].baseline - lines[1].baseline, .1f)
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun 单元格伪元素包围的空白不改变原文范围() {
        fixture("<table><tr><td> 甲 </td></tr></table><p>尾</p>",
            extraCss = "td::before{content:'['}td::after{content:']'}") { chapter, pages, coordinates ->
            assertEquals("[ 甲 ]", layoutText(pages))
            assertEquals("甲尾", pages.joinToString("") { it.sourceText })
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun 格内生成前后缀只参与排版且保留段间分隔和正文命中() {
        fixture("<table><tr><td><p>甲</p><p>乙</p></td></tr></table><p>尾</p>",
            extraCss = "td p::before{content:'问：'}td p::after{content:'！'}") { chapter, pages, coordinates ->
            assertEquals("问：甲！\n问：乙！", layoutText(pages))
            assertEquals("甲\n乙尾", pages.joinToString("") { it.sourceText })
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun `格内四个分隔进入章节锚点串但不制造DOM偏移`() {
        fixture("<table><tr><td>前<ruby>𠮷<rt style='display:block'>😀中</rt>後" +
            "<rp style='display:block'>[</rp>尾<rt>note</rt></ruby>末</td></tr></table>") { chapter, pages, coordinates ->
            assertEquals("前𠮷\n😀中\n後\n[\n尾末", pages.joinToString("") { it.sourceText })
            assertEquals("前𠮷\n😀中\n後\n[\n尾末", layoutText(pages))
            assertEquals("前𠮷\n😀中\n後\n[\n尾末", coordinates.text)
            val breaks = pages.flatMap { it.tableLines }.flatMap { it.sourceMarkers }
                .filter { it.kind == ReaderSourceMarkerKind.HardBreak }
            assertEquals(listOf(3, 7, 9, 11), breaks.map { it.firstOffset })
            assertTrue(breaks.all { it.firstOffset + 1 == it.endOffset && it.domPath == null })
            assertTrue(breaks.all { marker -> pages.all { it.boundsForRange(marker.firstOffset, marker.endOffset).isEmpty() } })
            assertEquals(listOf(true, true, true, true, false), pages.flatMap { it.tableLines }.map { it.hardBreak })
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun `相邻单元格和表格外正文的CFI保留DOM且锚点计入分隔符`() {
        fixture("<p>始</p><table><tr><td><p>AA</p><p id='b'>😀B</p></td><td>隣𠮷</td></tr></table>" +
            "<p id='post'>後𠮷</p>") { chapter, pages, coordinates ->
            assertEquals("始AA\n😀B隣𠮷後𠮷", pages.joinToString("") { it.sourceText })
            assertEquals("AA\n😀B隣𠮷", layoutText(pages))
            assertEquals("始AA\n😀B隣𠮷後𠮷", coordinates.text)
            val index = ChapterCfiIndex(chapter)
            val b = assertNotNull(index.pointAt(chapter.resolveFragment("b") + 0, 0))
            assertEquals(4.0 / coordinates.text.length, coordinates.ratioForCfi(b))
            val post = assertNotNull(index.pointAt(chapter.resolveFragment("post") + 0, 0))
            assertEquals(10.0 / coordinates.text.length, coordinates.ratioForCfi(post))
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun `格内trim校准真实DOM码元且保留文本硬换行和代理对`() {
        fixture("<table><tr><td><p style='white-space:pre'> A </p>" +
            "<p id='b' style='white-space:pre'> B \n😀C </p></td></tr></table><p>終</p>") { chapter, pages, coordinates ->
            assertEquals("A\nB \n😀C終", pages.joinToString("") { it.sourceText })
            assertEquals("A\nB \n😀C", layoutText(pages))
            assertEquals("A\nB \n😀C終", coordinates.text)
            val b = pages.flatMap { it.tableLines }.flatMap { it.sourceRuns }
                .first { it.domPath == chapter.resolveFragment("b") + 0 }
            assertEquals(1, b.domStart)
            assertEquals(2, b.firstOffset)
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun `真实br保留元素CFI而格内分段换行没有来源矩形`() {
        fixture("<table><tr><td><p>A<br/>😀B</p><p>C</p></td></tr></table><p>尾</p>") { chapter, pages, coordinates ->
            assertEquals("A\n😀B\nC尾", pages.joinToString("") { it.sourceText })
            assertEquals("A\n😀B\nC", layoutText(pages))
            assertEquals("A\n😀B\nC尾", coordinates.text)
            val breaks = pages.flatMap { it.tableLines }.flatMap { it.sourceMarkers }
                .filter { it.kind == ReaderSourceMarkerKind.HardBreak }
            val hard = breaks.single { it.domPath != null }
            assertEquals(1, hard.firstOffset)
            assertEquals(2, hard.endOffset)
            assertNotNull(ChapterCfiIndex(chapter).pointAt(assertNotNull(hard.domPath)))
            assertTrue(pages.flatMap { it.boundsForRange(1, 2) }.isEmpty())
            val local = breaks.single { it.domPath == null }
            assertEquals(5, local.firstOffset)
            assertEquals(local.firstOffset + 1, local.endOffset)
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun `生成前后缀留在布局中且不进入表格原文或DOM来源`() {
        fixture("<p id='pre'>始</p><table><tr><td>AA<span style='display:block'>😀B</span>尾</td></tr></table>" +
            "<p id='post'>末</p>", extraCss = "#pre::before{content:'引'}#post::after{content:'終'}") { chapter, pages, coordinates ->
            assertEquals("始AA\n😀B\n尾末", pages.joinToString("") { it.sourceText })
            assertEquals("AA\n😀B\n尾", layoutText(pages))
            assertEquals("始AA\n😀B\n尾末", coordinates.text)
            val laidOut = pages.flatMap { it.lines }.joinToString("") { it.textLayout.layoutInput.text.text }
            assertTrue("引始" in laidOut && "末終" in laidOut)
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun `分段后行内图片用真实元素CFI命中和原文占位`() {
        fixture("<table><tr><td><p>AA</p><p>😀<img src='dot.png' style='width:10px;height:10px'/>C</p></td></tr></table>" +
            "<p>終</p>") { chapter, pages, coordinates ->
            assertEquals("AA\n😀\uFFFCC終", pages.joinToString("") { it.sourceText })
            assertEquals("AA\n😀\uFFFCC", layoutText(pages))
            assertEquals("AA\n😀\uFFFCC終", coordinates.text)
            val page = pages.first { it.images.isNotEmpty() }
            val image = page.images.single()
            assertEquals(5, image.anchorOffset)
            val hit = assertNotNull(page.hitTest(image.rect.center, ChapterCfiIndex(chapter)))
            assertEquals(image.anchorOffset, hit.offset)
            assertEquals(image.cfi, hit.cfi)
            assertTrue(page.boundsForRange(5, 6).isNotEmpty())
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun `表格分隔计入锚点且共享构流的flex及普通空原子盒不额外增加分隔`() {
        fixture("<table><tr><td><p>A</p><p>B</p></td></tr></table>" +
            "<div style='display:flex'><div><p>C</p><p>D</p></div></div>" +
            "<p>E<span style='display:inline-block;width:12px;height:12px'></span>F</p>") { chapter, pages, coordinates ->
            assertEquals("A\nBCDEF", pages.joinToString("") { it.sourceText })
            assertEquals("A\nBCD", layoutText(pages)) // flex 也复用 tableLines，但不增加局部分隔符。
            assertEquals("A\nBCDEF", coordinates.text)
            assertEquals(1, pages.sumOf { it.inlineBoxes.size })
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun `固定窄列的软换行不消耗原文且逐字命中与跨行选区一致`() {
        val value = "甲𠮷😀乙丙丁".repeat(4)
        fixture("<table style='table-layout:fixed;width:80px'><tr><td><p>$value</p><p>末</p></td></tr></table>") { chapter, pages, coordinates ->
            assertEquals(value + "\n末", coordinates.text)
            assertEquals(value + "\n末", pages.joinToString("") { it.sourceText })
            val lines = pages.flatMap { it.tableLines }
            assertTrue(lines.size > 4)
            assertEquals(1, lines.count { it.hardBreak })
            assertEquals(value + "\n末", layoutText(pages))
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun `表头重复跨页和正式滚动保持来源且稳定发布与取消可重跑`() {
        val rows = (0..4).joinToString("") { "<tr><td><p>A${it}𠮷</p><p>😀B$it</p></td></tr>" }
        val body = "<p>始</p><table><thead><tr><th>列</th></tr></thead><tbody>$rows</tbody></table><p>尾𠮷</p>"
        fixture(body, 240, 180) { chapter, pages, coordinates ->
            assertEquals("始列" + (0..4).joinToString("") { "A${it}𠮷\n😀B$it" } + "尾𠮷", pages.joinToString("") { it.sourceText })
            assertEquals("始列" + (0..4).joinToString("") { "A${it}𠮷\n😀B$it" } + "尾𠮷", coordinates.text)
            assertTrue(pages.size > 2)
            assertSources(chapter, pages, coordinates)
            val scroll = ScrollChapterLayout.fromPages(chapter.spineIndex, pages)
            val index = ChapterScrollIndex(chapter, scroll)
            for (segment in scroll.segments) {
                val cfi = ChapterCfiIndex(chapter)
                for (line in segment.content.lines + segment.content.tableLines) {
                    assertNotNull(index.positionForCfi(assertNotNull(line.firstCfi), allowNearest = false))
                    assertNotNull(index.cfiAt(segment.pageIndex, line.rect.top))
                    for (run in line.sourceRuns) {
                        val bounds = segment.content.boundsForRange(run.firstOffset, run.endOffset)
                        if (run.firstOffset < segment.content.firstOffset) continue // 重复表头仍保留首个来源位置。
                        assertTrue(bounds.isNotEmpty())
                        assertNotNull(segment.content.hitTest(bounds.first().center, cfi))
                    }
                }
            }
            stableAndCancel(chapter, pages)
        }
    }

    private fun stableAndCancel(chapter: EpubChapter, expected: List<ReaderPage>) {
        val styled = styleChapter(chapter, baseLineHeight = null)
        val delivered = mutableListOf<ReaderPage>()
        val snapshots = mutableListOf<List<List<Any>>>()
        var work = 0
        val actual = paginateChapterWithCancellation(chapter, styled, 240, 180, measurer, trimTextEdges = false,
            checkCancellation = { work++ }, onStablePages = { added, _ ->
                delivered += added
                snapshots += delivered.map(::snapshot)
            })
        assertEquals(expected.map(::snapshot), actual.map(::snapshot))
        actual.indices.forEach { assertSame(actual[it], delivered[it]) }
        snapshots.forEach { assertEquals(actual.take(it.size).map(::snapshot), it) }
        var checks = 0
        val stop = CancellationException("取消表格原文准备")
        assertSame(stop, assertFailsWith<CancellationException> {
            paginateChapterWithCancellation(chapter, styled, 240, 180, measurer,
                checkCancellation = { if (++checks == work / 2) throw stop })
        })
        assertEquals(expected.map(::snapshot), paginateChapter(chapter, styled, 240, 180, measurer, trimTextEdges = false).map(::snapshot))
    }

    private fun snapshot(page: ReaderPage): List<Any> = listOf(page.sourceText, page.firstOffset, page.endOffset,
        page.firstCfi.orEmpty(), page.endCfi.orEmpty(), (page.lines + page.tableLines).map { listOf(it.rect, it.sourceRuns, it.sourceMarkers) })

    private fun layoutText(pages: List<ReaderPage>): String = pages.flatMap { it.tableLines }.joinToString("") {
        it.textLayout.layoutInput.text.text.substring(it.layoutStart, it.layoutEnd)
    }

    private fun assertSources(chapter: EpubChapter, pages: List<ReaderPage>, coordinates: ChapterTextCoordinates) {
        val text = pages.joinToString("") { it.sourceText }
        val index = ChapterCfiIndex(chapter)
        val pageIndex = ChapterPageIndex(chapter, pages)
        assertEquals(coordinates.text, text)
        assertEquals(0, pages.first().firstOffset)
        assertEquals(text.length, pages.last().endOffset)
        pages.zipWithNext().forEach { (a, b) -> assertEquals(a.endOffset, b.firstOffset) }
        for ((ordinal, page) in pages.withIndex()) {
            assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(index.resolve(assertNotNull(page.endCfi)))
            for (line in page.lines + page.tableLines) for (run in line.sourceRuns) {
                assertEquals(text.substring(run.firstOffset, run.endOffset), line.textLayout.layoutInput.text.text.substring(run.layoutStart, run.layoutEnd))
                val raw = chapter.root.at(run.domPath) as EpubText
                assertEquals(raw.text.substring(run.domStart, run.domEnd), text.substring(run.firstOffset, run.endOffset))
                val cfi = assertNotNull(index.pointAt(run.domPath, run.domStart))
                assertEquals(DocumentPoint(run.domPath, run.domStart), index.resolve(cfi))
                assertEquals(run.firstOffset.toDouble() / coordinates.text.length, assertNotNull(coordinates.ratioForCfi(cfi)), 1e-9)
                if (run.firstOffset < page.firstOffset) continue // 重复表头不重计章节原文。
                assertEquals(ordinal, pageIndex.pageForCfi(cfi))
                val range = assertNotNull(index.rangeAt(DocumentPoint(run.domPath, run.domStart), DocumentPoint(run.domPath, run.domEnd)))
                assertTrue(pageIndex.boundsForCfiRange(range).isNotEmpty())
                assertHits(page, run, text, index, coordinates)
            }
        }
    }

    private fun assertHits(page: ReaderPage, run: ReaderSourceRun, text: String, index: ChapterCfiIndex, coordinates: ChapterTextCoordinates) {
        for (offset in run.firstOffset until run.endOffset) {
            val bounds = page.boundsForRange(offset, offset + 1)
            if (text[offset].isWhitespace()) continue
            assertTrue(bounds.isNotEmpty(), "来源码元 $offset 应有实际字形")
            val hit = assertNotNull(page.hitTest(bounds.first().center, index))
            val expected = if (offset > 0 && text[offset].isLowSurrogate()) offset - 1 else offset
            assertEquals(expected, hit.offset)
            val point = DocumentPoint(run.domPath, run.domStart + expected - run.firstOffset)
            assertEquals(point, hit.point)
            assertEquals(point, index.resolve(assertNotNull(hit.cfi)))
            assertEquals(hit.cfi, coordinates.cfiForRatio(assertNotNull(coordinates.ratioForCfi(assertNotNull(hit.cfi)))))
        }
    }

    private fun EpubElement.at(path: List<Int>): EpubNode {
        var node: EpubNode = this
        for (index in path) node = (node as EpubElement).children[index]
        return node
    }

    private fun fixture(body: String, width: Int = 240, height: Int = 400, extraCss: String = "",
        test: (EpubChapter, List<ReaderPage>, ChapterTextCoordinates) -> Unit,
    ) = withEpubBook(progressBookEntries(listOf(body), css + extraCss)) { book ->
        val chapter = book.loadChapter(0)
        val styled = styleChapter(chapter, baseLineHeight = null)
        val pages = paginateChapter(chapter, styled, width, height, measurer, trimTextEdges = false, imageFor = { ImageBitmap(10, 10) })
        test(chapter, pages, ChapterTextCoordinates(chapter, styled))
    }
}
