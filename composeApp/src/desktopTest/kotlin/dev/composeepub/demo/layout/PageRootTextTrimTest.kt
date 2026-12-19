package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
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
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

/** 真实 html 或 body 页底只改变整纸绘制，不得充当文字行盒的背景装饰。 */
class PageRootTextTrimTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val colors = listOf("transparent" to null, "#123456" to Color(0xFF123456),
        "rgba(255,0,0,.5)" to Color(0x80FF0000))

    @Test
    fun `标题正文在透明不透明半透明body页底下几何与原文严格等值`() {
        val content = listOf(element("h1", EpubText("Title 25.2")), element("p", EpubText("Alpha 漢字")))
        val expected = pages(chapter("", content))
        for ((background, color) in colors) {
            val actual = pages(chapter("body { background:$background }", content))
            assertEquals(snapshot(expected), snapshot(actual), background)
            assertEquals(color, actual.single().authorPageBackground)
            assertTrue(actual.single().backgrounds.none { (it.color?.alpha ?: 0f) > 0f })
        }
        assertNotEquals(snapshot(pages(chapter("", content), trim = false)), snapshot(expected))
    }

    @Test
    fun `body直接文本与普通行内子节点也保留页边裁边`() {
        val content = listOf(EpubText("Alpha "), element("span", EpubText("漢字")), element("br"), EpubText("Tail"))
        val expected = pages(chapter("", content))
        for ((background, _) in colors) {
            assertEquals(snapshot(expected), snapshot(pages(chapter("body { background:$background }", content))))
        }
        val full = pages(chapter("", content), trim = false)
        assertTrue(expected.first().lines.first().baseline < full.first().lines.first().baseline)
        assertTrue(expected.last().lines.last().rect.bottom < full.last().lines.last().rect.bottom)
    }

    @Test
    fun `关闭裁边时body页底不改变完整行高`() {
        for (content in listOf(listOf<EpubNode>(EpubText("Alpha")), listOf(element("h1", EpubText("Title"))))) {
            val expected = pages(chapter("", content), trim = false)
            for ((background, _) in colors) {
                val actual = pages(chapter("body { background:$background }", content), trim = false)
                assertEquals(snapshot(expected), snapshot(actual))
            }
        }
    }

    @Test
    fun `body已有尺寸上下内边距边框与非基线限制不会被页底豁免`() {
        val restrictions = listOf("padding-top:3px", "padding-bottom:3px", "border-top:2px solid red",
            "border-left:2px solid red", "height:160px", "min-height:160px", "max-height:160px", "vertical-align:super")
        for (restriction in restrictions) {
            val content = listOf<EpubNode>(EpubText("Alpha 漢字"))
            val plain = chapter("body { $restriction }", content)
            val background = chapter("body { $restriction; background:#123456 }", content)
            assertEquals(snapshot(pages(plain)), snapshot(pages(background)), restriction)
            assertEquals(snapshot(pages(background, trim = false)), snapshot(pages(background)), restriction)
        }
    }

    @Test
    fun `普通块和行内背景及装饰继续禁止裁边`() {
        val restrictions = listOf("div { background:#123456 }", "span { background:rgba(255,0,0,.5) }",
            "div { padding-top:3px }", "div { border-bottom:2px solid red }", "span { vertical-align:super }")
        val content = listOf(element("div", element("span", EpubText("Alpha 漢字"))))
        for (restriction in restrictions) {
            val plain = chapter(restriction, content)
            val background = chapter("body { background:#abcdef } $restriction", content)
            assertEquals(snapshot(pages(plain)), snapshot(pages(background)), restriction)
            assertEquals(snapshot(pages(background, trim = false)), snapshot(pages(background)), restriction)
        }
    }

    @Test
    fun `跨页保留全部原文CFI且半透明页底逐页只绘一次覆盖整纸`() {
        val text = (0 until 18).joinToString("\n") { "Alpha 😀漢字 $it" }
        val content = listOf(element("p", EpubText(text)))
        val original = chapter("", content)
        val expected = pages(original, height = 96)
        assertTrue(expected.size > 1)
        for ((background, color) in colors) {
            val chapter = chapter("body { background:$background }", content)
            val actual = pages(chapter, height = 96)
            assertEquals(snapshot(expected), snapshot(actual))
            assertSource(chapter, actual, text)
            actual.forEach { page ->
                assertEquals(color, page.authorPageBackground)
                assertTrue(page.backgrounds.none { (it.color?.alpha ?: 0f) > 0f })
                val paper = color?.compositeOver(Color.White) ?: Color.White
                assertEquals(paper.toArgb(), paint(page).getRGB(page.viewportWidth - 1, page.viewportHeight - 1))
            }
        }
    }

    @Test
    fun `根元素背景传播到整纸且仅正文自身装饰限制行高裁边`() {
        val content = listOf(element("p", EpubText("Alpha")))
        val root = "html { background:#123456 }"
        val actual = pages(chapter(root, content))
        assertEquals(Color(0xFF123456), actual.single().authorPageBackground)
        assertTrue(actual.single().backgrounds.isEmpty())
        assertEquals(snapshot(pages(chapter("", content))), snapshot(actual))
        assertEquals(0xFF123456.toInt(), paint(actual.single()).getRGB(319, 319))

        val decorated = chapter("$root body { background:#abcdef }", content)
        val page = pages(decorated).single()
        assertEquals(Color(0xFF123456), page.authorPageBackground)
        assertEquals(Color(0xFFABCDEF), page.backgrounds.single().color)
        assertEquals(snapshot(pages(decorated, trim = false)), snapshot(listOf(page)))
    }

    @Test
    fun 临界高度只裁实际页尾且缩短一像素时保留完整原文() {
        val content = List(4) { element("p", EpubText("Alpha")) }
        val chapter = chapter("", content)
        val three = pages(chapter("", content.take(3))).single()
        val tail = three.lines.last()
        assertTrue(three.tailTextTrim > 1f)
        val height = ceil(tail.rect.bottom - ChapterFitPolicy.NormalTolerance2.tolerance).toInt()
        val exact = pages(chapter, height)
        val shorter = pages(chapter, height - 1)
        assertEquals(listOf(3, 1), exact.map { it.lines.size })
        assertEquals(listOf(2, 2), shorter.map { it.lines.size })
        assertEquals(tail.rect, exact.first().lines.last().rect)
        for (result in listOf(exact, shorter)) {
            assertSource(chapter, result, "Alpha".repeat(4))
            for (page in result) {
                assertTrue(page.lines.dropLast(1).all { it.textBottomTrim == 0f })
                assertEquals(three.tailTextTrim, page.tailTextTrim)
                assertEquals(page.tailTextTrim, page.lines.last().textBottomTrim)
            }
        }
    }

    private fun pages(chapter: EpubChapter, height: Int = 320, trim: Boolean = true) = paginateChapter(
        chapter, styleChapter(chapter, baseLineHeight = null), 320, height, measurer, trimTextEdges = trim,
    )

    private fun chapter(css: String, content: List<EpubNode>): EpubChapter {
        val path = "EPUB/page-root.xhtml"
        val base = "html,body,h1,p,div { margin:0; padding:0 } " +
            "body { font-size:18.4px; line-height:40.75px; font-family:serif; white-space:pre-wrap } " +
            "h1 { font-size:25.2px; line-height:1.6 } "
        return EpubChapter(0, path, element("html", element("body", *content.toTypedArray())),
            listOf(EpubStyleSheet(path, base + css)))
    }

    private fun element(tag: String, vararg children: EpubNode) = EpubElement(tag, emptyMap(), children.toList())

    private fun snapshot(pages: List<ReaderPage>): List<Any?> = pages.map { page -> listOf(
        page.firstOffset, page.endOffset, page.sourceText, page.firstCfi, page.endCfi, page.borders,
        page.lines.map { line -> listOf(
            line.firstOffset, line.endOffset, line.rect, line.baseline, line.sourceRuns, line.sourceMarkers,
            line.firstCfi, line.endCfi, line.hardBreak, line.layoutOrigin, line.layoutStart, line.layoutEnd,
            line.textLayout.size, line.textLayout.layoutInput.text.text,
            (line.layoutStart until line.layoutEnd).map(line.textLayout::getBoundingBox),
        ) },
        page.textSlices.map { listOf(it.origin, it.top, it.bottom) },
    ) }

    private fun assertSource(chapter: EpubChapter, pages: List<ReaderPage>, text: String) {
        assertEquals(text, pages.joinToString("") { it.sourceText })
        val index = ChapterCfiIndex(chapter)
        assertEquals(0, pages.first().firstOffset)
        assertEquals(text.length, pages.last().endOffset)
        pages.forEach { page ->
            assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(index.resolve(assertNotNull(page.endCfi)))
            page.lines.forEach { line ->
                assertNotNull(index.resolve(assertNotNull(line.firstCfi)))
                assertNotNull(index.resolve(assertNotNull(line.endCfi)))
            }
        }
        pages.zipWithNext().forEach { (first, next) -> assertEquals(first.endOffset, next.firstOffset) }
    }

    private fun paint(page: ReaderPage): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
                drawRect(Color.White)
                drawReaderPage(page)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
            }
        }
}
