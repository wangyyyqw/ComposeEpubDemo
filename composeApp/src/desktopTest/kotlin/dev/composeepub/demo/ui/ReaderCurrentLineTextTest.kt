package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 从正式 EPUB、分页和连续片段读取显示行，原文与 CFI 始终沿用原位置合同。 */
class ReaderCurrentLineTextTest {
    @Test
    fun `横排行文本取显示索引保留转换空白与换行范围`() = withLineReader(
        "<p>  straße\tA😀  <br/>second row</p>",
        "p{white-space:pre-wrap;text-transform:uppercase;tab-size:4;font-size:16px;line-height:20px}",
    ) { reader, _, measurer ->
        assertEquals("", reader.currentLineText)
        reader.setEpubContentSize(IntSize(360, 180), measurer)
        awaitLine { reader.currentPage != null && !reader.currentChapterPending }
        val page = assertNotNull(reader.currentPage)
        val first = page.lines.first()
        val expected = first.textLayout.layoutInput.text.text.substring(first.layoutStart, first.layoutEnd).trim()
        assertTrue(expected.contains("STRAßE"), "冻结 Dart 的 ß 不扩展为 SS")
        assertNotEquals(page.sourceText.trim(), expected)
        assertEquals(expected, reader.currentLineText)
        val cfi = reader.currentCfi
        val source = page.sourceText
        repeat(2) { assertEquals(expected, reader.currentLineText) }
        assertEquals(cfi, reader.currentCfi)
        assertEquals(source, page.sourceText)

        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        val segment = reader.scrollPages.first().segment
        val second = segment.content.lines.last()
        reader.stageScrollPosition(0, segment.pageIndex, second.rect.top, reader.navigationVersion)
        assertEquals("SECOND ROW", reader.currentLineText)
    }

    @Test
    fun `连续段间空白取下一行尾白取末行且不借逻辑内点裁原文`() = withLineReader(
        "<p>前行</p><p style='margin-top:30px;margin-bottom:35px'>后行</p>",
    ) { reader, book, measurer ->
        reader.setEpubContentSize(IntSize(240, 220), measurer)
        awaitLine { reader.currentPage != null && !reader.currentChapterPending }
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        val segment = reader.scrollPages.first().segment
        val lines = segment.content.lines
        assertEquals(2, lines.size)
        assertTrue(lines[1].rect.top > lines[0].rect.bottom)
        val cfi = ChapterCfiIndex(book.loadChapter(0))
        val run = lines[1].sourceRuns.first()
        val target = assertNotNull(cfi.pointAt(run.domPath, run.domStart + 1))
        reader.navigate(dev.composeepub.demo.navigation.ReaderNavigationTarget.Cfi(target))
        awaitLine { reader.scrollRestorePosition != null }
        assertEquals(target, reader.readingCfi)
        assertEquals("后行", reader.currentLineText)

        reader.stageScrollPosition(0, segment.pageIndex, lines[0].rect.bottom + 1f, reader.navigationVersion)
        assertEquals("后行", reader.currentLineText)
        reader.stageScrollPosition(0, segment.pageIndex, segment.extent, reader.navigationVersion)
        assertEquals("后行", reader.currentLineText)
    }

    @Test
    fun `块图命中空显示行而同行图片保留真实占位字符`() = withLineReader(
        "<img src='pixel.png' style='display:block;width:30px;height:35px'/>" +
            "<p>A<img src='pixel.png' style='width:10px;height:10px'/>B</p>",
    ) { reader, _, measurer ->
        reader.setEpubContentSize(IntSize(240, 180), measurer)
        awaitLine { reader.currentPage != null && !reader.currentChapterPending }
        val page = assertNotNull(reader.currentPage)
        val source = page.sourceText
        assertEquals(2, page.images.size)
        assertEquals("", reader.currentLineText, "首个块图片的 layout.text 确为空")
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        val segment = reader.scrollPages.first().segment
        val line = segment.content.lines.single()
        reader.stageScrollPosition(0, segment.pageIndex, line.rect.top, reader.navigationVersion)
        assertEquals("A\uFFFCB", reader.currentLineText)
        assertEquals(source, page.sourceText, "读取显示行不改变既有图片原文占位合同")
    }

    @Test
    fun `纯表首尾页和重复表头均保留外层空显示行`() = withLineReader(
        "<table><thead><tr><th>重复头</th></tr></thead><tbody>" +
            (0..18).joinToString("") { "<tr><td>格$it</td></tr>" } + "</tbody></table>",
        "table{width:100%;border-spacing:0}td,th{padding:0;font-size:16px;line-height:20px}",
    ) { reader, _, measurer ->
        reader.setEpubContentSize(IntSize(240, 100), measurer)
        awaitLine { reader.currentPage != null && !reader.currentChapterPending }
        val pageCount = assertNotNull(reader.currentChapterPageCount)
        assertTrue(pageCount > 1)
        for (index in 0 until pageCount) {
            reader.commit(PageTarget(0, index))
            assertNotNull(reader.currentCfi, "表格的真实格内来源仍可定位")
            assertEquals("", reader.currentLineText)
        }
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        for (source in reader.scrollPages) {
            assertTrue(source.segment.content.textSlices.any { it.tableSources.isNotEmpty() })
            reader.stageScrollPosition(0, source.pageIndex, 0f, reader.navigationVersion)
            assertEquals("", reader.currentLineText)
        }
    }

    @Test
    fun `caption保留独立显示文字而重复表头沿外层空显示行`() = withLineReader(
        "<table><caption>表题</caption><thead><tr><th>重复头</th></tr></thead><tbody>" +
            (0..18).joinToString("") { "<tr><td>格$it</td></tr>" } + "</tbody></table>",
        "table{width:100%;border-spacing:0}td,th{padding:0;font-size:16px;line-height:20px}",
    ) { reader, _, measurer ->
        reader.setEpubContentSize(IntSize(240, 100), measurer)
        awaitLine { reader.currentPage != null && !reader.currentChapterPending }
        assertEquals("表题", reader.currentLineText)
        reader.commit(PageTarget(0, 1))
        assertEquals("", reader.currentLineText, "重复表头的格内文字不能冒充表格外层显示行")
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        val source = reader.scrollPages.first { it.pageIndex == 1 }
        assertTrue(source.segment.content.textSlices.any { it.tableSources.isNotEmpty() })
        reader.stageScrollPosition(0, source.pageIndex, 0f, reader.navigationVersion)
        assertEquals("", reader.currentLineText)
    }

    @Test
    fun `竖排按逻辑列序取完整显示行不按物理横坐标排序`() {
        for (mode in listOf("vertical-rl", "vertical-lr")) withLineReader(
            "<p>甲乙丙丁戊己庚辛壬癸子丑寅卯辰巳午未申酉</p>",
            "p{writing-mode:$mode;height:64px;font-size:16px;line-height:20px}",
        ) { reader, _, measurer ->
            reader.setEpubContentSize(IntSize(200, 160), measurer)
            awaitLine { reader.currentPage != null && !reader.currentChapterPending }
            val first = assertNotNull(reader.currentPage).lines.first()
            val expected = first.textLayout.layoutInput.text.text.substring(first.layoutStart, first.layoutEnd).trim()
            assertEquals(expected, reader.currentLineText)
            reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
            val segment = reader.scrollPages.first().segment
            val columns = segment.content.lines
            assertTrue(columns.size > 1)
            val second = columns[1]
            reader.stageScrollPosition(0, segment.pageIndex, columns[0].rect.bottom, reader.navigationVersion)
            val afterFirst = second.textLayout.layoutInput.text.text.substring(second.layoutStart, second.layoutEnd).trim()
            assertEquals(afterFirst, reader.currentLineText)
        }
    }
}

private fun withLineReader(
    body: String,
    css: String = "",
    test: suspend (ReaderSession, EpubBook, TextMeasurer) -> Unit,
) = withEpubBook(progressBookEntries(listOf(body),
    "html,body,p,table,caption,td,th{margin:0;padding:0}body{font-size:16px;line-height:20px}" + css,
).toMutableMap().apply {
    val png = ByteArrayOutputStream().also { output ->
        check(ImageIO.write(BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", output))
    }.toByteArray()
    this["OPS/pixel.png"] = png
    this["OPS/book.opf"] = getValue("OPS/book.opf").decodeToString().replace("</manifest>",
        "<item id='pixel' href='pixel.png' media-type='image/png'/></manifest>").encodeToByteArray()
}) { book ->
    runBlocking {
        val job = Job(coroutineContext[Job])
        val fonts = BookFonts { null }
        val resolver = createFontFamilyResolver()
        val reader = ReaderSession(book, { _: ByteArray -> ImageBitmap(1, 1) }, fonts, lazyOf(resolver),
            CoroutineScope(coroutineContext + job))
        try { test(reader, book, TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)) }
        finally { job.cancelAndJoin(); fonts.close() }
    }
}

private suspend fun awaitLine(condition: () -> Boolean) {
    withTimeout(5_000) { while (!condition()) delay(1) }
}
