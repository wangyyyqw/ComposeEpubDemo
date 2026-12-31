package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.progressBookEntries
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

/** 完整 HTML 解析、级联、正式分页与绘制；不手拼内部盒或分页事件。 */
class HeightOverflowPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val text = (1..12).joinToString("\n") { "L${it.toString().padStart(2, '0')}" }
    private val body get() = "<p id='before'>B</p><p id='limited'>$text</p><p id='after'>A</p>"
    private val baseCss = "html,body,p,div { margin:0; padding:0 } " +
        "body { font-size:16px; line-height:20px; text-align:left } #limited { white-space:pre } "

    @Test
    fun 阅读模式表格和弹性子项的高度容纳全部文字() {
        val cases = listOf(
            "<table><tr><td id='limited'>甲\n乙</td></tr></table>",
            "<div style='display:flex'><p id='limited'>甲\n乙</p></div>",
            "<div style='display:flex;flex-direction:column'><p id='limited'>甲\n乙</p></div>",
        )
        for (body in cases) withChapter("$body<p>后</p>", "#limited { height:12px;max-height:20px }") { chapter ->
            val root = styleChapter(chapter, CssReaderStyle(fontSize = 24f, lineHeightMultiplier = null))
            val page = paginateChapter(chapter, root, 300, 180, measurer, trimTextEdges = false).single()
            assertEquals(2, page.tableLines.size, body)
            assertTrue(page.lines.last().rect.top >= page.tableLines.last().rect.bottom, body)
        }
    }

    @Test
    fun 阅读模式定高正文及外框按实际文字分页且后文不重叠() {
        for (constraint in listOf("height:20px", "max-height:20px", "height:32px;box-sizing:border-box;padding:4px")) {
            val html = "<p>B</p><div style='height:24px'><p id='limited'><span>$text</span></p></div><p>A</p>"
            withChapter(html, "#limited { $constraint }") { chapter ->
                val root = styleChapter(chapter, CssReaderStyle(fontSize = 24f, lineHeightMultiplier = null))
                val pages = paginateChapter(chapter, root, 300, 100, measurer, trimTextEdges = false)
                assertTrue(pages.size > 1, constraint)
                assertEquals(14, pages.sumOf { it.lines.size })
                for (page in pages) {
                    assertTrue(page.lines.all { it.rect.bottom <= 100f }, constraint)
                    assertTrue(page.lines.zipWithNext().all { (a, b) -> a.rect.bottom <= b.rect.top }, constraint)
                }
                assertSource(chapter, pages, "B${text}A")
            }
        }
    }

    @Test
    fun 未覆盖行高时短框按两行固定行高增高且保留明确裁剪与定位() {
        for ((extra, expected) in listOf("" to 40f, "overflow:hidden" to 20f, "overflow:clip" to 20f,
            "position:relative" to 20f, "overflow-y:hidden" to 20f, "overflow-x:clip" to 40f,
            "overflow-y:clip" to 20f, "overflow:visible hidden" to 20f,
            "overflow:visible hidden;overflow-y:visible" to 40f,
            "overflow-y:hidden!important;overflow:visible" to 20f)) {
            withChapter("<p id='limited'>甲\n乙</p><p>后</p>", "#limited { height:20px;$extra }") { chapter ->
                val root = styleChapter(chapter, CssReaderStyle(fontSize = 24f, lineHeightMultiplier = null))
                val page = paginateChapter(chapter, root, 300, 180, measurer, trimTextEdges = false).single()
                assertEquals(expected, page.lines.last().rect.top, .01f, extra)
            }
        }
    }

    @Test
    fun `小height与max height整片保留十二行和真实CFI且后兄弟按盒底定位`() {
        for (constraint in listOf("height:20px", "max-height:20px", "height:100px;max-height:20px")) {
            withChapter(body, "#limited { $constraint }") { chapter ->
                val pages = pages(chapter)
                val page = pages.single()
                assertEquals(14, page.lines.size)
                assertEquals(0f, page.lines.first().rect.top)
                assertEquals((1..12).map { it * 20f }, page.lines.subList(1, 13).map { it.rect.top })
                assertEquals(40f, page.lines.last().rect.top)
                assertTrue(page.lines[12].rect.top > page.viewportHeight)
                assertSource(chapter, pages, "B${text}A")
                val cfi = ChapterCfiIndex(chapter)
                val index = ChapterPageIndex(chapter, pages)
                val limitedPath = chapter.resolveFragment("limited") + 0
                for (offset in listOf(16, 36, 44)) {
                    val point = DocumentPoint(limitedPath, offset)
                    val encoded = assertNotNull(cfi.pointAt(point.sourcePath, point.offset))
                    assertEquals(point, cfi.resolve(encoded))
                    assertEquals(0, index.pageForCfi(encoded))
                }
                val after = DocumentPoint(chapter.resolveFragment("after") + 0, 0)
                val encoded = assertNotNull(cfi.pointAt(after.sourcePath, after.offset))
                assertEquals(after, cfi.resolve(encoded))
                assertEquals(0, index.pageForCfi(encoded))
            }
        }
    }

    @Test
    fun `普通行内文字标签仍是单个纯文字叶段落`() = withChapter(
        "<p>B</p><p id='limited'><span>$text</span></p><p>A</p>", "#limited { height:20px }",
    ) { chapter ->
        val pages = pages(chapter)
        assertEquals(14, pages.single().lines.size)
        assertEquals(40f, pages.single().lines.last().rect.top)
        assertSource(chapter, pages, "B${text}A")
    }

    @Test
    fun `实际绘制保留盒外页内墨迹背景仍按声明高且后兄弟文字后画`() =
        withChapter(body.replace(">A</p>", ">L02</p>"), """
            #limited { height:20px; background:yellow; color:red }
            #after { color:blue }
        """.trimIndent()) { chapter ->
            val page = pages(chapter).single()
            // 画布故意比阅读页高，检验 drawReaderPage 自己的最终视口裁剪。
            val pixels = paint(page, 280)
            assertEquals(0xFFFFFF00.toInt(), pixels.getRGB(250, 25))
            assertEquals(0xFFFFFFFF.toInt(), pixels.getRGB(250, 45))
            assertTrue(countPixels(pixels, 60, 100, ::isRed) > 0, "盒底之外的页内文字仍绘制")
            assertTrue(countPixels(pixels, 40, 60, ::isBlue) > 0, "同位置后兄弟应覆盖先绘制的L02")
            assertEquals(0, countPixels(pixels, 40, 60, ::isRed))
            assertEquals(0, countPixels(pixels, 100, 280) { it != 0xFFFFFFFF.toInt() })
        }

    @Test
    fun `整片占位仍保留padding border margin且endBlock不双回退`() {
        for (constraint in listOf("height:20px", "box-sizing:border-box;height:30px")) {
            withChapter(body, """
                #limited { $constraint; padding:3px; border:2px solid red; margin-top:7px; margin-bottom:11px }
            """.trimIndent()) { chapter ->
                val page = pages(chapter).single()
                assertEquals(32f, page.lines[1].rect.top)
                assertEquals(68f, page.lines.last().rect.top)
                val border = page.borders.single()
                assertEquals(27f, border.rect.top)
                assertEquals(30f, border.rect.height)
                assertSource(chapter, listOf(page), "B${text}A")
            }
        }
    }

    @Test
    fun `声明盒高于页高时保留三页逐行路径`() {
        for (constraint in listOf("height:120px", "max-height:120px")) {
            withChapter(body, "#limited { $constraint }") { chapter ->
                val pages = pages(chapter)
                assertEquals(3, pages.size)
                assertEquals(listOf(5, 5, 4), pages.map { it.lines.size })
                assertEquals(60f, pages.last().lines.last().rect.top)
                assertSource(chapter, pages, "B${text}A")
                val cfi = ChapterCfiIndex(chapter)
                val limited = assertNotNull(cfi.pointAt(chapter.resolveFragment("limited") + 0, 16))
                val after = assertNotNull(cfi.cfiForFragment("after"))
                val index = ChapterPageIndex(chapter, pages)
                assertEquals(1, index.pageForCfi(limited))
                assertEquals(2, index.pageForCfi(after))
            }
        }
    }

    @Test
    fun `当前余高不足不先换页再强制整片`() = withChapter(
        body, "#before { height:90px } #limited { height:20px }",
    ) { chapter ->
        val pages = pages(chapter)
        assertEquals(4, pages.size)
        assertEquals("B", pages.first().sourceText)
        assertEquals(listOf(1, 5, 5, 3), pages.map { it.lines.size })
        assertEquals(40f, pages.last().lines.last().rect.top)
        assertSource(chapter, pages, "B${text}A")
    }

    @Test
    fun `当前余高恰界及既有两像素容差内均留在原页`() {
        for (lead in listOf(80, 82)) {
            withChapter(body, "#before { height:${lead}px } #limited { height:20px }") { chapter ->
                val pages = pages(chapter)
                assertEquals(2, pages.size)
                assertEquals("B$text", pages.first().sourceText)
                assertEquals(lead.toFloat(), pages.first().lines[1].rect.top)
                assertEquals("A", pages.last().sourceText)
                assertEquals(0f, pages.last().lines.single().rect.top)
                assertSource(chapter, pages, "B${text}A")
            }
        }
    }

    @Test
    fun `克隆祖先仍使用零容差并预留真实下装饰`() = withChapter(
        "<div id='frame'>${body.substringBefore("<p id='after'>")}</div><p id='after'>A</p>",
        "#frame { border:1px solid red } #before { height:80px } #limited { height:20px }",
    ) { chapter ->
        val policies = mutableListOf<ChapterFitPolicy>()
        val pages = paginateChapterWithCancellation(
            chapter, styleChapter(chapter), 300, 100, measurer, trimTextEdges = false,
            checkCancellation = {}, onPreparedFlowUsage = { policies += it.policy },
        )
        assertTrue(ChapterFitPolicy.CloneStrict0 in policies)
        assertEquals("B", pages.first().sourceText)
        assertTrue(pages.size > 2)
        assertSource(chapter, pages, "B${text}A")
    }

    @Test
    fun `无约束与块级后代及合成效果仍走原逐行路径`() {
        val cases = listOf(
            body to "",
            "<p>B</p><div id='limited'><p>$text</p></div><p>A</p>" to "#limited { height:20px }",
            body to "#limited { height:20px; opacity:.5 }",
        )
        for ((html, css) in cases) withChapter(html, css) { chapter ->
            val pages = pages(chapter)
            assertEquals(3, pages.size)
            assertEquals(60f, pages.last().lines.last().rect.top)
            assertSource(chapter, pages, "B${text}A")
        }
    }

    @Test
    fun `已有单页溢出回退保留原路径结果`() = withChapter(
        "<p id='limited'>One\nTwo</p><p>After</p>",
        "#limited { height:100px; max-height:5px; padding:3px; border:2px solid red }",
    ) { chapter ->
        val pages = paginateChapter(chapter, styleChapter(chapter), 300, 300, measurer, trimTextEdges = false)
        val page = pages.single()
        assertEquals(listOf(5f, 25f, 15f), page.lines.map { it.rect.top })
        assertEquals(15f, page.borders.single().rect.height)
        assertSource(chapter, pages, "One\nTwoAfter")
    }

    @Test
    fun `强制断页前缀及后续普通页只追加完成一次且已交付实例和值恒定`() {
        val tail = (1..11).joinToString("\n") { "T${it.toString().padStart(2, '0')}" }
        withChapter("<p style='break-after:page'>P</p>$body<p id='tail'>$tail</p>", """
            #limited { height:20px; background:yellow }
            #after { break-after:page } #tail { white-space:pre; break-after:page }
        """.trimIndent()) { chapter ->
            val styled = styleChapter(chapter)
            val delivered = mutableListOf<ReaderPage>()
            val snapshots = mutableListOf<List<ReaderPage>>()
            val values = mutableListOf<List<List<Any?>>>()
            val events = mutableListOf<Pair<Int, Boolean>>()
            val result = paginateChapterWithCancellation(
                chapter, styled, 300, 100, measurer, trimTextEdges = false,
                checkCancellation = {}, onStablePages = { added, complete ->
                    delivered.addAll(added)
                    snapshots += delivered.toList()
                    values += delivered.map(::pageValue)
                    events += added.size to complete
                },
            )
            val sync = paginateChapter(chapter, styled, 300, 100, measurer, trimTextEdges = false)
            assertEquals(sync.map(::pageValue), result.map(::pageValue))
            assertEquals(5, result.size)
            assertEquals("P", snapshots.first().single().sourceText)
            assertEquals("B${text}A", result[1].sourceText)
            assertEquals(40f, result[1].lines.last().rect.top)
            assertEquals(1, events.count { it.second })
            assertEquals(0 to true, events.last())
            assertEquals(result.size, delivered.size)
            for ((index, prefix) in snapshots.withIndex()) {
                assertEquals(result.take(prefix.size).map(::pageValue), values[index])
                prefix.indices.forEach { assertSame(result[it], prefix[it]) }
            }
            assertSource(chapter, result, "PB${text}A$tail")
            val cfi = assertNotNull(ChapterCfiIndex(chapter).cfiForFragment("after"))
            assertEquals(1, ChapterPageIndex(chapter, result).pageForCfi(cfi))
        }
    }

    @Test
    fun `数值和百分比基线span保留与无height控制相同的逐行分页及DOM CFI`() {
        val html = "<p id='before'>B</p><p id='limited'><span id='shifted'>$text</span></p><p id='after'>A</p>"
        for (shift in listOf("1px", "10%")) {
            val baselineCss = "#limited span { vertical-align:$shift }"
            withChapter(html, "#limited { height:20px } $baselineCss") { chapter ->
                withChapter(html, baselineCss) { control ->
                    val actual = pages(chapter)
                    val expected = pages(control)
                    assertTrue(actual.size > 1)
                    assertEquals(expected.map(::pageValue), actual.map(::pageValue))
                    assertEquals(expected.last().lines.last().rect, actual.last().lines.last().rect)
                    assertSource(chapter, actual, "B${text}A")
                    assertSource(control, expected, "B${text}A")
                    val cfi = ChapterCfiIndex(chapter)
                    val controlCfi = ChapterCfiIndex(control)
                    val index = ChapterPageIndex(chapter, actual)
                    val controlIndex = ChapterPageIndex(control, expected)
                    val shiftedPath = chapter.resolveFragment("shifted") + 0
                    val points = listOf(16, 36, 44).map { DocumentPoint(shiftedPath, it) } +
                        DocumentPoint(chapter.resolveFragment("after") + 0, 0)
                    for (point in points) {
                        val encoded = assertNotNull(cfi.pointAt(point.sourcePath, point.offset))
                        assertEquals(encoded, controlCfi.pointAt(point.sourcePath, point.offset))
                        assertEquals(point, cfi.resolve(encoded))
                        assertEquals(point, controlCfi.resolve(encoded))
                        assertEquals(controlIndex.pageForCfi(encoded), index.pageForCfi(encoded))
                    }
                }
            }
        }
    }

    private fun withChapter(body: String, css: String = "", check: (EpubChapter) -> Unit) =
        withEpubBook(progressBookEntries(listOf(body), baseCss + css)) { check(it.loadChapter(0)) }

    private fun pages(chapter: EpubChapter) = paginateChapter(
        chapter, styleChapter(chapter), 300, 100, measurer, trimTextEdges = false,
    )

    private fun assertSource(chapter: EpubChapter, pages: List<ReaderPage>, expected: String) {
        assertEquals(expected, pages.joinToString("") { it.sourceText })
        val cfi = ChapterCfiIndex(chapter)
        var offset = 0
        for (page in pages) {
            assertEquals(offset, page.firstOffset)
            assertEquals(page.sourceText.length, page.endOffset - page.firstOffset)
            offset = page.endOffset
            for (line in page.lines) {
                assertNotNull(cfi.resolve(assertNotNull(line.firstCfi)))
                assertNotNull(cfi.resolve(assertNotNull(line.endCfi)))
            }
        }
        assertEquals(expected.length, offset)
    }

    private fun pageValue(page: ReaderPage): List<Any?> = listOf(
        page.firstOffset, page.endOffset, page.sourceText, page.firstCfi, page.endCfi,
        page.lines.map { listOf(it.rect, it.baseline, it.layoutOrigin, it.sourceRuns, it.sourceMarkers) },
        page.backgrounds, page.borders, page.paintGroups,
        page.textSlices.map { listOf(it.origin, it.top, it.bottom, it.paintGroupId, it.paintOrder) },
    )

    private fun isRed(rgb: Int) = (rgb shr 16 and 255) > 180 && (rgb shr 8 and 255) < 60 && (rgb and 255) < 60

    private fun isBlue(rgb: Int) = (rgb and 255) > 180 && (rgb shr 16 and 255) < 60 && (rgb shr 8 and 255) < 60

    private fun countPixels(image: BufferedImage, top: Int, bottom: Int, match: (Int) -> Boolean): Int {
        var count = 0
        for (y in top until bottom) for (x in 0 until 80) if (match(image.getRGB(x, y))) count++
        return count
    }

    private fun paint(page: ReaderPage, surfaceHeight: Int): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth, surfaceHeight).use { surface ->
            CanvasDrawScope().draw(
                cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), surfaceHeight.toFloat()),
            ) {
                drawRect(Color.White)
                drawReaderPage(page)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { data ->
                    checkNotNull(ImageIO.read(ByteArrayInputStream(data.bytes)))
                }
            }
        }
}
