package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TableInlineBoxTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `单元格与正文的行内盒及纯盒行按实际外框参与对齐`() {
        val body = "<table><tr><td>左</td><td class='grade'><span class='tag'>SSS</span></td></tr></table>" +
            "<p class='align'><span class='tag'>SSS</span></p>"
        val css = "html,body{margin:0;padding:0;font-size:16px;line-height:20px}" +
            "table{width:200px;table-layout:fixed;border-collapse:collapse} td{padding:0;width:100px}" +
            ".grade,.align{text-align:right;text-align-last:right;white-space:nowrap}" +
            ".align{margin:0;width:150px}" +
            ".tag{display:inline-block;width:40px;padding:2px 6px;border:2px solid #000;background:#eee;" +
            "line-height:20px;font-size:10px;text-align:left}"
        val page = render(body, css)
        val boxes = page.inlineBoxes
        assertEquals(2, boxes.size)
        val cellBox = boxes.first { it.rect.right > 180f }
        val textBox = boxes.first { it.rect.right < 180f }
        assertEquals(56f, cellBox.rect.width, .01f)
        assertEquals(28f, cellBox.rect.height, .01f)
        assertEquals(200f, cellBox.rect.right, .01f)
        assertEquals(56f, textBox.rect.width, .01f)
        assertEquals(150f, textBox.rect.right, .01f)

        val cellLine = page.tableLines.single { line ->
            val text = line.textLayout.layoutInput.text.text
            line.paintGroupId != cellBox.paintGroupId && text == "\uFFFC"
        }
        assertEquals(cellBox.rect.left, cellLine.rect.left, .01f)
        assertEquals(cellBox.rect.right, cellLine.rect.right, .01f)
        assertTrue(page.tableLines.any { line ->
            line.paintGroupId == cellBox.paintGroupId &&
                line.textLayout.layoutInput.text.text.substring(line.layoutStart, line.layoutEnd) == "SSS"
        })
        val textLine = page.lines.single()
        assertEquals(textBox.rect.left, textLine.rect.left, .01f)
        assertEquals(textBox.rect.right, textLine.rect.right, .01f)
        assertTrue(page.backgrounds.any { it.rect == cellBox.rect })
        assertTrue(page.backgrounds.any { it.rect == textBox.rect })
    }

    private fun render(body: String, css: String): ReaderPage {
        lateinit var page: ReaderPage
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseFontSize = 16f, baseLineHeight = 1.25f)
            page = paginateChapter(chapter, styled, 240, 400, measurer, trimTextEdges = false) { null }.single()
        }
        return page
    }
}
