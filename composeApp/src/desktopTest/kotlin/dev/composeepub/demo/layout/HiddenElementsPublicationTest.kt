package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** 对齐 Flutter 块树硬隐藏标签与 noembed 的作者 display 覆盖。 */
class HiddenElementsPublicationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val reset = "html,body,p{margin:0;padding:0}body{font-size:16px;line-height:24px}"
    private val hiddenBody = "<p id='hidden-test'>甲<datalist><option>DL不应入正文</option></datalist>" +
        "<noframes>NF不应入正文</noframes><basefont>BF不应入正文</basefont>" +
        "<noembed>NE默认不应入正文</noembed>乙</p>"

    @Test
    fun `默认隐藏标签不进入分页公共坐标或CFI`() {
        assertPublication(hiddenBody, "甲乙")
    }

    @Test
    fun `作者display只恢复noembed其余标签仍由块树硬隐藏`() {
        for (display in listOf("block", "inline")) {
            assertPublication(
                hiddenBody,
                "甲NE默认不应入正文乙",
                "datalist,noframes,basefont,noembed{display:$display}",
            )
        }
    }

    private fun assertPublication(body: String, expected: String, extraCss: String = "") {
        withEpubBook(progressBookEntries(listOf(body), reset + extraCss)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter)
            val pages = paginateChapter(chapter, styled, 400, 400, measurer)
            assertEquals(expected, pages.joinToString("") { it.sourceText })
            val coordinates = ChapterTextCoordinates(chapter, styled)
            assertEquals(expected, coordinates.text)
            val cfi = ChapterCfiIndex(chapter)
            for (run in pages.flatMap { it.lines }.flatMap { it.sourceRuns }) {
                val start = run.domStart ?: continue
                val point = assertNotNull(cfi.pointAt(run.domPath, start))
                assertEquals(start, assertNotNull(cfi.resolve(point)).offset)
            }
            assertNotNull(cfi.resolve(assertNotNull(pages.last().endCfi)))
        }
    }
}
