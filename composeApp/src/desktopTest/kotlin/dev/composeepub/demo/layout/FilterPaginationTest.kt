package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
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
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

/** 从正式 CSS、分页与页面绘制验证 filter 对整组内容生效。 */
class FilterPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `grayscale invert 与 opacity 作用于整组内容`() {
        val gray = paint(pages(
            "#box { width:80px; height:40px; background:#ff0000; filter:grayscale(1) }",
            element("div", "box"),
        ).single())
        assertNear(gray, 10, 10, Color(54, 54, 54), 2)

        val inverted = paint(pages(
            "#box { width:80px; height:40px; background:#ff0000; filter:invert(1) }",
            element("div", "box"),
        ).single())
        assertNear(inverted, 10, 10, Color(0, 255, 255), 2)

        val transparent = paint(pages(
            "#box { width:80px; height:40px; background:#ff0000; filter:opacity(.5) }",
            element("div", "box"),
        ).single())
        assertNear(transparent, 10, 10, Color(255, 127, 127), 3)
    }

    @Test
    fun `滤镜按声明顺序从左到右合成`() {
        val page = pages(
            "#box { width:80px; height:40px; background:#ff0000; filter:grayscale(1) invert(1) }",
            element("div", "box"),
        ).single()
        assertEquals(2, assertNotNull(page.paintGroups.singleOrNull()).filters.size)
        val image = paint(page)
        // 先灰度约 54，再反相约 201；反序会得到约 182。
        assertNear(image, 10, 10, Color(201, 201, 201), 3)
    }

    @Test
    fun `drop-shadow 绘制在内容下方并按偏移露出`() {
        val page = pages(
            "#box { width:60px; height:40px; background:blue; " +
                "filter:drop-shadow(20px 10px 0 red) }",
            element("div", "box"),
        ).single()
        val image = paint(page)
        assertNear(image, 5, 5, Color.Blue, 2)
        assertNear(image, 70, 45, Color.Red, 3)
        assertNear(image, 100, 100, Color.White, 1)
    }

    @Test
    fun 投影省略颜色或声明当前色时都跟随文字且独立颜色优先() {
        for (suffix in listOf("", " currentColor", " hwb(0 0% 0%)")) {
            val page = pages(
                "#box { width:60px; height:40px; background:blue; filter:drop-shadow(20px 10px$suffix);" +
                    "color:color(srgb 0 1 0) }",
                element("div", "box"),
            ).single()
            val expected = if ("hwb" in suffix) Color.Red else Color.Green
            assertNear(paint(page), 70, 45, expected, 2)
        }
    }

    @Test
    fun `blur 在盒边缘产生扩散`() {
        val page = pages(
            "#box { width:80px; height:40px; background:red; filter:blur(4px) }",
            element("div", "box"),
        ).single()
        val image = paint(page)
        assertEquals(1, assertNotNull(page.paintGroups.singleOrNull()).filters.size)
        assertTrue(image.getRGB(82, 20) != Color.White.toArgb(), "blur 应越过盒右缘")
        assertNear(image, 10, 10, Color.Red, 10)
    }

    @Test
    fun `filter 不改变分页原文行框与 CFI`() {
        val filtered = pages(
            "#box { background:red; filter:grayscale(1) }",
            element("div", "box", *Array(8) { paragraph("第${it}段内容") }),
            height = 100,
        )
        val plain = pages(
            "#box { background:red }",
            element("div", "box", *Array(8) { paragraph("第${it}段内容") }),
            height = 100,
        )
        assertEquals(plain.map { it.sourceText }, filtered.map { it.sourceText })
        assertEquals(plain.map { it.firstOffset to it.endOffset }, filtered.map { it.firstOffset to it.endOffset })
        assertEquals(plain.flatMap { it.lines }.map { it.rect }, filtered.flatMap { it.lines }.map { it.rect })
        assertEquals(plain.flatMap { it.lines }.map { it.firstCfi to it.endCfi },
            filtered.flatMap { it.lines }.map { it.firstCfi to it.endCfi })
    }

    private fun pages(css: String, content: EpubNode, height: Int = 320): List<ReaderPage> {
        val chapter = chapterFor(css, content)
        return paginateChapter(chapter, styleChapter(chapter), 240, height, measurer, trimTextEdges = false)
    }

    private fun chapterFor(css: String, content: EpubNode): EpubChapter {
        val path = "OPS/filter.xhtml"
        return EpubChapter(
            0, path,
            EpubElement("html", emptyMap(), listOf(EpubElement("body", mapOf("style" to "margin:0"), listOf(content)))),
            listOf(EpubStyleSheet("OPS/style.css", "body { margin:0 } p { margin:0; font-size:16px; line-height:24px } $css")),
        )
    }

    private fun element(tag: String, id: String, vararg children: EpubNode): EpubElement =
        EpubElement(tag, mapOf("id" to id), children.toList())

    private fun paragraph(text: String): EpubElement = EpubElement("p", emptyMap(), listOf(EpubText(text)))

    private fun paint(page: ReaderPage): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(
                cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat()),
            ) {
                drawRect(Color.White)
                drawReaderPage(page)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { data ->
                    ImageIO.read(ByteArrayInputStream(data.bytes))
                }
            }
        }

    private fun assertNear(image: BufferedImage, x: Int, y: Int, expected: Color, tolerance: Int) {
        val actual = image.getRGB(x, y)
        val expectedArgb = expected.toArgb()
        for (shift in intArrayOf(24, 16, 8, 0)) {
            val actualChannel = (actual ushr shift) and 0xFF
            val expectedChannel = (expectedArgb ushr shift) and 0xFF
            assertTrue(
                abs(actualChannel - expectedChannel) <= tolerance,
                "pixel($x,$y) expected $expectedArgb but was $actual",
            )
        }
    }
}
