package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

class TableRowBackgroundTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 折叠表格左右行缝连续且分离表格保留行圆角() {
        val rows = "<tr><td>A</td><td>B</td></tr>".repeat(2)
        val css = "tr{background:rgba(26,28,37,.7);border-radius:12px;overflow:hidden}"
        for (mode in listOf("collapse", "separate")) {
            val page = pages(rows, css + "table{border-collapse:$mode}").single()
            val image = paint(page)
            val edge = page.tableFlowLines.single().cells.first().rect.bottom.toInt()
            for (y in listOf(edge - 1, edge)) {
                val expected = if (mode == "collapse") image.getRGB(60, y) else Color.White.toArgb()
                assertEquals(expected, image.getRGB(1, y), mode)
                assertEquals(expected, image.getRGB(238, y), mode)
            }
        }
    }

    @Test
    fun 深色行的白字在浅色主题及续页保持可读() {
        val rows = "<tr><td>AB</td><td>CD</td></tr>".repeat(3)
        val css = "table{border-collapse:collapse}tr{background:rgba(26,28,37,.7)}" +
            "td{color:white;font:bold 20px monospace}td+td{color:#a8d8ff}"
        val pages = pages(rows, css, height = 85)
        assertEquals(2, pages.size)
        for (page in pages) {
            val image = paint(page, ReaderPaintPalette(Color.White, Color.DarkGray))
            val cell = page.tableFlowLines.first().cells.first().rect
            assertTrue((2..117).any { x -> (2..37).any { y ->
                image.getRGB(cell.left.toInt() + x, cell.top.toInt() + y) == Color.White.toArgb()
            } })
        }
    }

    @Test
    fun 自动布局按盒模型保留标签列最小宽度() {
        val rows = "<tr><td>A</td><td>${"B ".repeat(25)}</td></tr>"
        for ((sizing, expected) in listOf("content-box" to 150f, "border-box" to 120f)) {
            val css = "table{table-layout:auto}td:first-child{min-width:120px;padding:0 15px;box-sizing:$sizing}"
            val cells = pages(rows, css).first().tableFlowLines.first().cells
            assertEquals(expected, cells.first().rect.width, .01f)
            assertEquals(240f, cells.last().rect.right, .01f)
        }
    }

    @Test
    fun `跨行格保留起始行底色 格间距和隐藏空格露出表格底色`() {
        val rows = "<tr class='red'><td rowspan='3'>A</td><td>B</td></tr>" +
            "<tr><td style='empty-cells:hide;background:yellow'></td></tr>" +
            "<tr><td>C</td></tr>"
        val css = "table{border-spacing:8px 6px;background:#123456} tr{background:blue} .red{background:red}"
        val page = pages(rows, css).single()
        val image = paint(page)
        val cells = page.tableFlowLines.single().cells.map { it.rect }
        val y = cells[2].center.y.toInt()
        assertEquals(Color.Red.toArgb(), image.getRGB(20, y))
        assertEquals(0xFF123456.toInt(), image.getRGB(cells[0].right.toInt() + 4, 12))
        assertEquals(0xFF123456.toInt(), image.getRGB(180, y))
        assertEquals(Color.Blue.toArgb(), image.getRGB(180, cells.last().center.y.toInt()))
    }

    @Test
    fun `半透明行底在小数行界不重复混色或露出底色`() {
        val rows = "<tr><td>A</td><td>B</td></tr><tr><td>C</td><td>D</td></tr>"
        val page = pages(rows, "table{border-collapse:collapse}td{height:40.3px}tr{background:rgba(0,0,0,.7)}").single()
        val image = paint(page)
        val edge = page.tableFlowLines.single().cells.first().rect.bottom.toInt()
        val color = image.getRGB(100, edge - 2)
        assertEquals(color, image.getRGB(100, edge))
        assertEquals(color, image.getRGB(100, edge + 1))
    }

    @Test
    fun `分页重复表头和跨页续格分别沿用原行背景且不重复正文`() {
        val rows = "<thead><tr><th>H</th><th>I</th></tr></thead><tbody>" +
            "<tr class='red'><td rowspan='2'>A</td><td>B</td></tr><tr><td>C</td></tr></tbody>"
        val css = "thead tr{background:lime} tbody tr{background:blue} .red{background:red}"
        val split = pages(rows, css, height = 100)
        assertEquals(2, split.size)
        assertEquals("HIABC", split.joinToString("") { it.sourceText })
        split.forEachIndexed { index, page ->
            val image = paint(page)
            assertEquals(Color.Green.toArgb(), image.getRGB(20, 10))
            assertEquals(Color.Red.toArgb(), image.getRGB(20, 60))
            assertEquals((if (index == 0) Color.Red else Color.Blue).toArgb(), image.getRGB(180, 60))
        }
    }

    @Test
    fun `行的图片和渐变以完整行定位 单元格自有底色仍在上层`() {
        val rows = "<tr><td>A</td><td>B</td><td style='background:lime'>C</td></tr>"
        val css = "tr{background-image:url(tile.png),linear-gradient(blue,blue);" +
            "background-size:50% 100%,100% 100%;background-repeat:no-repeat}"
        val page = pages(rows, css).single()
        val image = paint(page)
        assertEquals(Color.Red.toArgb(), image.getRGB(90, 12))
        assertEquals(Color.Blue.toArgb(), image.getRGB(140, 12))
        assertEquals(Color.Green.toArgb(), image.getRGB(210, 12))
        val plain = pages(rows, "").single()
        assertEquals(plain.firstCfi to plain.endCfi, page.firstCfi to page.endCfi)
        assertEquals(plain.tableLines.map { it.rect }, page.tableLines.map { it.rect })
    }

    private fun pages(rows: String, css: String, height: Int = 240): List<ReaderPage> {
        val base = "html,body,table,tr,td,th{padding:0;margin:0;color:transparent}" +
            "table{width:240px;table-layout:fixed;border-spacing:0}td,th{height:40px}"
        val tile = Surface.makeRasterN32Premul(8, 8).use {
            it.canvas.clear(Color.Red.toArgb())
            it.makeImageSnapshot().toComposeImageBitmap()
        }
        var result = emptyList<ReaderPage>()
        withEpubBook(progressBookEntries(listOf("<table>$rows</table>"), base + css)) { book ->
            val chapter = book.loadChapter(0)
            result = paginateChapter(chapter, styleChapter(chapter), 240, height, measurer,
                trimTextEdges = false, imageFor = { tile })
        }
        return result
    }

    private fun paint(page: ReaderPage, palette: ReaderPaintPalette? = null): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
                drawRect(Color.White)
                drawReaderPage(page, palette?.let { prepareReaderPagePaint(page, it) })
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
            }
        }
}
