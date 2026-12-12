package dev.composeepub.demo.capture

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderTextSlice
import dev.composeepub.demo.layout.translated
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import java.io.File
import okio.Path.Companion.toPath
import org.junit.Assume.assumeTrue

class CaptureTableSliceProvenanceTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr, cacheSize = 256)

    @Test
    fun `正式表格书default载荷中数量只各导出一次且全部原始几何不变`() {
        val fontPath = System.getProperty("capture.table.fonts") ?: System.getenv("COMPOSE_EPUB_CAPTURE_FONTS")
        val epubPath = System.getProperty("capture.table.epub") ?: System.getenv("COMPOSE_EPUB_CAPTURE_INPUTS")
            ?.lineSequence()?.firstOrNull { File(it).name == "table.epub" }
        assumeTrue("正式书籍测试需指定冻结表格书及字体目录", fontPath != null && epubPath != null)
        val fonts = CaptureFonts(File(checkNotNull(fontPath)))
        val book = EpubBook.open(checkNotNull(epubPath).toPath())
        try {
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, readerStyle = CssReaderStyle(fontSize = 16f, lineHeightMultiplier = 1.6f),
                baseFontSize = 16f, baseLineHeight = null, loadResource = book::readResource)
            fonts.withChapter(styled, book::readFont) { resolve ->
                val pages = paginateChapter(chapter, styled.root, 320, 480,
                    TextMeasurer(fonts.resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = resolve, trimTextEdges = true)
                val quantities = pages.first().tableLines.filter { it.firstOffset in 66..67 }
                assertEquals(2, quantities.size)
                assertTrue(quantities[0].textLayout === quantities[1].textLayout)
                assertTrue(quantities[0].layoutOrigin != quantities[1].layoutOrigin)
                val data = records(chapter, pages)
                pages.zip(data).forEach { (page, record) -> assertNative(page, record) }
                assertEquals(listOf("数", "量"), data.first().lines().filter {
                    (it["sourceRanges"] as List<*>).any { range -> ((range as List<*>)[0] as Int) in 66..67 }
                }.map { it["displayText"] })
                verifyCfis(chapter, data)
            }
        } finally {
            book.close()
            fonts.close()
        }
    }

    @Test
    fun `分数行高的正式格内多行只导出自身绘制归属`() {
        val chapter = chapter(element("table", row(cell("数量"), cell("备注"))))
        val pages = pages(chapter)
        val native = pages.single().tableLines
        assertTrue(native.size >= 4)
        assertTrue(native[0].textLayout === native[1].textLayout)
        assertTrue(native[0].layoutOrigin != native[1].layoutOrigin)
        assertNative(pages.single(), records(chapter, pages).single())
    }

    @Test
    fun `同一TLR复用到不同单元格仍逐格保留来源与CFI`() {
        val chapter = chapter(element("table", row(cell("数量"), cell("数量"))))
        val original = pages(chapter).single()
        val first = original.tableLines[0].textLayout
        val other = original.tableLines[2].textLayout
        assertEquals(first.layoutInput, other.layoutInput)
        // 正式测量输入相等时显式复用结果，构造可证的缓存共享消费载荷。
        val page = payload(original, original.tableLines.map { if (it.textLayout === other) it.copy(textLayout = first) else it },
            original.textSlices.map { if (it.layout === other) it.copy(layout = first,
                tableSources = it.tableSources.map { line -> line.copy(textLayout = first) }) else it })
        val native = page.tableLines
        assertTrue(native[0].textLayout === native[2].textLayout)
        assertTrue(native[0].firstCfi != native[2].firstCfi)
        assertNative(page, records(chapter, listOf(page)).single())
    }

    @Test
    fun `真实单元格小位移原样导出而非按几何容差合并`() {
        val chapter = chapter(element("table", row(cell("数", "padding-top:0.2px"), cell("数", "padding-top:0.4px"))))
        val pages = pages(chapter)
        val native = pages.single().tableLines
        val distance = kotlin.math.abs(native[0].rect.top - native[1].rect.top)
        assertTrue(distance > 0f && distance < 0.5f)
        assertNative(pages.single(), records(chapter, pages).single())
    }

    @Test
    fun `同CFI同TLR的真实重复绘制即使只移零点二也必须保留`() {
        val chapter = chapter(element("table", row(cell("数"))))
        val original = pages(chapter).single()
        val first = original.tableLines.single()
        val delta = Offset(0f, 0.2f)
        val second = first.translated(delta).copy(paintOrder = first.paintOrder + 1)
        val slice = original.textSlices.single()
        val duplicate = slice.copy(origin = slice.origin + delta, top = slice.top + delta.y,
            bottom = slice.bottom + delta.y, paintOrder = second.paintOrder, tableSources = listOf(second))
        val page = payload(original, listOf(first, second), listOf(slice, duplicate))
        assertNative(page, records(chapter, listOf(page)).single())
    }

    @Test
    fun `另一明确行高的同源多行完整保留全部正式行`() {
        val chapter = chapter(element("table", row(cell("数量"), cell("备注"))), lineHeight = "28px")
        val page = pages(chapter).single()
        assertEquals(4, page.tableLines.size)
        assertTrue(page.textSlices.isNotEmpty())
        assertNative(page, records(chapter, listOf(page)).single())
    }

    @Test
    fun `重复多行表头的同TLR单元格保留各自真实来源`() {
        val header = element("thead", row(cell("数量"), cell("数量")))
        val body = element("tbody", *(0..5).map { row(cell("行$it"), cell("值$it")) }.toTypedArray())
        val chapter = chapter(element("table", header, body))
        val pages = pages(chapter, height = 120)
        assertTrue(pages.size > 1)
        val expected = pages.first().tableLines.filter { it.firstOffset < 4 }
        assertEquals(4, expected.size)
        val data = records(chapter, pages)
        for ((page, record) in pages.zip(data)) {
            val headerSlices = page.textSlices.filter { slice -> expected.any { it.textLayout === slice.layout } }
            assertEquals(4, headerSlices.size, "必须实际生成四个未合并的分数行高表头slice")
            val actual = record.lines().filter { (it["sourceRanges"] as List<*>).any { range -> ((range as List<*>)[0] as Int) < 4 } }
            assertEquals(expected.map { it.firstCfi }, actual.map { it["startCfi"] })
            assertEquals(expected.map { it.endCfi }, actual.map { it["endCfi"] })
        }
        verifyCfis(chapter, data)
    }

    @Test
    fun `前文偏移后的重复表头仍能归属并支持跨格显式共享TLR`() {
        val header = element("thead", row(cell("数量"), cell("数量")))
        val body = element("tbody", *(0..5).map { row(cell("行$it"), cell("值$it")) }.toTypedArray())
        val chapter = chapter(element("p", EpubText("前文")), element("table", header, body))
        val original = pages(chapter, height = 150)
        val expected = original.first().tableLines.filter { it.firstOffset in 2..5 }
        assertEquals(4, expected.size)
        val first = expected[0].textLayout
        val other = expected[2].textLayout
        assertEquals(first.layoutInput, other.layoutInput)
        val pages = original.map { page -> payload(page,
            page.tableLines.map { if (it.textLayout === other) it.copy(textLayout = first) else it },
            page.textSlices.map { if (it.layout === other) it.copy(layout = first,
                tableSources = it.tableSources.map { line -> line.copy(textLayout = first) }) else it }) }
        val data = records(chapter, pages)
        for (record in data) {
            val actual = record.lines().filter { (it["sourceRanges"] as List<*>).any { range ->
                ((range as List<*>)[0] as Int) in 2..5 } }
            assertEquals(expected.map { it.firstCfi }, actual.map { it["startCfi"] })
            assertEquals(expected.map { it.endCfi }, actual.map { it["endCfi"] })
        }
        verifyCfis(chapter, data)
    }

    @Test
    fun `同源多行合并绘制带在续绘页保留每条原始行`() {
        val chapter = chapter(element("table", row(cell("数量"), cell("备注"))))
        val original = pages(chapter).single()
        val first = original.tableLines[0]
        val second = original.tableLines[1].translated(first.layoutOrigin - original.tableLines[1].layoutOrigin)
        assertTrue(first.textLayout === second.textLayout)
        assertEquals(first.layoutOrigin, second.layoutOrigin)
        val slice = original.textSlices.first().copy(bottom = second.rect.bottom, tableSources = listOf(first, second))
        val source = payload(original, listOf(first, second), listOf(slice))
        val repeated = payload(original, emptyList(), listOf(slice), consumeSource = false)
        val data = records(chapter, listOf(source, repeated))
        assertNative(source, data.first())
        assertEquals(data.first().lines(), data.last().lines())
        assertEquals(data.first().lines(), records(chapter, listOf(repeated)).single().lines(),
            "续绘来源不得依赖整章另有同TLR的tableLine")
        assertEquals(original.sourceText, source.sourceText + repeated.sourceText)
        verifyCfis(chapter, data)
    }

    @Test
    fun `同行同列不同格均复用同TLR时重复多层表头仍逐格保留来源`() {
        val header = element("thead", row(cell("数量"), cell("数量")), row(cell("数量"), cell("数量")))
        val body = element("tbody", *(0..5).map { row(cell("行$it"), cell("值$it")) }.toTypedArray())
        val chapter = chapter(element("p", EpubText("前文")), element("table", header, body))
        val original = pages(chapter, height = 220)
        assertTrue(original.size > 1)
        val expected = original.first().tableLines.filter { it.firstOffset in 2..9 }
        assertEquals(8, expected.size)
        val shared = expected.first().textLayout
        val layouts = expected.map { it.textLayout }
        assertTrue(layouts.all { it.layoutInput == shared.layoutInput })
        val pages = original.map { page -> payload(page,
            page.tableLines.map { line -> if (layouts.any { it === line.textLayout }) line.copy(textLayout = shared) else line },
            page.textSlices.map { slice -> if (layouts.any { it === slice.layout }) slice.copy(layout = shared,
                tableSources = slice.tableSources.map { it.copy(textLayout = shared) }) else slice }) }
        for (record in records(chapter, pages)) {
            val actual = record.lines().filter { (it["sourceRanges"] as List<*>).any { range ->
                ((range as List<*>)[0] as Int) in 2..9 } }
            assertEquals(expected.map { it.firstCfi }, actual.map { it["startCfi"] })
            assertEquals(expected.map { it.endCfi }, actual.map { it["endCfi"] })
        }
    }

    @Test
    fun `跨页续格使用真实slice保留续绘来源且不追加章节原文`() {
        val spanning = EpubElement("td", mapOf("rowspan" to "3", "style" to "vertical-align:top"), listOf(EpubText("连续")))
        val chapter = chapter(element("table", row(spanning, cell("一", "height:40px")),
            row(cell("二", "height:40px")), row(cell("三", "height:40px"))))
        val pages = pages(chapter, height = 50)
        assertTrue(pages.size >= 3)
        val source = pages.first().tableLines.filter { it.firstOffset < 2 }
        val continued = pages.drop(1).filter { page -> page.textSlices.any { it.layout === source.first().textLayout } }
        assertTrue(continued.isNotEmpty(), "必须实际走到跨页续格绘制载荷")
        val data = records(chapter, pages)
        val cellCfi = assertNotNull(ChapterCfiIndex(chapter).pointAt(listOf(0, 0, 0, 0)))
        for ((page, record) in pages.zip(data)) {
            val cells = (record["objects"] as List<*>).map { it as Map<*, *> }
            val rect = cells.single { it["cfi"] == cellCfi }["rect"] as List<*>
            assertEquals(0f, rect[1] as Float, .01f)
            assertTrue((rect[3] as Float) in 40f..50f)
            val slices = page.textSlices.filter { it.layout === source.first().textLayout }
            val actual = record.lines().filter { (it["sourceRanges"] as List<*>).any { range -> ((range as List<*>)[0] as Int) < 2 } }
            assertEquals(slices.size, actual.size, "每条真实续绘slice都须有且仅有其所属源行")
        }
        assertEquals("连续一二三", pages.joinToString("") { it.sourceText })
        verifyCfis(chapter, data)
    }

    private fun assertNative(page: ReaderPage, record: Map<*, *>) {
        val native = (page.lines + page.tableLines).sortedBy { it.paintOrder }
        val actual = record.lines()
        assertEquals(native.map { it.textLayout.layoutInput.text.text.substring(it.layoutStart, it.layoutEnd) }, actual.map { it["displayText"] })
        assertEquals(native.map { listOf(it.rect.left, it.rect.top, it.rect.width, it.rect.height) }, actual.map { it["rect"] })
        assertEquals(native.map { it.firstCfi }, actual.map { it["startCfi"] })
        assertEquals(native.map { it.endCfi }, actual.map { it["endCfi"] })
    }

    private fun verifyCfis(chapter: EpubChapter, records: List<Map<*, *>>) {
        val index = ChapterCfiIndex(chapter)
        for (line in records.flatMap { it.lines() }) {
            assertNotNull(index.resolve(assertNotNull(line["startCfi"] as String?)))
            assertNotNull(index.resolve(assertNotNull(line["endCfi"] as String?)))
        }
    }

    private fun records(chapter: EpubChapter, pages: List<ReaderPage>): List<Map<*, *>> =
        (captureChapter(chapter, pages) { _, _ -> }.getValue("pages") as List<*>).map { it as Map<*, *> }

    private fun Map<*, *>.lines() = (this["lines"] as List<*>).map { it as Map<*, *> }
    private fun pages(chapter: EpubChapter, height: Int = 300) =
        paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 100, height, measurer)

    private fun payload(page: ReaderPage, lines: List<ReaderLine>, slices: List<ReaderTextSlice>, consumeSource: Boolean = true) = ReaderPage(
        spineIndex = page.spineIndex, chapterPath = page.chapterPath,
        viewportWidth = page.viewportWidth, viewportHeight = page.viewportHeight,
        firstOffset = if (consumeSource) page.firstOffset else page.endOffset,
        endOffset = page.endOffset, sourceText = if (consumeSource) page.sourceText else "",
        firstCfi = if (consumeSource) page.firstCfi else page.endCfi, endCfi = page.endCfi, lines = page.lines, images = page.images,
        backgrounds = page.backgrounds, textSlices = slices, tableLines = lines, borders = page.borders,
    )

    private fun chapter(vararg nodes: EpubNode, lineHeight: String = "27.2px"): EpubChapter {
        val path = "OPS/table-slice-provenance.xhtml"
        return EpubChapter(0, path, element("html", element("body", *nodes)), listOf(EpubStyleSheet(path,
            "html,body,p,table,td,th{margin:0;padding:0} body{font-size:16px;line-height:$lineHeight} " +
                "table{width:40px;table-layout:fixed;border-spacing:0} td,th{vertical-align:top;white-space:normal}")))
    }

    private fun row(vararg cells: EpubNode) = element("tr", *cells)
    private fun cell(text: String, style: String = "") = EpubElement("td", mapOf("style" to style), listOf(EpubText(text)))
    private fun element(tag: String, vararg children: EpubNode) = EpubElement(tag, emptyMap(), children.toList())
}
