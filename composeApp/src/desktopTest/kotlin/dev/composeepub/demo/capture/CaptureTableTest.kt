package dev.composeepub.demo.capture

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CaptureTableTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `格框按流序穿插图片且空格与合并格使用自身节点样式`() {
        fun image() = EpubElement("img", mapOf("src" to "a.png"), emptyList())
        val empty = EpubElement("td", mapOf("style" to "empty-cells:hide"), emptyList())
        val merged = EpubElement("td", mapOf("colspan" to "2", "style" to "color:#123456"),
            listOf(EpubElement("span", mapOf("style" to "color:red"), listOf(EpubText("甲"))), image()))
        val table = element("table", element("tr", merged, empty))
        val box = EpubElement("span", mapOf("style" to "display:inline-block;width:10px;height:10px"), emptyList())
        val chapter = chapter(element("p", box, image()), table, element("p", image(), box))
        val styled = prepareChapterStyles(chapter)
        val pages = paginateChapter(chapter, styled.root, 260, 400, measurer, imageFor = { ImageBitmap(8, 8) })
        val data = captureChapter(chapter, pages, CaptureStyles(styled)) { _, _ -> }
        val objects = data.records("pages").single().records("objects")
        assertEquals(listOf("inlineBox", "image", "cell", "image", "cell", "image", "inlineBox"), objects.map { it["kind"] })
        val cfi = ChapterCfiIndex(chapter)
        val cells = objects.filter { it["kind"] == "cell" }
        assertEquals((0..1).map { assertNotNull(cfi.pointAt(listOf(0, 1, 0, it))) }, cells.map { it["cfi"] })
        assertEquals(listOf(0xff123456L, 0xff000000L), cells.map { (it["style"] as Map<*, *>)["colorArgb"] })
        val rects = cells.map { it["rect"] as List<*> }
        assertEquals(240f, rects.sumOf { (it[2] as Float).toDouble() }.toFloat(), .01f)
        assertEquals(rects.first()[1], rects.last()[1])
        assertEquals(rects.first()[3], rects.last()[3])
    }

    @Test
    fun `真实表格行进入采集且保留前文格内流序后文几何和CFI`() {
        val table = element("table", element("tr", cell("A1\nA2"), cell("B1\nB2")))
        val chapter = chapter(element("p", EpubText("前")), table, element("p", EpubText("后")))
        val pages = paginateChapter(chapter, styleChapter(chapter), 260, 400, measurer)
        assertTrue(pages.single().tableLines.isNotEmpty(), "必须实际经过正式表格排版")
        val data = captureChapter(chapter, pages) { _, _ -> }
        val lines = data.records("pages").single().records("lines")
        assertEquals(listOf("前", "A1", "A2", "B1", "B2", "后"), lines.map { it["displayText"] })
        val native = (pages.single().lines + pages.single().tableLines).sortedBy { it.paintOrder }
        assertEquals(native.map { listOf(it.rect.left, it.rect.top, it.rect.width, it.rect.height) }, lines.map { it["rect"] })
        val cfi = ChapterCfiIndex(chapter)
        for ((line, record) in native.zip(lines)) {
            assertEquals(line.firstCfi, record["startCfi"])
            assertEquals(line.endCfi, record["endCfi"])
            assertNotNull(cfi.resolve(assertNotNull(record["startCfi"] as String?)))
            assertEquals(line.firstOffset, (record["sourceRanges"] as List<*>).first().let { (it as List<*>).first() })
        }
        assertTrue((lines[2]["rect"] as List<*>)[1] as Float > (lines[3]["rect"] as List<*>)[1] as Float,
            "第二格首行回到上方，证明没有按几何排序伪造顺序")
    }

    @Test
    fun `重复表头真实slice仍导出原CFI但不重复追加章节原文`() {
        val rows = (0..7).map { element("tr", cell("行$it"), cell("值$it")) }
        val table = element("table", element("thead", element("tr", element("th", EpubText("列")), element("th", EpubText("值")))),
            element("tbody", *rows.toTypedArray()))
        val chapter = chapter(table)
        val pages = paginateChapter(chapter, styleChapter(chapter), 260, 90, measurer)
        assertTrue(pages.size > 1)
        assertTrue(pages.drop(1).all { page -> page.textSlices.any { it.layout.layoutInput.text.text == "列" } })
        val data = captureChapter(chapter, pages) { _, _ -> }
        val records = data.records("pages")
        val header = records.first().records("lines").first { it["displayText"] == "列" }
        val heading = records.first().records("objects").take(2)
        assertEquals(listOf("cell", "cell"), heading.map { it["kind"] })
        for (page in records.drop(1)) {
            assertEquals(heading, page.records("objects").take(2))
            val repeated = page.records("lines").first { it["displayText"] == "列" }
            assertEquals(header["startCfi"], repeated["startCfi"])
            assertEquals(header["sourceRanges"], repeated["sourceRanges"])
        }
        assertEquals("列值" + (0..7).joinToString("") { "行${it}值$it" }, data["sourceText"])
    }

    private fun chapter(vararg nodes: EpubNode): EpubChapter {
        val path = "OPS/table-capture.xhtml"
        return EpubChapter(0, path, element("html", element("body", *nodes)), listOf(EpubStyleSheet(path,
            "html,body,p,table,td,th{margin:0;padding:0} body{font-size:16px;line-height:20px} " +
                "table{width:240px;border-spacing:0} td,th{white-space:pre-wrap;padding:2px}")))
    }

    private fun cell(text: String) = element("td", EpubText(text))
    private fun element(tag: String, vararg children: EpubNode) = EpubElement(tag, emptyMap(), children.toList())
    private fun Map<*, *>.records(key: String) = (this[key] as List<*>).map { it as Map<*, *> }
}
