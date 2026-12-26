package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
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
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

/** 从章节样式入口验证布局、分页和正式页面绘制，不直接拼装计算样式。 */
class BoxModelPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `border box 约束以 min 优先并实际改变内容宽和后续块位置`() {
        val chapter = chapter(
            """
                #box { box-sizing: border-box; width: 140px; min-width: 160px; max-width: 120px;
                    height: 70px; min-height: 90px; max-height: 80px; margin-left: -12px;
                    padding: 8px 10px; border: 2px solid red }
            """.trimIndent(),
            paragraph("Box", "box"), paragraph("After"),
        )
        val page = pages(chapter).single()
        val border = page.borders.single()
        assertEquals(136, page.lines.first().textLayout.size.width)
        assertEquals(0f, page.lines.first().layoutOrigin.x, 0.001f)
        assertEquals(10f, page.lines.first().rect.top, 0.001f)
        assertEquals(-12f, border.rect.left)
        assertEquals(160f, border.rect.width)
        assertEquals(90f, border.rect.height, 0.001f)
        assertEquals(90f, page.lines.last().rect.top, 0.001f)
        assertSource(chapter, listOf(page), "BoxAfter")
    }

    @Test
    fun `负外边距增加 auto 宽且显式宽度不被视口钳制`() {
        val chapter = chapter(
            "p { padding: 5px; border: 2px solid black } #auto { margin: 0 -20px 0 -10px } #wide { width: 400px }",
            paragraph("Auto", "auto"), paragraph("Wide", "wide"),
        )
        val page = pages(chapter).single()
        assertEquals(listOf(316, 400), page.lines.map { it.textLayout.size.width })
        assertEquals(-10f, page.borders.first().rect.left)
        assertEquals(listOf(330f, 414f), page.borders.map { it.rect.width })
    }

    @Test
    fun `单页小高度盒保留溢出原文同时回退后续块流位置`() {
        val chapter = chapter(
            "#short { height: 100px; max-height: 5px; padding: 3px; border: 2px solid red; white-space: pre }",
            paragraph("One\nTwo", "short"), paragraph("After"),
        )
        val page = pages(chapter).single()
        assertEquals(listOf(5f, 25f, 15f), page.lines.map { it.rect.top })
        assertEquals(15f, page.borders.single().rect.height, 0.001f)
        assertTrue(page.lines[1].rect.bottom > page.lines[2].rect.top)
        assertSource(chapter, listOf(page), "One\nTwoAfter")
    }

    @Test
    fun `能放进整页的 avoid 组搬到新页且恢复源记录`() {
        val group = element("div", "keep", paragraph("One"), paragraph("Two"), EpubText("\n  "))
        val chapter = chapter(
            "#lead { height: 70px } #keep { break-inside: avoid; padding: 3px; border: 2px solid red }",
            paragraph("Lead", "lead"), group, paragraph("Tail"),
        )
        val pages = pages(chapter, 100)
        assertEquals(listOf("Lead", "OneTwoTail"), pages.map(ReaderPage::sourceText))
        assertTrue(pages.first().borders.isEmpty())
        assertEquals(0f, pages[1].borders.single().rect.top)
        assertEquals(50f, pages[1].borders.single().rect.height, 0.001f)
        assertSource(chapter, pages, "LeadOneTwoTail")
    }

    @Test
    fun `超长 avoid 组恢复正常分页并且没有空页或重复原文`() {
        val group = element("div", "keep", *Array(8) { paragraph("P$it") })
        val css = "#lead { height: 40px } #keep { break-inside: avoid; border: 2px solid red }"
        val chapter = chapter(css, paragraph("Lead", "lead"), group)
        val normal = chapter(css.replace("avoid", "auto"), paragraph("Lead", "lead"), group)
        val pages = pages(chapter, 100)
        val expected = pages(normal, 100)
        assertEquals(expected.map(ReaderPage::sourceText), pages.map(ReaderPage::sourceText))
        assertEquals(expected.map { it.lines.map(ReaderLine::rect) }, pages.map { it.lines.map(ReaderLine::rect) })
        assertTrue(pages.all { it.lines.isNotEmpty() })
        assertSource(chapter, pages, "Lead" + (0..7).joinToString("") { "P$it" })
    }

    @Test
    fun `跨三页边框仅首片绘顶末片绘底且逐页原文连续`() {
        val text = (0..10).joinToString("\n") { "L$it" }
        val chapter = chapter(
            """
                #frame { white-space: pre; padding: 6px 7px; border-top: 4px solid red;
                    border-right: 3px solid green; border-bottom: 5px solid blue; border-left: 2px solid black }
            """.trimIndent(), paragraph(text, "frame"),
        )
        val pages = pages(chapter, 100)
        assertEquals(3, pages.size)
        val borders = pages.map { it.borders.single() }
        assertEquals(listOf(true, false, false), borders.map(ReaderBorder::starts))
        assertEquals(listOf(false, false, true), borders.map(ReaderBorder::ends))
        assertEquals(listOf(100f, 100f, 51f), borders.map { it.rect.height })
        pages.forEachIndexed { index, page ->
            val pixels = paint(page)
            assertEquals(0xFF000000.toInt(), pixels.getRGB(0, 20))
            assertEquals(if (index == 0) 0xFFFF0000.toInt() else 0xFFFFFFFF.toInt(), pixels.getRGB(150, 1))
        }
        assertEquals(0xFF0000FF.toInt(), paint(pages.last()).getRGB(150, 49))
        assertSource(chapter, pages, text)
    }

    @Test
    fun `跨页 min height 与超大上内边距不会被截成一页`() {
        val tall = chapter("#tall { min-height: 230px; border: 2px solid red }", element("div", "tall"), paragraph("After"))
        val pages = pages(tall, 100)
        assertEquals(3, pages.size)
        assertEquals(listOf(100f, 100f, 34f), pages.map { it.borders.single().rect.height })
        assertEquals(34f, pages.last().lines.single().rect.top)
        assertSource(tall, pages, "After")

        val padded = chapter("#pad { padding-top: 220px; border: 2px solid red }", paragraph("Text", "pad"))
        val paddedPages = pages(padded, 100)
        assertEquals(3, paddedPages.size)
        assertEquals(22f, paddedPages.last().lines.single().rect.top)
        assertSource(padded, paddedPages, "Text")
    }

    @Test
    fun `块图消费 border box 与 min max 并沿用整页适配`() {
        val css = """
            img { display: block; box-sizing: border-box; padding: 10px; border: 5px solid red;
                width: 200px; min-width: 190px; max-width: 180px; height: 80px; min-height: 90px; max-height: 70px }
        """.trimIndent()
        val image = EpubElement("img", mapOf("src" to "picture.png", "width" to "400", "height" to "300"), emptyList())
        val chapter = chapter(css, image, paragraph("After"))
        val page = pages(chapter).single()
        val rect = page.images.single().contentRect
        assertEquals(15f, rect.left)
        assertEquals(15f, rect.top)
        assertEquals(Size(160f, 60f), rect.size)
        assertEquals(Size(190f, 90f), page.borders.single().rect.size)
        assertEquals(90f, page.lines.single().rect.top)
        assertNotNull(ChapterCfiIndex(chapter).resolve(assertNotNull(page.images.single().cfi)))

        val natural = EpubElement("img", mapOf("src" to "picture.png"), emptyList())
        val large = chapter("img { display: block; width: 500px; padding: 10px; border: 5px solid red }", natural)
        val fitted = pages(large, 200) { ImageBitmap(400, 200) }.single()
        assertEquals(Size(270f, 135f), fitted.images.single().contentRect.size)
        assertEquals(Size(300f, 165f), fitted.borders.single().rect.size)
    }

    @Test
    fun `正式页面绘制消费实线双线虚线点线和三维边框`() {
        fun pixels(style: String) = paint(pages(chapter(
            "#box { width: 80px; height: 30px; border: $style }", element("div", "box"),
        )).single())
        val red = 0xFFFF0000.toInt()
        val white = 0xFFFFFFFF.toInt()
        assertEquals(red, pixels("4px solid red").getRGB(20, 1))
        val double = pixels("6px double red")
        assertEquals(red, double.getRGB(20, 0))
        assertEquals(white, double.getRGB(20, 3))
        assertEquals(red, double.getRGB(20, 5))
        val dashed = pixels("2px dashed red")
        assertEquals(red, dashed.getRGB(2, 0))
        assertEquals(white, dashed.getRGB(8, 0))
        assertDottedPixels(pixels("2px dotted red"), pixels("8px dotted red"), red, white)
        val inset = pixels("6px inset black")
        assertEquals(0xFF545454.toInt(), inset.getRGB(20, 1))
        assertTrue((inset.getRGB(20, 40) and 0xFF) in 167..169)
        val groove = pixels("6px groove #808080")
        val ridge = pixels("6px ridge #808080")
        assertEquals(0xFF2C2C2C.toInt(), groove.getRGB(20, 1))
        assertEquals(0xFFD4D4D4.toInt(), groove.getRGB(20, 4))
        assertEquals(groove.getRGB(20, 4), ridge.getRGB(20, 1))
        assertEquals(groove.getRGB(20, 1), ridge.getRGB(20, 4))
        assertEquals(inset.getRGB(20, 40), pixels("6px outset black").getRGB(20, 1))
        assertFalse(pixels("4px hidden red").getRGB(20, 1) == red)
    }

    private fun assertDottedPixels(dotted: BufferedImage, largeDot: BufferedImage, red: Int, white: Int) {
        for (y in 0..1) {
            for (x in 8..9) {
                // 直径 2px 的圆点在这四个像素内各覆盖约四分之一圆。
                val pixel = dotted.getRGB(x, y)
                val green = (pixel ushr 8) and 0xFF
                assertEquals(red ushr 16, pixel ushr 16)
                assertEquals(green, pixel and 0xFF)
                assertTrue(green in 48..80, "圆点覆盖 ($x, $y) 的绿色分量为 $green")
            }
            assertEquals(white, dotted.getRGB(7, y))
            for (x in 10..11) assertEquals(white, dotted.getRGB(x, y))
        }
        assertEquals(red, largeDot.getRGB(20, 4))
        for (x in listOf(16, 23)) {
            for (y in listOf(0, 7)) assertEquals(white, largeDot.getRGB(x, y))
        }
    }

    private fun pages(chapter: EpubChapter, height: Int = 300, imageFor: (String) -> ImageBitmap? = { null }) = paginateChapter(
        chapter, styleChapter(chapter), 300, height, measurer, trimTextEdges = false, imageFor = imageFor,
    )

    private fun chapter(css: String, vararg content: EpubNode): EpubChapter {
        val path = "EPUB/chapter.xhtml"
        val body = EpubElement("body", emptyMap(), content.toList())
        val base = "html, body, p { margin: 0; padding: 0 } body { font-size: 16px; line-height: 20px } "
        return EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(EpubStyleSheet(path, base + css)))
    }

    private fun paragraph(text: String, id: String? = null) = element("p", id, EpubText(text))

    private fun element(tag: String, id: String?, vararg children: EpubNode) =
        EpubElement(tag, id?.let { mapOf("id" to it) } ?: emptyMap(), children.toList())

    private fun assertSource(chapter: EpubChapter, pages: List<ReaderPage>, text: String) {
        assertEquals(text, pages.joinToString("", transform = ReaderPage::sourceText))
        val index = ChapterCfiIndex(chapter)
        var offset = 0
        for (page in pages) {
            assertEquals(offset, page.firstOffset)
            assertEquals(page.sourceText.length, page.endOffset - page.firstOffset)
            offset = page.endOffset
            if (page.sourceText.isNotEmpty()) {
                assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
                assertNotNull(index.resolve(assertNotNull(page.endCfi)))
            }
            for (line in page.lines) {
                assertNotNull(index.resolve(assertNotNull(line.firstCfi)))
                assertNotNull(index.resolve(assertNotNull(line.endCfi)))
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
