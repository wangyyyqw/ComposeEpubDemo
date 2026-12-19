package dev.composeepub.demo.position

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ChapterLayoutContract
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderSourceMarkerKind
import dev.composeepub.demo.layout.ScrollChapterLayout
import dev.composeepub.demo.layout.paginateChapterWithImageMetadata
import dev.composeepub.demo.ui.decodeDisplayBoxOriginal
import dev.composeepub.demo.ui.displayBoxPng
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 沿用重复来源原 ZIP 夹具；滚动位置读取真实裁片，重复显示不重复消费章节原文。 */
class RepeatedSourceScrollIndexTest {
    @Test
    fun `两种合同续页零偏移与表头内CFI归可见表头且边界切到正文`() = fixture { chapter, pages ->
        val cfi = ChapterCfiIndex(chapter)
        val path = chapter.resolveFragment("header") + 0
        val header = assertNotNull(cfi.pointAt(path, 0))
        val scroll = ScrollChapterLayout.fromPages(0, pages.take(1))
        val index = ChapterScrollIndex(chapter, scroll, cfi)
        val first = assertNotNull(index.positionForCfi(header, false))
        index.updateFrom(scroll.appendPublished(pages))
        assertEquals(first.pageIndex, assertNotNull(index.positionForCfi(header, false)).pageIndex)
        assertNull(index.cfiAt(-1, 0f))
        assertNull(index.cfiAt(pages.size, 0f))
        for (offset in 0..3) assertEquals(0,
            assertNotNull(index.positionForCfi(assertNotNull(cfi.pointAt(path, offset)), false)).pageIndex)
        assertEquals(0, assertNotNull(index.positionForCfi(assertNotNull(cfi.rangeAt(
            DocumentPoint(path, 1), DocumentPoint(path, 3))), false)).pageIndex)
        assertNull(index.positionForCfi(assertNotNull(cfi.pointAt(path, 4)), false))
        for (segment in scroll.segments) {
            val lines = segment.content.positionLines()
            val repeated = lines.single { line -> line.sourceRuns.any { it.domPath == path } }
            val body = lines.filter { line -> line.sourceRuns.any { it.domPath != path } }.minBy { it.rect.top }
            for (offset in listOf(0f, repeated.rect.center.y, repeated.rect.bottom - .01f)) {
                assertEquals(header, index.cfiAt(segment.pageIndex, offset), "第${segment.pageIndex}页偏移$offset")
            }
            assertEquals(body.firstCfi, index.cfiAt(segment.pageIndex, repeated.rect.bottom))
            val position = assertNotNull(index.positionForCfi(assertNotNull(body.firstCfi), false))
            assertEquals(segment.pageIndex, position.pageIndex)
            assertEquals(body.rect.top, position.offset)
            assertEquals(body.rect.height, position.extent)
        }
    }

    @Test
    fun `淘汰首片后精确表头仍归首次现存页且代理对选区命中不变`() = fixture { chapter, pages ->
        val cfi = ChapterCfiIndex(chapter)
        val path = chapter.resolveFragment("header") + 0
        val header = assertNotNull(cfi.pointAt(path, 0))
        val retained = pages.drop(1)
        val scroll = ScrollChapterLayout.fromPages(0, retained)
        val index = ChapterScrollIndex(chapter, scroll)
        val first = assertNotNull(index.positionForCfi(header, false))
        assertEquals(0, first.pageIndex)
        assertEquals(first, index.positionForCfi(assertNotNull(cfi.pointAt(path, 2)), false))
        for ((page, segment) in retained.zip(scroll.segments)) {
            val line = segment.content.positionLines().single { it.sourceRuns.any { run -> run.domPath == path } }
            assertEquals(ScrollPosition(0, line.rect.top, line.rect.height), first)
            assertEquals(header, index.cfiAt(segment.pageIndex, 0f))
            val start = line.sourceRuns.single().firstOffset
            val emoji = segment.content.boundsForRange(start + 1, start + 3)
            assertEquals(page.boundsForRange(start + 1, start + 3), emoji)
            assertEquals(emoji, segment.content.boundsForRange(start + 2, start + 3))
            val hit = assertNotNull(segment.content.hitTest(emoji.single().center, cfi))
            assertEquals(DocumentPoint(path, 1), hit.point)
            assertEquals(cfi.pointAt(path, 1), hit.cfi)
            assertEquals(first, index.positionForCfi(assertNotNull(hit.cfi), false))
        }
        assertEquals(retained.joinToString("") { it.sourceText }, scroll.segments.joinToString("") { it.content.sourceText })
        assertTrue(retained.all { it.firstOffset >= 4 && it.firstCfi != header })
    }

    @Test
    fun `隐藏表头没有真实裁片时不制造精确CFI锚点`() = fixture(
        Fixture(extraCss = "thead {display:none}"),
    ) { chapter, pages ->
        val cfi = ChapterCfiIndex(chapter)
        val path = chapter.resolveFragment("header") + 0
        val scroll = ScrollChapterLayout.fromPages(0, pages)
        val index = ChapterScrollIndex(chapter, scroll)
        assertTrue(pages.all { page -> page.positionLines().none { line -> line.sourceRuns.any { it.domPath == path } } })
        assertNull(index.positionForCfi(assertNotNull(cfi.pointAt(path, 0)), false))
        for (segment in scroll.segments) {
            val visible = assertNotNull(cfi.resolve(assertNotNull(index.cfiAt(segment.pageIndex, 0f))))
            assertTrue(visible.sourcePath != path)
        }
    }

    @Test
    fun `重复表头行内图保留真实图片CFI几何命中和首次覆盖页`() {
        val image = "<img id='picture' src='picture.png' width='14' height='10'/>"
        for (header in listOf(image + "H😀", "H😀$image")) fixture(Fixture(header = header, picture = true)) { chapter, pages ->
            val cfi = ChapterCfiIndex(chapter)
            val path = chapter.resolveFragment("picture")
            val value = assertNotNull(cfi.pointAt(path))
            val scroll = ScrollChapterLayout.fromPages(0, pages)
            val index = ChapterScrollIndex(chapter, scroll)
            val first = pages.first().images.single { it.domPath == path }
            assertEquals(ScrollPosition(0, first.rect.top, first.rect.height), index.positionForCfi(value, false))
            for ((page, segment) in pages.zip(scroll.segments)) {
                assertEquals(page.images, segment.content.images)
                val placed = segment.content.images.single { it.domPath == path }
                assertEquals(value, placed.cfi)
                assertEquals(value, segment.content.hitTest(placed.contentRect.center, cfi)?.cfi)
                val marker = segment.content.positionLines().flatMap { it.sourceMarkers }
                    .single { it.kind == ReaderSourceMarkerKind.Image && it.domPath == path }
                assertEquals(listOf(placed.contentRect), segment.content.boundsForRange(marker.firstOffset, marker.endOffset))
            }
            assertEquals(1, pages.sumOf { page -> page.sourceText.count { it == '\uFFFC' } })
        }
    }

    private data class Fixture(val header: String = "A😀B", val extraCss: String = "", val picture: Boolean = false)

    private fun fixture(config: Fixture = Fixture(), test: (EpubChapter, List<ReaderPage>) -> Unit) {
        val rows = (0..7).joinToString("") { "<tr><td>row${it}😀 text text text</td></tr>" }
        val body = "<table><thead><tr><th id='header'>${config.header}</th></tr></thead><tbody>$rows</tbody></table>"
        val css = "html,body,table,th,td {margin:0;padding:0} " +
            "body {font-family:monospace;font-size:16px;line-height:24px} table {border-spacing:0}" + config.extraCss
        val entries = progressBookEntries(listOf(body), css).toMutableMap()
        if (config.picture) {
            entries["OPS/picture.png"] = displayBoxPng(14, 10)
            entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
                "<item id='picture' href='picture.png' media-type='image/png'/></manifest>").encodeToByteArray()
        }
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseLineHeight = null)
            val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)
            for (contract in ChapterLayoutContract.entries) {
                val pages = paginateChapterWithImageMetadata(chapter, styled, 180, 100, measurer,
                    trimTextEdges = false, checkCancellation = {}, layoutContract = contract,
                    imageFor = { book.readResource(it)?.let(::decodeDisplayBoxOriginal) })
                assertTrue(pages.size >= 3)
                val original = pages.map(::state)
                test(chapter, pages)
                assertEquals(original, pages.map(::state), "索引不得修改${contract}的分页来源或几何")
            }
        }
    }

    private fun state(page: ReaderPage): List<Any?> = listOf(page.firstOffset, page.endOffset, page.sourceText,
        page.firstCfi, page.endCfi, page.lines.toList(), page.tableLines.toList(), page.textSlices.toList(), page.images.toList())
}
