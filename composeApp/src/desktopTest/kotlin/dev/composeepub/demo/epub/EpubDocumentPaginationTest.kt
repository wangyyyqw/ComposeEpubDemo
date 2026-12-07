package dev.composeepub.demo.epub

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class EpubDocumentPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `正式读取补head后行页CFI与完整文档一致而行框断行不变`() {
        val body = "<p id='p'>" + "前😀后正文测试 ".repeat(20) + "</p>"
        val reference = pages("<html><head></head><body>$body</body></html>")
        assertTrue(reference.size > 1)
        for (markup in listOf(body, "<html><body>$body</body></html>", "<!--前导--><HtMl><BoDy>$body</BoDy></HtMl>")) {
            val actual = pages(markup)
            assertEquals(reference.map { it.sourceText }, actual.map { it.sourceText })
            assertEquals(reference.map { it.firstCfi to it.endCfi }, actual.map { it.firstCfi to it.endCfi })
            assertEquals(reference.map { it.lines.map { line -> line.firstCfi to line.endCfi } }, actual.map { it.lines.map { line -> line.firstCfi to line.endCfi } })
            assertEquals(reference.map { it.lines.map { line -> line.rect } }, actual.map { it.lines.map { line -> line.rect } })
        }
    }

    @Test
    fun `正式分页不排入定义块且保留来源CFI与可读脚注`() {
        val body = """<p id="p">前😀<a href="#fn2">[2]</a> 后</p><p id="ordinary">普通正文</p>"""
        val notes = """<p id="fn2">旧式脚注😀</p><aside epub:type="footnote" id="n1"><p>标准脚注</p></aside><ol class="duokan-footnote-content"><li>多看注文</li></ol><ol class="reeden-footnote-content"><li>Reeden注文</li></ol>"""
        val reference = pages("<html><body>$body</body></html>")
        withEpubBook(documentEntries("<html xmlns:epub='http://www.idpf.org/2007/ops'><body>$body$notes</body></html>")) { book ->
            val chapter = book.loadChapter(0)
            val actual = paginateChapter(chapter, styleChapter(chapter, CssReaderStyle(fontSize = 18f)), 180, 100, measurer)
            assertEquals(reference.map { it.sourceText }, actual.map { it.sourceText })
            assertEquals(reference.map { it.firstCfi to it.endCfi }, actual.map { it.firstCfi to it.endCfi })
            assertEquals(reference.map { it.lines.map { line -> line.rect } }, actual.map { it.lines.map { line -> line.rect } })
            val cfi = ChapterCfiIndex(chapter)
            for (line in actual.flatMap { it.lines }) {
                assertNotNull(cfi.resolve(assertNotNull(line.firstCfi)))
                assertNotNull(cfi.resolve(assertNotNull(line.endCfi)))
            }
            val link = chapter.links.single { it.href == "#fn2" }
            assertEquals("旧式脚注😀", book.resolveLink(chapter, link.sourcePath)?.footnote?.text)
        }
    }

    private fun pages(markup: String): List<ReaderPage> {
        var result = emptyList<ReaderPage>()
        withEpubBook(documentEntries(markup)) { book ->
            val chapter = book.loadChapter(0)
            result = paginateChapter(chapter, styleChapter(chapter, CssReaderStyle(fontSize = 18f)), 180, 100, measurer)
        }
        return result
    }
}
