package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.paintDisplayBoxPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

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

    @Test
    fun 图文换行后纯图片行不重绘上一行文字且保留图片锚点() {
        val page = render("<tr><td>ABC <img src='a.png'/></td></tr>", "table{width:100px}img{width:100%}")
        val image = page.images.single()
        assertEquals(100f, image.rect.width, .01f)
        assertEquals(50f, image.rect.height, .01f)
        val picture = page.textSlices.single { slice ->
            slice.tableSources.any { line -> line.sourceMarkers.any { it.domPath == image.domPath } }
        }
        // 模拟平台按高图片重新定位整段基线，令前行文字进入图片裁剪区。
        val shifted = picture.copy(origin = picture.origin.copy(y = image.rect.top))
        val replay = ReaderPage(page.spineIndex, page.chapterPath, page.viewportWidth, page.viewportHeight,
            page.firstOffset, page.endOffset, page.sourceText, page.firstCfi, page.endCfi, page.lines,
            page.images, page.backgrounds, page.textSlices.map { if (it === picture) shifted else it })
        val pixels = paintDisplayBoxPage(replay)
        fun hasInk(y: Int) = (0 until 100).any { x -> pixels.getRGB(x, y) != -1 }
        assertTrue((0 until image.rect.top.toInt()).any(::hasInk))
        assertTrue((image.rect.top.toInt() + 1 until image.rect.bottom.toInt()).none(::hasInk))
    }

    @Test
    fun 百分比图片按原宽参与自动分列且整行能放下时图文一起换页() {
        val css = "*{margin:0;padding:0;font-size:14px;line-height:20px}table{width:300px;border-collapse:collapse}img{width:100%}"
        val rows = "<tr><td><div><img src='a.png'/></div></td><td>第一行说明文字可以换行</td></tr>" +
            "<tr><td>第二行说明文字也会换行</td><td><div><img src='b.png'/></div></td></tr>"
        withEpubBook(progressBookEntries(listOf("<table>$rows</table>"), css)) { book ->
            val chapter = book.loadChapter(0)
            val root = styleChapter(chapter, book::readResource)
            val pages = paginateChapterWithImageMetadata(chapter, root, 320, 240, measurer, trimTextEdges = false,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication,
                imageFor = { if (it.endsWith("a.png")) ImageBitmap(600, 540) else ImageBitmap(700, 630) })
            assertEquals(2, pages.size)
            assertEquals(listOf(1, 1), pages.map { it.images.size })
            val images = pages.map { it.images.single() }
            assertEquals(139f, images.first().rect.width, 2f)
            assertEquals(161f, images.last().rect.width, 2f)
            for (image in images) assertEquals(image.rect.width * .9f, image.rect.height, .1f)
            assertTrue(pages.last().sourceText.contains("第二行"))
            assertEquals(ChapterTextCoordinates(chapter, root).text, pages.joinToString("") { it.sourceText })
        }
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
