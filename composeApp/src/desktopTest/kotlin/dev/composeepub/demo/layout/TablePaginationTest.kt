package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.hitTest
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Surface
import org.jetbrains.skia.EncodedImageFormat

class TablePaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `格首显式换行下移一行且不增加原文偏移`() {
        val title = EpubElement("td", emptyMap(), listOf(
            EpubText("  "), EpubElement("br", emptyMap(), emptyList()), EpubText("  卷"),
        ))
        val chapter = chapter(table(row(title, cell("部"))), css = "td { vertical-align: text-top }")
        val pages = pages(chapter)
        assertSource(chapter, pages, "卷部")
        val lines = pages.single().tableLines.filter { it.sourceRuns.isNotEmpty() }
        assertClose(20f, lines.first().rect.top - lines.last().rect.top)
    }

    @Test
    fun `两列两行表格按格流排并保持 DOM 原文顺序`() {
        val chapter = chapter(
            table(
                row(cell("A"), cell("B")),
                row(cell("C"), cell("D")),
            ),
            css = "td { background: red; border: 1px solid black }",
        )
        val pages = pages(chapter)
        assertEquals(listOf("ABCD"), pages.map(ReaderPage::sourceText))
        assertSource(chapter, pages, "ABCD")
        val cells = pages.single().textSlices
        assertEquals(4, cells.size)
        val backgrounds = pages.single().backgrounds
        assertEquals(4, backgrounds.size)
        assertTrue(pages.single().borders.size >= 4)
        val lines = pages.single().textSlices.map { it.origin.x }
        assertEquals(2, lines.distinct().size)
        assertEquals(4, pages.single().tableLines.size)
        val page = pages.single()
        val center = page.textSlices.first().origin + androidx.compose.ui.geometry.Offset(3f, 3f)
        assertNotNull(ChapterPageIndex(chapter, pages).hitTest(0, center))
    }

    @Test
    fun `colspan 与 rowspan 改变格宽和行高`() {
        val html = table(
            row(cell("合并", colspan = 2), cell("旁")),
            row(cell("跨行", rowspan = 2), cell("右一")),
            row(cell("右二")),
        )
        val chapter = chapter(html, css = "td { background: white; border: 1px solid black }")
        val page = pages(chapter).single()
        val backgrounds = page.backgrounds
        val merged = backgrounds[0]
        val single = backgrounds[2]
        assertTrue(merged.rect.width > single.rect.width)
        val spanning = backgrounds[2]
        val right1 = backgrounds[3]
        val right2 = backgrounds[4]
        assertTrue(spanning.rect.height > right1.rect.height)
        assertTrue(spanning.rect.height > right2.rect.height)
        assertSource(chapter, listOf(page), "合并旁跨行右一右二")
    }

    @Test
    fun `表头跨页重复绘制但不重复原文`() {
        val rows = buildList {
            add(row(th("列"), th("值")))
            repeat(8) { add(row(cell("行$it"), cell("值$it"))) }
        }
        val chapter = chapter(
            EpubElement("table", emptyMap(), listOf(
                EpubElement("thead", emptyMap(), listOf(rows.first())),
                EpubElement("tbody", emptyMap(), rows.drop(1)),
            )),
            css = "table { border-spacing: 0 } td, th { padding: 2px }",
        )
        val pages = pages(chapter, height = 120)
        assertTrue(pages.size >= 2)
        val source = pages.joinToString("", transform = ReaderPage::sourceText)
        assertEquals("列值" + (0..7).joinToString("") { "行${it}值${it}" }, source)
        assertSource(chapter, pages, source)
        val repeatedHeaders = pages.drop(1).count { page ->
            page.textSlices.any { slice -> slice.layout.layoutInput.text.text == "列" }
        }
        assertEquals(pages.size - 1, repeatedHeaders)
    }

    @Test
    fun `单元格 padding 与 vertical align 实际影响文字位置`() {
        val chapter = chapter(
            table(row(
                EpubElement("td", mapOf("style" to "padding:8px; vertical-align:bottom; height:80px"), listOf(EpubText("底"))),
                EpubElement("td", mapOf("style" to "padding:2px; vertical-align:top"), listOf(EpubText("顶"))),
            )),
            css = "td { background-color: white; border: 1px solid black }",
        )
        val page = pages(chapter).single()
        val slices = page.textSlices
        val low = slices.first { it.layout.layoutInput.text.text == "底" }
        val high = slices.first { it.layout.layoutInput.text.text == "顶" }
        val cells = page.backgrounds.sortedBy { it.rect.left }
        assertTrue(low.top > high.top + 20f)
        assertEquals(cells.first().rect.left + 8f + 1f, low.origin.x, .01f)
        assertEquals(cells.last().rect.left + 2f + 1f, high.origin.x, .01f)
    }

    @Test
    fun `border spacing、列声明宽与单元格背景边框进入正式页面`() {
        val chapter = chapter(
            table(row(cell("一"), cell("二", style = "width:40px"))),
            css = """
                table { border-spacing: 4px; width: 220px; border-collapse: separate }
                td { background-color: #ff0000; border: 1px solid #000000; padding: 2px }
            """.trimIndent(),
        )
        val page = pages(chapter).single()
        assertEquals(2, page.backgrounds.size)
        assertEquals(2, page.borders.size)
        assertEquals(4f, page.backgrounds.first().rect.left, .01f)
        assertTrue(page.backgrounds.all { it.color == androidx.compose.ui.graphics.Color(0xFFFF0000) })
        val pixels = paint(page)
        assertEquals(0xFFFF0000.toInt(), pixels.getRGB(5, 5))
    }

    @Test
    fun `fixed 表格按列与首行声明固定边界后续长文只增加行高`() {
        val longText = "固定列宽不变，长文本只增加当前行高度。"
        val node = EpubElement("table", emptyMap(), listOf(
            EpubElement("colgroup", emptyMap(), listOf(
                EpubElement("col", mapOf("style" to "width:70px"), emptyList()),
                EpubElement("col", emptyMap(), emptyList()),
                EpubElement("col", emptyMap(), emptyList()),
            )),
            EpubElement("thead", emptyMap(), listOf(row(
                th("第一"), th("第二", style = "width:60px"), th("第三"),
            ))),
            EpubElement("tbody", emptyMap(), listOf(
                row(cell(longText), cell("正文二"), cell("正文三")),
                row(cell("短一"), cell("短二"), cell("短三")),
                row(cell("末一"), cell("末二"), cell("末三")),
            )),
        ))
        val chapter = chapter(
            node,
            css = "table { width:240px; table-layout:fixed; border-spacing:2px } " +
                "td, th { padding:2px; border:1px solid black; background:white }",
        )
        val rendered = pages(chapter, height = 150)
        assertTrue(rendered.size >= 2)
        assertSource(chapter, rendered, "第一第二第三${longText}正文二正文三短一短二短三末一末二末三")

        val cellRects = rendered.flatMap { page -> page.backgrounds.map { it.rect } }
        val starts = cellRects.map { it.left }.distinct().sorted()
        assertEquals(3, starts.size)
        assertClose(2f, starts[0])
        assertClose(80f, starts[1])
        assertClose(148f, starts[2])
        assertTrue(cellRects.filter { it.left == starts[0] }.all { it.width == 76f })
        assertTrue(cellRects.filter { it.left == starts[1] }.all { it.width == 66f })
        assertTrue(cellRects.filter { it.left == starts[2] }.all { it.width == 90f })

        val headerHeight = cellRects.first { it.left == starts[0] && it.height < 40f }.height
        val longRowHeight = cellRects.first { it.left == starts[0] && it.height > 40f }.height
        assertTrue(longRowHeight > headerHeight)
    }

    @Test
    fun `fixed 首行跨列格按跨度分配宽度并保留显式列声明`() {
        val longText = "后续长文按固定列宽换行".repeat(3)
        for (declared in listOf(false, true)) {
            val firstCol = if (declared) mapOf("style" to "width:80px") else emptyMap()
            val cols = EpubElement("colgroup", emptyMap(), listOf(
                EpubElement("col", firstCol, emptyList()),
                EpubElement("col", emptyMap(), emptyList()),
                EpubElement("col", emptyMap(), emptyList()),
            ))
            val node = table(
                cols,
                row(cell("合并", colspan = 2, style = "width:120px"), cell("首行")),
                row(cell(longText), cell("短"), cell("末")),
                row(cell("短"), cell("短"), cell("末")),
            )
            val chapter = chapter(node, css = "table{width:300px;table-layout:fixed;border-spacing:0}" +
                "td{padding:0;border:none;background:white}")
            val page = pages(chapter, height = 500).single()
            val rows = page.backgrounds.map { it.rect }.groupBy { it.top }.toSortedMap().values.toList()
            val firstWidth = if (declared) 80f else 60f
            val mergedWidth = firstWidth + 60f
            assertEquals(3, rows.size)
            assertEquals(listOf(mergedWidth, 300f - mergedWidth), rows[0].map { it.width })
            for (row in rows.drop(1)) {
                assertEquals(listOf(0f, firstWidth, mergedWidth), row.map { it.left })
                assertEquals(listOf(firstWidth, 60f, 300f - mergedWidth), row.map { it.width })
            }
            assertTrue(rows[1].first().height > rows[2].first().height)
            assertSource(chapter, listOf(page), "合并首行${longText}短末短短末")
        }
    }

    @Test
    fun `fixed 无表宽时占满容器且后续内容不改列边界`() {
        val longText = "后续内容".repeat(8)
        val chapter = chapter(
            table(
                row(cell("指定宽", style = "width:70px"), cell("首行二"), cell("首行三")),
                row(cell(longText), cell("后续二"), cell("后续三")),
            ),
            css = "table { table-layout:fixed; border-spacing:3px } " +
                "td { padding:2px; background:white }",
        )
        val rendered = pages(chapter)
        assertSource(chapter, rendered, "指定宽首行二首行三${longText}后续二后续三")

        val cellRects = rendered.flatMap { page -> page.backgrounds.map { it.rect } }
        val starts = cellRects.map { it.left }.distinct().sorted()
        assertEquals(3, starts.size)
        listOf(3f, 80f, 200f).forEachIndexed { index, expected ->
            assertClose(expected, starts[index])
        }
        listOf(74f, 117f, 117f).forEachIndexed { index, expected ->
            cellRects.filter { it.left == starts[index] }.forEach { rect ->
                assertClose(expected, rect.width)
            }
        }
        assertClose(320f, cellRects.maxOf { it.right } + 3f)

        val firstRowHeight = cellRects.first { it.left == starts[0] }.height
        val longRowHeight = cellRects.first {
            it.left == starts[0] && it.height > firstRowHeight
        }.height
        assertTrue(longRowHeight > firstRowHeight)
    }

    @Test
    fun `空单元格 hide 不绘制背景而 show 保留`() {
        fun pageFor(empty: String): ReaderPage = pages(chapter(
            table(row(cell(""), cell("有"))),
            css = "table { border-spacing: 0 } td { padding: 4px; background: red; border: 1px solid black; empty-cells: $empty }",
        )).single()
        assertEquals(2, pageFor("show").backgrounds.size)
        assertEquals(1, pageFor("hide").backgrounds.size)
    }

    @Test
    fun `caption 位于表体上方并保持原文顺序`() {
        val chapter = chapter(
            EpubElement("table", emptyMap(), listOf(
                EpubElement("caption", emptyMap(), listOf(EpubText("物产表"))),
                row(cell("甲"), cell("乙")),
            )),
            css = "table { border-spacing: 0 } td { background: white; border: 1px solid black } " +
                "caption { background: #ff0000; padding: 4px }",
        )
        val page = pages(chapter).single()
        assertEquals("物产表甲乙", page.sourceText)
        assertSource(chapter, listOf(page), "物产表甲乙")
        val caption = page.textSlices.first { it.layout.layoutInput.text.text == "物产表" }
        val firstCell = page.textSlices.first { it.layout.layoutInput.text.text == "甲" }
        assertTrue(caption.top < firstCell.top)
        assertEquals("物产表", page.tableLines.first().textLayout.layoutInput.text.text)
        assertTrue(page.tableLines.all { it.rect.top < firstCell.top || it.textLayout.layoutInput.text.text != "物产表" })
        assertTrue(page.backgrounds.any { it.color == Color(0xFFFF0000) })
        assertNotNull(ChapterPageIndex(chapter, listOf(page)).hitTest(0, caption.origin + androidx.compose.ui.geometry.Offset(3f, 3f)))
    }

    @Test
    fun `caption side bottom 在表体下方且跨页只出现一次`() {
        val rows = buildList {
            add(row(th("列"), th("值")))
            repeat(8) { add(row(cell("行$it"), cell("值$it"))) }
        }
        val chapter = chapter(
            EpubElement("table", emptyMap(), listOf(
                EpubElement("caption", emptyMap(), listOf(EpubText("登记表"))),
                EpubElement("thead", emptyMap(), listOf(rows.first())),
                EpubElement("tbody", emptyMap(), rows.drop(1)),
            )),
            css = "table { border-spacing: 0 } td, th { padding: 2px } caption { caption-side: bottom; padding: 3px }",
        )
        val pages = pages(chapter, height = 120)
        assertTrue(pages.size >= 2)
        assertEquals(1, pages.sumOf { page -> Regex("登记表").findAll(page.sourceText).count() })
        val source = pages.joinToString("", transform = ReaderPage::sourceText)
        assertSource(chapter, pages, source)
        val lastPage = pages.last()
        val caption = lastPage.textSlices.first { it.layout.layoutInput.text.text == "登记表" }
        assertTrue(lastPage.tableLines.any { it.rect.bottom <= caption.top + 0.01f })
        assertTrue(lastPage.tableLines.none { it.rect.top > caption.top })
        assertEquals(pages.size - 1, pages.drop(1).count { page ->
            page.textSlices.any { it.layout.layoutInput.text.text == "列" }
        })
    }

    private fun pages(chapter: EpubChapter, height: Int = 300): List<ReaderPage> = paginateChapter(
        chapter, styleChapter(chapter), 320, height, measurer, trimTextEdges = false,
    )

    private fun chapter(vararg nodes: EpubNode, css: String = ""): EpubChapter {
        val path = "OPS/table.xhtml"
        val body = EpubElement("body", emptyMap(), nodes.toList())
        val base = "html, body { margin: 0; padding: 0 } body { font-size: 16px; line-height: 20px } " +
            "table { margin: 0 } td, th { margin: 0 }"
        return EpubChapter(
            0, path, EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet(path, base + css)),
        )
    }

    private fun table(vararg rows: EpubElement): EpubElement = EpubElement("table", emptyMap(), rows.toList())

    private fun row(vararg cells: EpubElement): EpubElement = EpubElement("tr", emptyMap(), cells.toList())

    private fun cell(text: String, colspan: Int = 1, rowspan: Int = 1, style: String = ""): EpubElement {
        val attributes = buildMap {
            if (colspan != 1) put("colspan", colspan.toString())
            if (rowspan != 1) put("rowspan", rowspan.toString())
            if (style.isNotEmpty()) put("style", style)
        }
        return EpubElement("td", attributes, listOf(EpubText(text)))
    }

    private fun th(text: String, style: String = ""): EpubElement = EpubElement(
        "th", if (style.isEmpty()) emptyMap() else mapOf("style" to style), listOf(EpubText(text)),
    )

    private fun assertClose(expected: Float, actual: Float) {
        assertEquals(expected, actual, .01f)
    }

    private fun assertSource(chapter: EpubChapter, pages: List<ReaderPage>, text: String) {
        assertEquals(text, pages.joinToString("", transform = ReaderPage::sourceText))
        val index = ChapterCfiIndex(chapter)
        var offset = 0
        for (page in pages) {
            assertEquals(offset, page.firstOffset)
            offset = page.endOffset
            if (page.sourceText.isNotEmpty()) {
                assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
                assertNotNull(index.resolve(assertNotNull(page.endCfi)))
            }
        }
        assertEquals(text.length, offset)
    }

    private fun paint(page: ReaderPage): BufferedImage = Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
        CanvasDrawScope().draw(
            cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
            Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat()),
        ) {
            drawRect(Color.White)
            drawReaderPage(page)
        }
        surface.makeImageSnapshot().use { image ->
            checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
        }
    }
}
