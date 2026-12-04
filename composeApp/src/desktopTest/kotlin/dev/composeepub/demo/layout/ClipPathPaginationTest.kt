package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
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
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

/** 从正式 CSS、分页与页面绘制验证 clip-path 对整组内容生效。 */
class ClipPathPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `polygon 裁掉三角形外背景但保留内部文字`() {
        val page = pages(
            "#shape { width:120px; height:80px; background:red; clip-path:polygon(0 0, 100% 0, 50% 100%); color:white }",
            element("div", "shape", paragraph("三角形")),
        ).single()
        val group = assertNotNull(page.paintGroups.singleOrNull())
        assertNotNull(group.clipPath)
        val image = paint(page)
        assertColor(image, 60, 5, Color.Red)
        assertColor(image, 5, 70, Color.White)
        assertTrue(nonWhite(image, 50, 20) > 0)
    }

    @Test
    fun `inset round 裁掉四角`() {
        val page = pages(
            "#card { width:100px; height:60px; background:blue; clip-path:inset(0 round 20px) }",
            element("div", "card"),
        ).single()
        val image = paint(page)
        assertColor(image, 1, 1, Color.White)
        assertColor(image, 50, 30, Color.Blue)
    }

    @Test
    fun `circle 裁剪对背景边框文字图片统一生效`() {
        val page = pages(
            "#circle { width:120px; height:120px; background:red; border:8px solid blue; " +
                "clip-path:circle(40% at 50% 50%) }",
            element("div", "circle", paragraph("圆心")),
        ).single()
        val image = paint(page)
        assertColor(image, 2, 2, Color.White)
        assertColor(image, 60, 60, Color.Red)
    }

    @Test
    fun `clipping 不改变分页原文与 CFI`() {
        val clipped = pages(
            "#shape { clip-path:polygon(0 0, 100% 0, 50% 100%); background:red }",
            element("div", "shape", *Array(8) { paragraph("第${it}段内容") }),
            height = 100,
        )
        val plain = pages(
            "#shape { background:red }",
            element("div", "shape", *Array(8) { paragraph("第${it}段内容") }),
            height = 100,
        )
        assertEquals(plain.map { it.sourceText }, clipped.map { it.sourceText })
        assertEquals(plain.map { it.firstOffset to it.endOffset }, clipped.map { it.firstOffset to it.endOffset })
        assertEquals(plain.flatMap { it.lines }.map { it.rect }, clipped.flatMap { it.lines }.map { it.rect })
        assertEquals(plain.flatMap { it.lines }.map { it.firstCfi to it.endCfi },
            clipped.flatMap { it.lines }.map { it.firstCfi to it.endCfi })
    }

    private fun pages(css: String, content: EpubNode, height: Int = 320): List<ReaderPage> {
        val chapter = chapterFor(css, content)
        return paginateChapter(chapter, styleChapter(chapter), 240, height, measurer, trimTextEdges = false)
    }

    private fun chapterFor(css: String, content: EpubNode): EpubChapter {
        val path = "OPS/clip.xhtml"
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

    private fun nonWhite(image: BufferedImage, x: Int, y: Int): Int =
        if (image.getRGB(x, y) != Color.White.toArgb()) 1 else 0

    private fun assertColor(image: BufferedImage, x: Int, y: Int, expected: Color) {
        assertEquals(expected.toArgb(), image.getRGB(x, y), "pixel($x,$y)")
    }
}
