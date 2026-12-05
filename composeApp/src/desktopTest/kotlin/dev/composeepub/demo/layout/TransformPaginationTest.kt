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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

/** 从正式 CSS、分页与页面绘制验证块级 transform。 */
class TransformPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `translate 按边框盒宽高解析百分比`() {
        val page = pages(
            "#box { width:100px; height:50px; background:red; transform:translate(20px, 10%) }",
            element("div", "box"),
        ).single()
        val group = assertNotNull(page.paintGroups.singleOrNull())
        assertEquals(1, group.transforms.size)
        val image = paint(page)
        assertColor(image, 25, 10, Color.Red)
        assertColor(image, 5, 10, Color.White)
        assertColor(image, 25, 61, Color.White)
    }

    @Test
    fun `scale 与 transform-origin 绕左上角缩放`() {
        val page = pages(
            "#box { width:100px; height:100px; background:blue; " +
                "transform:scale(.5); transform-origin:left top }",
            element("div", "box"),
        ).single()
        val image = paint(page)
        assertColor(image, 10, 10, Color.Blue)
        assertColor(image, 55, 10, Color.White)
        assertColor(image, 10, 55, Color.White)
    }

    @Test
    fun `rotate 90 度顺时针且允许 ink 越出组矩形`() {
        val page = pages(
            "#box { width:100px; height:40px; background:red; transform:rotate(90deg); " +
                "transform-origin:50px 20px }",
            element("div", "box"),
        ).single()
        val image = paint(page)
        // 原矩形绕中心旋转后变成 40 宽、100 高的竖条：x=30..70, y=-30..70；页内 y=0..70。
        assertColor(image, 50, 10, Color.Red)
        assertColor(image, 10, 10, Color.White)
        assertColor(image, 50, 80, Color.White)
    }

    @Test
    fun `translate 到页外不改变原文与 CFI`() {
        val moved = pages(
            "#box { background:red; transform:translate(500px, 0) }",
            element("div", "box", *Array(8) { paragraph("第${it}段内容") }),
            height = 100,
        )
        val plain = pages(
            "#box { background:red }",
            element("div", "box", *Array(8) { paragraph("第${it}段内容") }),
            height = 100,
        )
        assertEquals(plain.map { it.sourceText }, moved.map { it.sourceText })
        assertEquals(plain.map { it.firstOffset to it.endOffset }, moved.map { it.firstOffset to it.endOffset })
        assertEquals(plain.flatMap { it.lines }.map { it.rect }, moved.flatMap { it.lines }.map { it.rect })
        assertEquals(plain.flatMap { it.lines }.map { it.firstCfi to it.endCfi },
            moved.flatMap { it.lines }.map { it.firstCfi to it.endCfi })
        val image = paint(moved.first())
        assertColor(image, 10, 10, Color.White)
    }

    @Test
    fun `跨页元素每页独立成组并可继续变换`() {
        val pageList = pages(
            "#box { background:red; transform:translate(10px, 0) }",
            element("div", "box", *Array(10) { paragraph("第${it}段内容") }),
            height = 100,
        )
        assertTrue(pageList.size > 1)
        for (page in pageList) {
            val group = assertNotNull(page.paintGroups.singleOrNull())
            assertTrue(group.transforms.isNotEmpty())
            assertNull(group.parentId)
            val image = paint(page)
            assertColor(image, 5, 5, Color.White)
            assertColor(image, 200, 5, Color.Red)
        }
    }

    private fun pages(css: String, content: EpubNode, height: Int = 320): List<ReaderPage> {
        val chapter = chapterFor(css, content)
        return paginateChapter(chapter, styleChapter(chapter), 240, height, measurer, trimTextEdges = false)
    }

    private fun chapterFor(css: String, content: EpubNode): EpubChapter {
        val path = "OPS/transform.xhtml"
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

    private fun assertColor(image: BufferedImage, x: Int, y: Int, expected: Color) {
        assertEquals(expected.toArgb(), image.getRGB(x, y), "pixel($x,$y)")
    }
}
