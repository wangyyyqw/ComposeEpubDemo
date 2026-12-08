package dev.composeepub.demo.position

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.paginateChapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 重复表头只重复显示；原文位置始终属于最早已交付的真实覆盖页。 */
class RepeatedSourcePositionTest {
    @Test
    fun `表头首中末UTF16及范围都定位到首次覆盖页而正文各归其页`() = fixture { chapter, pages ->
        val index = ChapterPageIndex(chapter, pages)
        val cfi = ChapterCfiIndex(chapter)
        val path = chapter.resolveFragment("header") + 0
        for (offset in 0..3) {
            val point = DocumentPoint(path, offset)
            val value = assertNotNull(cfi.pointAt(path, offset))
            assertEquals(0, index.pageForPoint(point), "表头 UTF-16 $offset")
            assertEquals(0, index.pageForCfi(value), "表头 CFI $value")
            assertEquals(0, index.exactPageForCfi(value))
        }
        val range = assertNotNull(cfi.rangeAt(DocumentPoint(path, 1), DocumentPoint(path, 3)))
        assertEquals(0, index.pageForCfi(range))
        val end = assertNotNull(cfi.pointAt(path, 4))
        assertNull(index.exactPageForCfi(end), "半开末端不能冒充表头字符")
        assertEquals(0, index.pageForCfi(end))
        val header = assertNotNull(cfi.pointAt(path, 0))
        for ((ordinal, page) in pages.withIndex()) {
            assertEquals(header, index.cfiForPage(ordinal), "重复表头是真实可见页首")
            assertTrue(index.containsCfi(ordinal, header))
            if (ordinal > 0) assertTrue(page.firstCfi != header, "页面正文锚和原文不重复")
            for (run in page.tableLines.flatMap { it.sourceRuns }.filter { it.domPath != path }) {
                for (offset in setOf(run.domStart, (run.domStart + run.domEnd - 1) / 2, run.domEnd - 1)) {
                    val value = assertNotNull(cfi.pointAt(run.domPath, offset))
                    assertEquals(ordinal, index.pageForCfi(value), "正文 $value")
                    assertEquals(ordinal, index.exactPageForCfi(value))
                }
            }
        }
    }

    @Test
    fun `重复表头每页整数范围与DOM和CFI选区相同且代理对不拆框`() = fixture { chapter, pages ->
        val index = ChapterPageIndex(chapter, pages)
        val cfi = ChapterCfiIndex(chapter)
        val path = chapter.resolveFragment("header") + 0
        val fullRange = DocumentRange(DocumentPoint(path, 0), DocumentPoint(path, 4))
        val source = index.boundsForRange(fullRange)
        assertEquals(pages.indices.toList(), source.map { it.pageIndex })
        assertEquals(source, index.boundsForCfiRange(assertNotNull(cfi.rangeAt(fullRange.start, fullRange.end))))
        for ((ordinal, page) in pages.withIndex()) {
            val start = page.textSlices.flatMap { it.tableSources }.flatMap { it.sourceRuns }
                .first { it.domPath == path }.firstOffset
            assertEquals(source[ordinal].rects, page.boundsForRange(start, start + 4), "第 $ordinal 页重复表头")
            val emoji = page.boundsForRange(start + 1, start + 3)
            assertEquals(1, emoji.size)
            assertEquals(emoji, page.boundsForRange(start + 2, start + 3))
            val hit = assertNotNull(index.hitTest(ordinal, emoji.single().center))
            assertEquals(DocumentPoint(path, 1), hit.point)
            assertEquals(0, index.pageForCfi(assertNotNull(hit.cfi)))
        }
    }

    @Test
    fun `增量追加和首批页淘汰后只在当前已交付来源中选择首次页`() = fixture { chapter, pages ->
        val cfi = ChapterCfiIndex(chapter)
        val path = chapter.resolveFragment("header") + 0
        val middle = assertNotNull(cfi.pointAt(path, 2))
        val incremental = ChapterPageIndex(chapter, pages.take(1))
        assertEquals(0, incremental.pageForCfi(middle))
        for (page in pages.drop(1)) {
            incremental.append(listOf(page))
            assertEquals(0, incremental.pageForCfi(middle))
            assertEquals(0, incremental.exactPageForCfi(middle))
        }
        val retained = pages.drop(1)
        val partial = ChapterPageIndex(chapter, retained)
        assertEquals(0, partial.pageForCfi(middle))
        assertEquals(0, partial.exactPageForCfi(middle))
        val range = DocumentRange(DocumentPoint(path, 0), DocumentPoint(path, 4))
        assertEquals(retained.indices.toList(), partial.boundsForRange(range).map { it.pageIndex })
        retained.indices.forEach { ordinal ->
            assertEquals(cfi.pointAt(path, 0), partial.cfiForPage(ordinal))
            assertTrue(partial.containsCfi(ordinal, middle))
        }
        val start = retained.first().textSlices.flatMap { it.tableSources }.flatMap { it.sourceRuns }
            .first { it.domPath == path }.firstOffset
        assertEquals(retained.first().boundsForRange(start, start + 4), partial.boundsForRange(range).first().rects)
    }

    private fun fixture(test: (EpubChapter, List<ReaderPage>) -> Unit) {
        val rows = (0..7).joinToString("") { "<tr><td>row${it}😀 text text text</td></tr>" }
        val body = "<table><thead><tr><th id='header'>A😀B</th></tr></thead><tbody>$rows</tbody></table>"
        val css = "html,body,table,th,td {margin:0;padding:0} " +
            "body {font-family:monospace;font-size:16px;line-height:24px} table {border-spacing:0}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 180, 100,
                TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr), trimTextEdges = false)
            assertTrue(pages.size >= 3)
            val path = chapter.resolveFragment("header") + 0
            assertTrue(pages.all { page -> page.textSlices.flatMap { it.tableSources }
                .any { line -> line.sourceRuns.any { it.domPath == path } } })
            assertTrue(pages.drop(1).all { it.firstOffset >= 4 })
            test(chapter, pages)
        }
    }
}
