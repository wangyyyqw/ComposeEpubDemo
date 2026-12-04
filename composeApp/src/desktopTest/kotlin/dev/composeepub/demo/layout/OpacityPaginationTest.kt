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

/** 从正式 CSS、分页和页面绘制验证组不透明度只合成一次。 */
class OpacityPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `半透明黑色块在白底上合成一次`() {
        val page = pages(
            "#box { width:80px; height:40px; background:black; opacity:.5 }",
            element("div", "box"),
        ).single()
        val group = assertNotNull(page.paintGroups.singleOrNull())
        assertEquals(.5f, group.opacity)
        assertTrue(page.textSlices.all { it.paintGroupId == group.id })
        val image = paint(page)
        assertNear(image, 10, 10, Color(127, 127, 127))
    }

    @Test
    fun `父半透明与子半透明嵌套相乘`() {
        val page = pages(
            "#outer { width:120px; height:80px; opacity:.5 } " +
                "#inner { width:60px; height:40px; background:red; opacity:.4 }",
            element("div", "outer", element("div", "inner")),
        ).single()
        val groups = page.paintGroups.sortedBy { it.order }
        assertEquals(2, groups.size)
        assertEquals(.5f, groups[0].opacity)
        assertEquals(.4f, groups[1].opacity)
        assertEquals(groups[0].id, groups[1].parentId)
        val image = paint(page)
        assertNear(image, 10, 10, Color(255, 204, 204))
        assertNear(image, 10, 50, Color.White)
    }

    @Test
    fun `重叠子背景在组内先合成再应用透明度`() {
        val page = pages(
            "#outer { width:120px; height:80px; background:red; opacity:.5 } " +
                "#inner { width:60px; height:40px; background:blue }",
            element("div", "outer", element("div", "inner")),
        ).single()
        val image = paint(page)
        // 子块蓝色先覆盖父块红色，再整体 50% 合成；逐 primitive 乘 alpha 会得到偏紫的值。
        assertNear(image, 10, 10, Color(127, 127, 255))
        assertNear(image, 10, 50, Color(255, 127, 127))
    }

    @Test
    fun `opacity 为零不绘制但保留原文与 CFI`() {
        val normal = pages(
            "#box { opacity:1 } p { margin:0; line-height:20px }",
            element("div", "box", paragraph("甲乙丙丁")),
        ).single()
        val hidden = pages(
            "#box { opacity:0 } p { margin:0; line-height:20px }",
            element("div", "box", paragraph("甲乙丙丁")),
        ).single()
        assertEquals(normal.sourceText, hidden.sourceText)
        assertEquals(normal.lines.map { it.rect to it.firstCfi to it.endCfi },
            hidden.lines.map { it.rect to it.firstCfi to it.endCfi })
        assertEquals(0f, assertNotNull(hidden.paintGroups.singleOrNull()).opacity)
        assertEquals(0, pixels(paint(hidden), Color.Black))
        assertTrue(nonWhitePixels(paint(normal)) > 0)
    }

    @Test
    fun `body 半透明时作者整页背景也只合成一次`() {
        val chapter = chapterFor(
            "body { background:black; opacity:.5 } p { margin:0 }",
            paragraph("正文"),
        )
        val page = paginate(chapter, height = 320).single()
        assertEquals(.5f, page.authorPageOpacity)
        assertNear(paint(page), 2, 2, Color(127, 127, 127))
    }

    @Test
    fun `跨页组每页独立绘制且原文不重复`() {
        val real = chapterFor(
            "#outer { opacity:.5 } p { margin:0; line-height:20px }",
            EpubElement("div", mapOf("id" to "outer"), (0 until 12).map { i -> paragraph("第${i}段半透明正文内容。") }),
        )
        val pages = paginate(real, height = 100)
        assertTrue(pages.size > 1)
        assertEquals((0 until 12).joinToString("") { i -> "第${i}段半透明正文内容。" }, pages.joinToString("") { it.sourceText })
        for (page in pages) {
            val group = assertNotNull(page.paintGroups.singleOrNull())
            assertEquals(.5f, group.opacity)
            assertTrue(page.textSlices.isNotEmpty())
            assertTrue(page.textSlices.all { it.paintGroupId == group.id })
        }
    }

    private fun pages(css: String, content: EpubNode, height: Int = 320): List<ReaderPage> =
        paginate(chapterFor(css, content), height)

    private fun paginate(chapter: EpubChapter, height: Int): List<ReaderPage> = paginateChapter(
        chapter, styleChapter(chapter), 240, height, measurer, trimTextEdges = false,
    )

    private fun chapterFor(css: String, content: EpubNode): EpubChapter {
        val path = "OPS/opacity.xhtml"
        return EpubChapter(
            0, path,
            EpubElement("html", emptyMap(), listOf(
                EpubElement("body", mapOf("style" to "margin:0"), listOf(content)),
            )),
            listOf(EpubStyleSheet("OPS/style.css", "body { margin:0 } $css")),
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

    private fun pixels(image: BufferedImage, color: Color): Int = (0 until image.height).sumOf { y ->
        (0 until image.width).count { x -> image.getRGB(x, y) == color.toArgb() }
    }

    private fun nonWhitePixels(image: BufferedImage): Int = (0 until image.height).sumOf { y ->
        (0 until image.width).count { x -> image.getRGB(x, y) != Color.White.toArgb() }
    }

    private fun assertNear(image: BufferedImage, x: Int, y: Int, expected: Color) {
        val actual = Color(image.getRGB(x, y))
        assertTrue(
            abs(actual.red * 255 - expected.red * 255) <= 3 &&
                abs(actual.green * 255 - expected.green * 255) <= 3 &&
                abs(actual.blue * 255 - expected.blue * 255) <= 3,
            "pixel($x,$y)=$actual expected=$expected",
        )
    }
}
