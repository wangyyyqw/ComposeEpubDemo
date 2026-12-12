package dev.composeepub.demo.capture

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssListStyleType
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CaptureListMarkerTest {
    @Test
    fun `真实默认标记和嵌套顺序不进入原文或CFI且采集只消费首行载荷`() {
        render("<ul><li>甲<ul><li>乙<ul><li>丙</li></ul></li></ul></li><li>丁</li></ul>" +
            "<ol start='9'><li value='20'>戊</li><li>己</li></ol>", "", "甲乙丙丁戊己") { data, pages ->
            assertEquals(listOf("•", "○", "▪", "•", "1.", "2."), pages.lines().map { assertNotNull(it.listMarker).text })
            assertEquals(listOf("•", "○", "▪", "•", "1.", "2."), data.lines().map { it.generated().single()["text"] })
            assertEquals(listOf(CssListStyleType.Disc, CssListStyleType.Circle, CssListStyleType.Square),
                pages.lines().take(3).map { it.listMarker?.shape })
        }
    }

    @Test
    fun `作者序号类型none继承自定义字符串及简写均来自产品CSS`() {
        val body = "<ol class='roman'><li>甲</li><li>乙</li></ol><ul class='alpha'><li>丙</li><li>丁</li></ul>" +
            "<ul class='none'><li>戊</li></ul><ul class='custom'><li>己</li></ul>"
        render(body, ".roman{list-style:upper-roman}.alpha{list-style:lower-alpha}.none{list-style:none}.custom{list-style:'•'}",
            "甲乙丙丁戊己") { data, pages ->
            assertEquals(listOf("I.", "II.", "a.", "b.", null, "•"), pages.lines().map { it.listMarker?.text })
            assertNull(pages.lines().last().listMarker?.shape, "作者字符串不可伪装为几何bullet")
            assertTrue(data.lines()[4].generated().isEmpty())
        }
    }

    @Test
    fun `before和after保留text类型而marker作为独立生成来源追加`() {
        render("<ul><li class='tag'>甲</li><li style='list-style:none'>乙</li></ul>",
            ".tag::before{content:'前'}.tag::after{content:'后'}", "甲乙") { data, _ ->
            val generated = data.lines().first().generated()
            assertEquals(listOf("text", "text", "listMarker"), generated.map { it["kind"] })
            assertEquals(listOf("前", "后", "•"), generated.map { it["text"] })
            assertEquals(listOf(0, 2, 0), generated.map { it["at"] })
            assertEquals(listOf(listOf(0, 1)), data.lines().first()["sourceRanges"])
        }
    }

    @Test
    fun `跨页续行不重复标记且新项标记随实际首行落页`() {
        val text = "甲乙丙丁".repeat(40)
        render("<ul><li>$text</li><li>尾项</li></ul>", "ul{margin:0}", text + "尾项", 120, 100) { data, pages ->
            assertTrue(pages.size > 2)
            val markers = pages.flatMapIndexed { page, record -> record.lines.filter { it.listMarker != null }.map { page to it } }
            assertEquals(2, markers.size)
            assertEquals(0, markers.first().second.firstOffset)
            assertEquals(text.length, markers.last().second.firstOffset)
            assertTrue(markers.last().first > 0)
            assertEquals(2, data.lines().sumOf { it.generated().count { part -> part["kind"] == "listMarker" } })
            assertTrue(pages.drop(1).dropLast(1).all { it.lines.none { line -> line.listMarker != null } })
        }
    }

    @Test
    fun `inside仅保留首行真实缩进续行宽度和正文命中坐标不含标记`() {
        val text = "甲乙丙丁".repeat(10)
        var outside: List<ReaderLine> = emptyList()
        render("<ul><li>$text</li></ul>", "ul{margin:0}", text, 180, 300) { _, pages -> outside = pages.lines() }
        render("<ul><li>$text</li></ul>", "ul{margin:0;list-style:disc inside}", text, 180, 300) { data, pages ->
            val lines = pages.lines()
            assertEquals(25.2f, lines.first().rect.left - outside.first().rect.left, .001f)
            assertEquals(outside[1].rect.left, lines[1].rect.left, .001f)
            assertEquals(outside.first().firstCfi, lines.first().firstCfi)
            assertEquals(outside.last().endCfi, lines.last().endCfi)
            assertTrue(data.lines().drop(1).all { it.generated().isEmpty() })
        }
    }

    @Test
    fun `首个实际后代段落只消费一次标记且隐藏项不消费序号`() {
        render("<ol><li style='display:none'>隐</li><li><p>甲</p><p>乙</p></li><li>丙</li></ol>",
            "p{margin:0}", "甲乙丙") { data, pages ->
            assertEquals(listOf("1.", null, "2."), pages.lines().map { it.listMarker?.text })
            assertEquals(2, data.lines().sumOf { it.generated().size })
        }
    }

    @Test
    fun `实际白纸黑字PNG在正文左侧真实绘制三种几何和序号`() {
        for (type in listOf("disc", "circle", "square", "decimal")) {
            render("<ul><li>甲</li></ul>", "ul{margin:0;list-style:$type}", "甲") { _, pages ->
                val file = File.createTempFile("list-marker-", ".png")
                try {
                    paintPng(pages.single(), file, Size(390f, 332f))
                    val image = ImageIO.read(file)
                    val ink = (0 until image.height).sumOf { y -> (48 until 168).count { x -> image.getRGB(x, y) == 0xff000000.toInt() } }
                    assertTrue(ink > 5, "${type}必须在40px正文起点左侧绘出实际黑色marker")
                    assertEquals(0xffffffff.toInt(), image.getRGB(0, 0))
                    assertTrue((0 until image.height).none { y -> (0 until image.width).any { x -> image.getRGB(x, y) == 0xff24211e.toInt() } })
                } finally { file.delete() }
            }
        }
    }

    private fun render(body: String, css: String, expected: String, width: Int = 358, height: Int = 300,
        test: (CaptureJson, List<ReaderPage>) -> Unit) {
        val directory = File(checkNotNull(System.getenv("COMPOSE_EPUB_CAPTURE_FONTS")))
        withEpubBook(progressBookEntries(listOf(body), "body{font-family:serif} $css")) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseFontSize = 16f, baseLineHeight = null,
                readerStyle = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f), loadResource = book::readResource)
            val fonts = CaptureFonts(directory)
            try {
                fonts.withChapter(styled, book::readFont) { resolve ->
                    val pages = paginateChapter(chapter, styled.root, width, height,
                        TextMeasurer(fonts.resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = resolve, trimTextEdges = true)
                    val before = pages.map { page -> page.lines.map { listOf(it.sourceRuns, it.firstCfi, it.endCfi, it.rect, it.baseline) } }
                    val data = captureChapter(chapter, pages, CaptureStyles(styled, fonts::resolutionFor)) { _, _ -> }
                    assertEquals(before, pages.map { page -> page.lines.map { listOf(it.sourceRuns, it.firstCfi, it.endCfi, it.rect, it.baseline) } })
                    assertEquals(expected, data["sourceText"])
                    val cfi = ChapterCfiIndex(chapter)
                    for ((line, record) in pages.lines().zip(data.lines())) {
                        assertEquals(line.firstCfi, record["startCfi"])
                        assertEquals(line.endCfi, record["endCfi"])
                        assertNotNull(cfi.resolve(assertNotNull(line.firstCfi)))
                        assertNotNull(cfi.resolve(assertNotNull(line.endCfi)))
                    }
                    for (page in pages) for (line in page.lines.filter { it.listMarker != null }) {
                        assertNull(page.hitTest(Offset(maxOf(1f, line.rect.left - 16f), line.rect.center.y), cfi), "marker没有正文命中")
                        val glyph = page.boundsForRange(line.firstOffset, line.firstOffset + 1).first()
                        assertEquals(line.firstOffset, assertNotNull(page.hitTest(glyph.center, cfi)).offset)
                    }
                    test(data, pages)
                }
            } finally { fonts.close() }
        }
    }

    private fun List<ReaderPage>.lines() = flatMap { it.lines }
    private fun Map<*, *>.lines() = (this["pages"] as List<*>).flatMap { ((it as Map<*, *>)["lines"] as List<*>).map { it as Map<*, *> } }
    private fun Map<*, *>.generated() = (this["generated"] as List<*>).map { it as Map<*, *> }
}
