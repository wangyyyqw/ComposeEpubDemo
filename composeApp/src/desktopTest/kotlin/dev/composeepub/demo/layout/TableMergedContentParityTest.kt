package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class TableMergedContentParityTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val bitmap = ImageBitmap(64, 32)

    @Test
    fun 合并格图片按含列间距扣边框和内缩后的可用宽度求值() {
        val rows = "<tr><td colspan='2'><img src='a.png'/></td><td>C</td></tr>" +
            "<tr><td style='width:90px'>D</td><td>E</td><td>F</td></tr>"
        for (mode in listOf("fixed", "auto")) {
            val page = render(rows, "table{table-layout:$mode;border-spacing:4px 0}td{padding:4px;border:1px solid red}")
            val cells = page.tableFlowLines.single().cells
            val merged = cells.first().rect
            val picture = page.images.single()
            assertEquals(cells[2].rect.width + 4 + cells[3].rect.width, merged.width, .01f)
            assertEquals((merged.width - 10f) / 2, picture.rect.width, .01f, mode)
            assertEquals(picture.rect.width / 2f, picture.rect.height, .01f)
            // 纯图段锚定在插入点，不能给章节原文额外插入对象字符。
            assertEquals("CDEF", page.sourceText)
            assertEquals(0, picture.anchorOffset)
            assertNotNull(picture.cfi)
        }
    }

    @Test
    fun 单元格内含图盒按单格宽度扣除内缩再分配百分比且图注保留() {
        val rows = "<tr><td><div><img src='a.png'/><p>A</p></div></td>" +
            "<td><div><img src='b.png'/><p>B</p></div></td></tr>"
        val page = render(rows, "table{table-layout:fixed}div{width:100%;box-sizing:border-box;padding:5px;text-align:center}")
        val cells = page.tableFlowLines.single().cells
        assertEquals(2, page.images.size)
        page.images.forEachIndexed { i, picture ->
            assertEquals(70f, picture.rect.width, .01f)
            assertEquals(35f, picture.rect.height, .01f)
            assertEquals(cells[i].rect.center.x, picture.rect.center.x, 1f)
        }
        assertEquals("AB", page.sourceText)
        assertEquals(listOf(0, 1), page.images.map { it.anchorOffset })
    }

    private fun render(rows: String, extra: String): ReaderPage {
        val css = "*{padding:0;margin:0;border:0;text-indent:0;text-align:left;font-size:10px;line-height:10px}" +
            "table{width:300px;border-collapse:separate;border-spacing:0}img{width:50%}$extra"
        lateinit var page: ReaderPage
        withEpubBook(progressBookEntries(listOf("<table>$rows</table>"), css)) { book ->
            val chapter = book.loadChapter(0)
            val root = styleChapter(chapter, book::readResource)
            page = paginateChapterWithImageMetadata(chapter, root, 360, 500, measurer, trimTextEdges = false,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication, imageFor = { bitmap }).single()
            assertEquals(ChapterTextCoordinates(chapter, root).text, page.sourceText)
        }
        return page
    }
}
