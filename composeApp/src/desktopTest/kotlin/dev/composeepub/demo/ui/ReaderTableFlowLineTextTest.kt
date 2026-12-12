package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.withImages
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 固定 Flutter 的公共同输入对照：表格外层显示行为空，命中终点不等于格内字形底边。 */
class ReaderTableFlowLineTextTest {
    @Test
    fun `普通行之后的格内下内缩仍命中表格空行`() = withTableFlowReader(
        tableFlowBody(), "td{padding:20px 0 30px}",
    ) { reader, pages ->
        assertEquals("BEFORECELLAFTER", pages.joinToString("") { it.sourceText })
        val page = pages.single()
        assertEquals(page.tableFlowLines, page.withImages(emptyList()).tableFlowLines)
        assertEquals(page.tableFlowLines, reader.scrollPages.single().segment.content.tableFlowLines)
        reader.expectTableFlowLine(0, 0f, "BEFORE")
        reader.expectTableFlowLine(0, 70f, "")
        reader.expectTableFlowLine(0, 95f, "AFTER")
    }

    @Test
    fun `空格没有文字来源也保留真实表格显示流`() = withTableFlowReader(
        tableFlowBody(cell = ""), "td{height:70px;padding:20px 0 30px}",
    ) { reader, pages ->
        assertTrue(pages.single().tableLines.isEmpty())
        assertEquals("BEFOREAFTER", pages.single().sourceText)
        reader.expectTableFlowLine(0, 80f, "")
        reader.expectTableFlowLine(0, 145f, "AFTER")
    }

    @Test
    fun `上置caption后间距和格内尾白均归表格空行`() = withTableFlowReader(
        tableFlowBody(caption = "<caption>CAPTION</caption>"),
        "td{padding:12px 0 30px}caption{margin-top:3px;margin-bottom:7px}",
    ) { reader, _ ->
        reader.expectTableFlowLine(0, 30f, "CAPTION")
        reader.expectTableFlowLine(0, 45f, "")
        reader.expectTableFlowLine(0, 90f, "")
        reader.expectTableFlowLine(0, 119f, "AFTER")
    }

    @Test
    fun `下置caption在表格空行之后且其尾白取后文`() = withTableFlowReader(
        tableFlowBody(caption = "<caption>CAPTION</caption>"),
        "table{caption-side:bottom}td{padding:12px 0 30px}caption{margin-top:3px;margin-bottom:7px}",
    ) { reader, _ ->
        reader.expectTableFlowLine(0, 70f, "")
        reader.expectTableFlowLine(0, 90f, "CAPTION")
        reader.expectTableFlowLine(0, 110f, "AFTER")
    }

    @Test
    fun `重复表头续片的最后格尾白不提前取后文`() = withTableFlowReader(
        "<p>BEFORE</p><table><thead><tr><th>HEADER</th></tr></thead><tbody>" +
            (0..9).joinToString("") { "<tr><td>ROW$it</td></tr>" } + "</tbody></table><p>AFTER</p>",
        "th,td{padding:2px 0 8px}", height = 120,
    ) { reader, pages ->
        assertEquals(4, pages.size)
        assertEquals(1, Regex("HEADER").findAll(pages.joinToString("") { it.sourceText }).count())
        for (page in 1..2) {
            assertEquals(120f, pages[page].tableFlowLines.single().bottom)
            reader.expectTableFlowLine(page, 10f, "")
            reader.expectTableFlowLine(page, 119f, "")
        }
        reader.expectTableFlowLine(3, 85f, "")
        reader.expectTableFlowLine(3, 95f, "AFTER")
    }

    @Test
    fun `负外边距重叠仍按原始流序先命中表格`() = withTableFlowReader(
        tableFlowBody(), "table{margin-top:-8px;margin-bottom:-12px}td{padding:12px 0 30px}",
    ) { reader, _ ->
        reader.expectTableFlowLine(0, 65f, "")
        reader.expectTableFlowLine(0, 75f, "AFTER")
    }

    @Test
    fun `表格自身下padding属于尾白不延长空显示行`() = withTableFlowReader(
        tableFlowBody(), "table{padding-top:12px;padding-bottom:25px}td{padding:12px 0 30px}",
    ) { reader, _ ->
        reader.expectTableFlowLine(0, 80f, "")
        reader.expectTableFlowLine(0, 100f, "AFTER")
    }

    @Test
    fun `超高单行表格保留超出分页视口的真实流高`() = withTableFlowReader(
        tableFlowBody(), "td{padding:20px 0 140px}", height = 120,
    ) { reader, pages ->
        assertEquals(3, pages.size)
        val table = reader.scrollPages.single { it.pageIndex == 1 }.segment
        assertTrue(table.extent >= 180f)
        assertEquals(180f, table.content.tableFlowLines.single().bottom)
        reader.expectTableFlowLine(1, 150f, "")
        reader.expectTableFlowLine(2, 0f, "AFTER")
    }

    @Test
    fun `普通文字尾裁不扩展表格显示行底边`() = withTableFlowReader(
        tableFlowBody(), "td{padding:12px 0 30px}p{font-size:16px;line-height:40px}",
    ) { reader, _ ->
        reader.expectTableFlowLine(0, 70f, "")
        reader.expectTableFlowLine(0, 95f, "AFTER")
    }

    @Test
    fun `真实续页滚动只补页首trim不把普通文字尾裁加给表格`() = withTableFlowReader(
        "<p>FIRST<br/>SECOND<br/>THIRD<br/>FOURTH</p>" +
            "<table><tr><td>CELL</td></tr></table><p>AFTER</p>",
        "td{padding:12px 0 30px}p{line-height:40px}", height = 120,
    ) { reader, pages ->
        val index = pages.indexOfFirst { it.tableFlowLines.isNotEmpty() }
        assertTrue(index > 0)
        val raw = pages[index]
        val shift = raw.lines.first().textTopTrim
        assertTrue(shift > 0f, "正式分页续页确实发生了页首文字裁边")
        val scroll = reader.scrollPages.single { it.pageIndex == index }.segment.content
        assertEquals(raw.tableFlowLines.single().bottom + shift, scroll.tableFlowLines.single().bottom)
        assertEquals(raw.tableFlowLines.single().order, scroll.tableFlowLines.single().order)
        val cell = raw.tableFlowLines.single().cells.single()
        assertEquals(cell.copy(rect = cell.rect.translate(0f, shift)), scroll.tableFlowLines.single().cells.single())
        reader.expectTableFlowLine(index, scroll.tableFlowLines.single().bottom - 5f, "")
    }

    @Test
    fun `画廊帧改写视口高后仍保留真实表格空流`() = withTableFlowReader(
        "<div class='duokan-image-gallery'><div class='duokan-image-gallery-cell'>" +
            tableFlowBody() + "</div></div>", "td{padding:20px 0 30px}",
    ) { _, pages ->
        val frame = pages.single().galleries.single().frames.single().pages.single()
        val flow = frame.tableFlowLines.single()
        assertEquals(frame.lines.first().rect.bottom + 70f, flow.bottom)
        assertTrue(flow.order > frame.lines.first().paintOrder)
        assertTrue(flow.order < frame.lines.last().paintOrder)
    }
}

private fun tableFlowBody(cell: String = "CELL", caption: String = ""): String =
    "<p>BEFORE</p><table>$caption<tr><td>$cell</td></tr></table><p>AFTER</p>"

private fun ReaderSession.expectTableFlowLine(page: Int, offset: Float, text: String) {
    stageScrollPosition(0, page, offset, navigationVersion)
    assertEquals(text, currentLineText, "页$page，偏移$offset")
}

private fun withTableFlowReader(
    body: String,
    css: String,
    height: Int = 320,
    test: suspend (ReaderSession, List<ReaderPage>) -> Unit,
) = withEpubBook(progressBookEntries(listOf(body),
    "html,body,p,table,caption,td,th{margin:0;padding:0}body{font-size:16px;line-height:20px}" +
        "table{width:100%;border-spacing:0}td,th{font-size:16px;line-height:20px}" + css,
)) { book ->
    runBlocking {
        val job = Job(coroutineContext[Job])
        val fonts = BookFonts { null }
        val resolver = createFontFamilyResolver()
        val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job))
        try {
            reader.setEpubContentSize(IntSize(240, height), TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr))
            withTimeout(5_000) { while (reader.currentPage == null || reader.currentChapterPending) delay(1) }
            val pages = (0 until assertNotNull(reader.currentChapterPageCount)).map { index ->
                reader.commit(PageTarget(0, index))
                assertNotNull(reader.currentPage)
            }
            reader.commit(PageTarget(0, 0))
            reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
            test(reader, pages)
        } finally { job.cancelAndJoin(); fonts.close() }
    }
}
