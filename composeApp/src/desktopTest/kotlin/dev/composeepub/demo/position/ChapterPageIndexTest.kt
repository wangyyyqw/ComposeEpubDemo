package dev.composeepub.demo.position

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderSourceMarkerKind
import dev.composeepub.demo.layout.paginateChapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChapterPageIndexTest {
    @Test
    fun `零长度纯图页按元素 CFI 区分并跨页取范围`() {
        val chapter = chapter(listOf(
            image("first"), image("second"), EpubElement("span", mapOf("id" to "end"), emptyList()),
        ), "img { display: block; }")
        val pages = paginate(chapter, width = 100, height = 50)
        val index = ChapterPageIndex(chapter, pages)
        val cfi = ChapterCfiIndex(chapter)
        val first = DocumentPoint(listOf(1, 0), null)
        val second = DocumentPoint(listOf(1, 1), null)
        val end = DocumentPoint(listOf(1, 2), null)

        assertEquals(2, pages.size)
        assertTrue(pages.all { it.firstOffset == 0 && it.endOffset == 0 && it.lines.isEmpty() })
        assertEquals(0, index.pageForPoint(first))
        assertEquals(1, index.pageForCfi(assertNotNull(cfi.pointAt(second.sourcePath))))
        val one = assertNotNull(cfi.rangeAt(first, second))
        assertEquals(listOf(ChapterPageBounds(0, listOf(pages[0].images.single().contentRect))), index.boundsForCfiRange(one))
        val both = assertNotNull(cfi.rangeAt(first, end))
        assertEquals(pages.indices.toList(), index.boundsForCfiRange(both).map { it.pageIndex })
        assertEquals(0, index.pageForCfi(both))
        assertEquals(1, index.pageForPoint(end))
        for ((pageIndex, page) in pages.withIndex()) {
            assertEquals(page.images.single().cfi, index.cfiForPage(pageIndex))
            assertEquals(pageIndex, index.pageForCfi(assertNotNull(index.cfiForPage(pageIndex))))
            val hit = assertNotNull(index.hitTest(pageIndex, page.images.single().contentRect.center))
            assertEquals(pageIndex, index.pageForCfi(assertNotNull(hit.cfi)))
            // 旧整数区间仍是半开字符范围，不把零长度块图伪装成一个字符。
            assertTrue(page.boundsForRange(0, 1).isEmpty())
        }
    }

    @Test
    fun `折叠空白内部端点映射到完整显示空格`() {
        val raw = "A   \t  B   "
        val chapter = chapter(listOf(paragraph(EpubText(raw))))
        val pages = paginate(chapter)
        val page = pages.single()
        val index = ChapterPageIndex(chapter, pages)
        val cfi = ChapterCfiIndex(chapter)
        val path = listOf(1, 0, 0)
        fun point(offset: Int) = DocumentPoint(path, offset)
        val space = page.boundsForRange(1, 2).single()

        assertEquals("A B", page.sourceText)
        val inner = DocumentRange(point(3), point(6))
        assertEquals(listOf(ChapterPageBounds(0, listOf(space))), index.boundsForRange(inner))
        assertEquals(index.boundsForRange(inner), index.boundsForCfiRange(assertNotNull(cfi.rangeAt(inner.start, inner.end))))
        assertEquals(page.boundsForRange(2, 3), index.boundsForRange(DocumentRange(point(7), point(8))).single().rects)
        assertEquals(2, index.boundsForRange(DocumentRange(point(0), point(3))).single().rects.size)
        assertTrue(index.boundsForRange(DocumentRange(point(8), point(raw.length))).isEmpty())
        assertEquals(0, index.pageForPoint(point(6)))
        assertEquals(0, index.pageForPoint(point(raw.length)))
    }

    @Test
    fun `正式打开后多 DOM 空白范围共享一个字形且命中保持主来源`() =
        withWhitespaceChapter("<p>A <span>   </span> B</p>") { chapter ->
            val pages = paginate(chapter)
            val page = pages.single()
            val index = ChapterPageIndex(chapter, pages)
            val cfi = ChapterCfiIndex(chapter)
            val first = DocumentPoint(listOf(1, 0, 0), 1)
            val middle = DocumentPoint(listOf(1, 0, 1, 0), 0)
            val last = DocumentPoint(listOf(1, 0, 2), 0)
            val space = page.boundsForRange(1, 2).single()
            val expected = listOf(ChapterPageBounds(0, listOf(space)))
            val ranges = listOf(
                DocumentRange(first, first.copy(offset = 2)),
                DocumentRange(middle, middle.copy(offset = 3)),
                DocumentRange(middle.copy(offset = 1), middle.copy(offset = 2)),
                DocumentRange(last, last.copy(offset = 1)),
                DocumentRange(first, last.copy(offset = 1)),
            )

            assertEquals("A B", page.sourceText)
            assertEquals(0 to 3, page.firstOffset to page.endOffset)
            for (range in ranges) {
                assertEquals(expected, index.boundsForRange(range))
                assertEquals(expected, index.boundsForCfiRange(assertNotNull(cfi.rangeAt(range.start, range.end))))
            }
            val hit = assertNotNull(index.hitTest(0, space.center))
            assertEquals(1, hit.offset)
            assertEquals(first, hit.point)
            assertEquals(cfi.pointAt(first.sourcePath, first.offset), hit.cfi)
            assertEquals(page.boundsForRange(2, 3),
                index.boundsForRange(DocumentRange(last.copy(offset = 1), last.copy(offset = 2))).single().rects)
            assertAliasPages(chapter, pages)
        }

    @Test
    fun `多 DOM 空白的来源并集不覆盖隐藏节点间隙`() = withWhitespaceChapter(
        "<p>A <span style='display:none'>隐字</span><span>   </span> B</p>",
    ) { chapter ->
        val pages = paginate(chapter)
        val page = pages.single()
        val index = ChapterPageIndex(chapter, pages)
        val cfi = ChapterCfiIndex(chapter)
        val hidden = DocumentPoint(listOf(1, 0, 1, 0), 0)
        val middle = DocumentPoint(listOf(1, 0, 2, 0), 0)
        val range = DocumentRange(hidden, hidden.copy(offset = 2))

        assertEquals("A B", page.sourceText)
        assertTrue(index.boundsForRange(range).isEmpty())
        assertTrue(index.boundsForCfiRange(assertNotNull(cfi.rangeAt(range.start, range.end))).isEmpty())
        assertEquals(listOf(ChapterPageBounds(0, page.boundsForRange(1, 2))),
            index.boundsForRange(DocumentRange(middle, middle.copy(offset = 3))))
    }

    @Test
    fun `别名随主 run 按行裁剪且宽度变化后仍恢复到同一原文空格`() {
        val prefix = "甲乙".repeat(20)
        val suffix = "丙丁".repeat(40)
        withWhitespaceChapter("<p>${prefix}A <span>   </span> B$suffix</p>") { chapter ->
            val cfi = ChapterCfiIndex(chapter)
            val anchor = assertNotNull(cfi.pointAt(listOf(1, 0, 1, 0), 1))
            val canonical = assertNotNull(cfi.pointAt(listOf(1, 0, 0), prefix.length + 1))
            val pageCounts = mutableListOf<Int>()
            for (width in listOf(72, 144)) {
                val pages = paginate(chapter, width = width, height = 24)
                val index = assertAliasPages(chapter, pages)
                pageCounts += pages.size

                assertEquals("${prefix}A B$suffix", pages.joinToString("") { it.sourceText })
                assertEquals(index.pageForCfi(canonical), index.pageForCfi(anchor))
                assertTrue(pages.size > 2)
                for ((pageIndex, _) in pages.withIndex()) {
                    assertEquals(pageIndex, index.pageForCfi(assertNotNull(index.cfiForPage(pageIndex))))
                }
            }
            assertTrue(pageCounts.first() > pageCounts.last())
        }
    }

    @Test
    fun `软行尾空白保留全部来源但不虚构几何且末端向下一页定位`() = withWhitespaceChapter(
        "<p>A <span>   </span> BBBB</p>", "p { font-family: monospace; }",
    ) { chapter ->
        val pages = paginate(chapter, width = 48, height = 24)
        val index = assertAliasPages(chapter, pages)
        val cfi = ChapterCfiIndex(chapter)
        val first = pages.first()
        val middle = DocumentPoint(listOf(1, 0, 1, 0), 1)
        val last = DocumentPoint(listOf(1, 0, 2), 0)
        val endCfi = assertNotNull(cfi.pointAt(last.sourcePath, 1))

        assertEquals(2, pages.size)
        assertEquals("A ", first.sourceText)
        assertEquals("BBBB", pages.last().sourceText)
        assertEquals(endCfi, first.lines.single().endCfi)
        assertEquals(endCfi, first.endCfi)
        assertEquals(cfi.pointAt(listOf(1, 0, 0), 0), first.firstCfi)
        assertEquals(0, index.pageForPoint(middle))
        assertEquals(1, index.pageForPoint(last.copy(offset = 1)))
        assertEquals(1, index.pageForCfi(endCfi))
        assertTrue(first.boundsForRange(1, 2).isEmpty())
        assertTrue(index.boundsForRange(DocumentRange(last, last.copy(offset = 1))).isEmpty())
        assertTrue(index.boundsForCfiRange(assertNotNull(cfi.rangeAt(last, last.copy(offset = 1)))).isEmpty())
        val gap = DocumentRange(middle.copy(offset = 3), last)
        assertTrue(index.boundsForRange(gap).isEmpty())
    }

    @Test
    fun `同一文本范围覆盖每页且重排后仍按原文恢复`() {
        val text = "甲乙丙丁".repeat(30)
        val chapter = chapter(listOf(paragraph(EpubText(text))))
        val pages = paginate(chapter, width = 72, height = 44)
        val index = ChapterPageIndex(chapter, pages)
        val cfi = ChapterCfiIndex(chapter)
        val path = listOf(1, 0, 0)
        val start = DocumentPoint(path, pages.first().endOffset - 1)
        val end = DocumentPoint(path, pages.last().firstOffset + 1)
        val range = assertNotNull(cfi.rangeAt(start, end))

        assertTrue(pages.size >= 3)
        val bounds = index.boundsForCfiRange(range)
        assertEquals(pages.indices.toList(), bounds.map { it.pageIndex })
        assertEquals(index.boundsForRange(DocumentRange(start, end)), bounds)
        for ((pageIndex, page) in pages.withIndex()) {
            assertEquals(page.boundsForRange(start.offset!!, end.offset!!), bounds[pageIndex].rects)
            assertEquals(pageIndex, index.pageForPoint(DocumentPoint(path, page.firstOffset)))
        }
        assertEquals(pages.lastIndex, index.pageForPoint(DocumentPoint(path, text.length)))
        val anchor = assertNotNull(cfi.pointAt(path, pages[2].firstOffset))
        val wider = paginate(chapter, width = 144, height = 44)
        assertTrue(wider.size < pages.size)
        val restored = assertNotNull(ChapterPageIndex(chapter, wider).pageForCfi(anchor))
        assertTrue(pages[2].firstOffset in wider[restored].firstOffset until wider[restored].endOffset)
    }

    @Test
    fun `硬换行保留原文页锚点且不虚构字形框`() {
        val chapter = chapter(listOf(paragraph(EpubText("A\n\nB"))), "p { white-space: pre; }")
        val pages = paginate(chapter, height = 24)
        val index = ChapterPageIndex(chapter, pages)
        val path = listOf(1, 0, 0)
        val markers = pages.flatMapIndexed { pageIndex, page ->
            page.lines.flatMap { it.sourceMarkers }.filter { it.kind == ReaderSourceMarkerKind.HardBreak }
                .map { pageIndex to it }
        }

        assertEquals(2, markers.size)
        assertTrue(pages.size >= 3)
        for ((pageIndex, marker) in markers) {
            assertEquals(pageIndex, index.pageForCfi(assertNotNull(index.cfiForPage(pageIndex))))
            assertEquals(pageIndex, index.pageForPoint(DocumentPoint(path, marker.domStart)))
            val range = DocumentRange(DocumentPoint(path, marker.domStart), DocumentPoint(path, marker.domEnd))
            assertTrue(index.boundsForRange(range).isEmpty())
        }
        assertEquals(pages.lastIndex, index.pageForPoint(DocumentPoint(path, 3)))
    }

    @Test
    fun `相邻文本槽的同一 CFI 不产生虚假范围`() {
        val chapter = chapter(listOf(paragraph(EpubText("甲乙"), EpubText("丙丁"))))
        val index = ChapterPageIndex(chapter, paginate(chapter))
        val cfi = ChapterCfiIndex(chapter)
        val firstEnd = DocumentPoint(listOf(1, 0, 0), 2)
        val nextStart = DocumentPoint(listOf(1, 0, 1), 0)
        val boundary = assertNotNull(cfi.pointAt(firstEnd.sourcePath, firstEnd.offset))

        assertEquals(boundary, cfi.pointAt(nextStart.sourcePath, nextStart.offset))
        assertEquals(index.pageForPoint(nextStart), index.pageForCfi(boundary))
        assertTrue(index.boundsForRange(DocumentRange(firstEnd, nextStart)).isEmpty())
        assertTrue(index.boundsForCfiRange(assertNotNull(cfi.rangeAt(firstEnd, nextStart))).isEmpty())
    }

    @Test
    fun `范围拒绝无效端点反向与其他章节`() {
        val chapter = chapter(listOf(paragraph(EpubText("A😀B"))))
        val pages = paginate(chapter)
        val index = ChapterPageIndex(chapter, pages)
        val cfi = ChapterCfiIndex(chapter)
        val first = DocumentPoint(listOf(1, 0, 0), 0)
        val end = first.copy(offset = 4)
        val invalid = listOf(
            first.copy(offset = -1), first.copy(offset = 5), first.copy(offset = null),
            DocumentPoint(listOf(1, 0), 0), DocumentPoint(listOf(1, 99), null), DocumentPoint(emptyList(), null),
        )

        for (point in invalid) {
            assertNull(index.pageForPoint(point))
            assertTrue(index.boundsForRange(DocumentRange(first, point)).isEmpty())
            assertTrue(index.boundsForRange(DocumentRange(point, end)).isEmpty())
        }
        assertTrue(index.boundsForRange(DocumentRange(end, first)).isEmpty())
        assertTrue(index.boundsForRange(DocumentRange(first, first)).isEmpty())
        assertTrue(index.boundsForCfiRange(assertNotNull(cfi.pointAt(first.sourcePath, first.offset))).isEmpty())
        val range = assertNotNull(cfi.rangeAt(first, end))
        assertTrue(index.boundsForCfiRange(range.replace("/6/2!", "/6/4!")).isEmpty())
        assertNull(index.pageForCfi(range.replace("/6/2!", "/6/4!")))
        assertTrue(index.boundsForCfiRange("epubcfi(/6/2!/4/2,/1:4,/1:0)").isEmpty())
        assertNull(index.hitTest(-1, Offset.Zero))
        assertNull(index.hitTest(0, Offset(-1f, 0f)))
        assertNull(index.cfiForPage(-1))
        assertNull(index.cfiForPage(pages.size))
        val emoji = index.boundsForRange(DocumentRange(first.copy(offset = 2), first.copy(offset = 3))).single().rects
        assertEquals(pages.single().boundsForRange(1, 3), emoji)
        assertFailsWith<IllegalArgumentException> { ChapterPageIndex(chapter.copy(path = "other.xhtml"), pages) }
    }

    @Test
    fun `生成文字仍不命中原文且普通字形可通过桥往返`() {
        val chapter = chapter(listOf(paragraph(EpubText("正文"))), "p::before { content: '生成'; }")
        val pages = paginate(chapter)
        val index = ChapterPageIndex(chapter, pages)
        val line = pages.single().lines.first()
        val generated = line.textLayout.getBoundingBox(line.layoutStart).translate(line.layoutOrigin)

        assertNull(index.hitTest(0, generated.center))
        val range = DocumentRange(DocumentPoint(listOf(1, 0, 0), 0), DocumentPoint(listOf(1, 0, 0), 1))
        val rect = index.boundsForRange(range).single().rects.single()
        val hit = assertNotNull(index.hitTest(0, rect.center))
        assertEquals(range.start, hit.point)
        assertEquals(0, index.pageForCfi(assertNotNull(hit.cfi)))
    }

    @Test
    fun `纯生成内容页不伪造原文页锚点`() {
        val chapter = chapter(listOf(paragraph()), "p::before { content: '生成'; }")
        val pages = paginate(chapter)

        assertTrue(pages.single().lines.isNotEmpty())
        assertTrue(pages.single().lines.all { it.sourceRuns.isEmpty() && it.sourceMarkers.isEmpty() })
        assertNull(ChapterPageIndex(chapter, pages).cfiForPage(0))
    }

    private fun assertAliasPages(chapter: EpubChapter, pages: List<ReaderPage>): ChapterPageIndex {
        val index = ChapterPageIndex(chapter, pages)
        val cfi = ChapterCfiIndex(chapter)
        val aliases = pages.flatMapIndexed { pageIndex, page ->
            page.lines.flatMap { line ->
                assertTrue(line.sourceRuns.zipWithNext().all { (first, last) -> first.layoutEnd <= last.layoutStart })
                line.sourceRuns.flatMap { run ->
                    run.aliases.map { alias ->
                        assertTrue(alias.layoutOffset in run.layoutStart until run.layoutEnd)
                        assertTrue(alias.layoutOffset in line.layoutStart until line.layoutEnd)
                        pageIndex to alias
                    }
                }
            }
        }
        assertEquals(2, aliases.size)
        for ((pageIndex, alias) in aliases) {
            for (offset in alias.domStart until alias.domEnd) {
                val point = DocumentPoint(alias.domPath, offset)
                assertEquals(pageIndex, index.pageForPoint(point))
                assertEquals(pageIndex, index.pageForCfi(assertNotNull(cfi.pointAt(point.sourcePath, point.offset))))
            }
        }
        return index
    }

    private fun withWhitespaceChapter(body: String, css: String = "", test: (EpubChapter) -> Unit) = withEpubBook(mapOf(
        "mimetype" to "application/epub+zip",
        "META-INF/container.xml" to """
            <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles>
            <rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/>
            </rootfiles></container>
        """.trimIndent(),
        "OPS/book.opf" to """
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata/>
            <manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/></manifest>
            <spine><itemref idref="chapter"/></spine></package>
        """.trimIndent(),
        "OPS/chapter.xhtml" to "<html xmlns='http://www.w3.org/1999/xhtml'><head><style>" +
            "html, body, p { margin: 0; padding: 0; } p { font-size: 16px; line-height: 20px; } $css" +
            "</style></head><body>$body</body></html>",
    ).mapValues { (_, text) -> text.encodeToByteArray() }) { book -> test(book.loadChapter(0)) }

    private fun chapter(children: List<EpubNode>, css: String = ""): EpubChapter {
        val path = "chapter.xhtml"
        return EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
            EpubElement("head", emptyMap(), emptyList()), EpubElement("body", emptyMap(), children),
        )), listOf(EpubStyleSheet(path,
            "html, body, p { margin: 0; padding: 0; } p { font-size: 16px; line-height: 20px; } $css")))
    }

    private fun paragraph(vararg nodes: EpubNode) = EpubElement("p", emptyMap(), nodes.toList())

    private fun image(id: String) = EpubElement("img", mapOf(
        "id" to id, "src" to "$id.png", "width" to "24", "height" to "36",
    ), emptyList())

    private fun paginate(chapter: EpubChapter, width: Int = 200, height: Int = 200): List<ReaderPage> = paginateChapter(
        chapter, styleChapter(chapter), width, height,
        TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr),
    )
}
