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

/** 验证背景色混合模式、表格行背景与分页几何不变。 */
class MixBlendModePaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `六种块背景混合模式生成对应真实颜色像素`() {
        val expected = listOf(
            "normal" to Color(64, 128, 192),
            "multiply" to Color(48, 64, 48),
            "screen" to Color(208, 192, 208),
            "overlay" to Color(161, 128, 96),
            "darken" to Color(64, 128, 64),
            "lighten" to Color(192, 128, 192),
        )
        for ((mode, color) in expected) {
            val image = paint(pages(
                "body { background:#c08040 } " +
                    "#box { width:80px; height:40px; background:#4080c0; mix-blend-mode:$mode }",
                element("div", "box"),
            ).single())
            assertNear(image, 10, 10, color, 3)
        }
    }

    @Test
    fun `纯渐变背景与实色加半透明渐变均在合成后混合一次`() {
        val opaque = "background-image:linear-gradient(#4080c0, #4080c0)"
        val translucent = "background-color:#80c040; " +
            "background-image:linear-gradient(rgba(64,128,192,0.5), rgba(64,128,192,0.5))"
        // 第二组先将渐变叠到元素底色，得到 (96,160,128)，再与页面底色相乘。
        for ((background, mode, expected) in listOf(
            Triple(opaque, "normal", Color(64, 128, 192)),
            Triple(opaque, "multiply", Color(48, 64, 48)),
            Triple(translucent, "normal", Color(96, 160, 128)),
            Triple(translucent, "multiply", Color(72, 80, 32)),
        )) {
            val page = pages(
                "body { background:#c08040 } #box { width:80px; height:40px; $background; mix-blend-mode:$mode }",
                element("div", "box"),
            ).single()
            val image = paint(page)
            assertNear(image, 40, 20, expected, 3)
            assertNear(image, 90, 20, Color(192, 128, 64), 1)
        }
    }

    @Test
    fun `表格行背景应用行样式混合模式`() {
        val table = EpubElement("table", mapOf("id" to "grid"), listOf(
            EpubElement("tbody", emptyMap(), listOf(
                EpubElement("tr", emptyMap(), listOf(
                    EpubElement("td", emptyMap(), listOf(EpubText("格"))),
                )),
            )),
        ))
        val image = paint(pages(
            "body { background:#ff0000 } " +
                "table { width:200px; border-spacing:0 } tr { background:#00ff00; mix-blend-mode:multiply }",
            table,
        ).single())
        assertNear(image, 100, 10, Color.Black, 3)
    }

    @Test
    fun `mix-blend-mode 不改变分页原文行框与 CFI`() {
        val blended = pages(
            "#box { mix-blend-mode:multiply; background:#e0e0e0 }",
            element("div", "box", *Array(8) { paragraph("第${it}段混合模式正文") }),
            height = 100,
        )
        val plain = pages(
            "",
            element("div", "box", *Array(8) { paragraph("第${it}段混合模式正文") }),
            height = 100,
        )
        assertEquals(plain.map { it.sourceText }, blended.map { it.sourceText })
        assertEquals(plain.map { it.firstOffset to it.endOffset }, blended.map { it.firstOffset to it.endOffset })
        assertEquals(plain.flatMap { it.lines }.map { it.rect }, blended.flatMap { it.lines }.map { it.rect })
        assertEquals(
            plain.flatMap { it.lines }.map { it.firstCfi to it.endCfi },
            blended.flatMap { it.lines }.map { it.firstCfi to it.endCfi },
        )
        assertTrue(blended.flatMap { it.backgrounds }.all { it.mixBlendMode.name == "Multiply" })
    }

    @Test
    fun `跨页块背景每页都按混合模式生成真实颜色像素`() {
        val paginated = pages(
            "body { background:#c0c0c0 } #box { background:#808080; mix-blend-mode:multiply }",
            element("div", "box", *Array(10) { paragraph("第${it}段跨页背景混合颜色验证。") }),
            height = 100,
        )
        assertTrue(paginated.size > 1)

        for (page in paginated) {
            val background = assertNotNull(
                page.backgrounds.firstOrNull { it.color?.toArgb() == Color(128, 128, 128).toArgb() },
                "每页都应保留跨页块的原始背景色",
            )
            val image = paint(page)
            val x = (background.rect.right.toInt() - 2).coerceIn(0, image.width - 1)
            val y = (background.rect.top.toInt() + 2).coerceIn(0, image.height - 1)
            assertNear(image, x, y, Color(96, 96, 96), 2)
        }
    }

    private fun pages(css: String, content: EpubNode, height: Int = 320): List<ReaderPage> {
        val chapter = chapterFor(css, content)
        return paginateChapter(chapter, styleChapter(chapter), 240, height, measurer, trimTextEdges = false)
    }

    private fun chapterFor(css: String, content: EpubNode): EpubChapter =
        EpubChapter(
            0, "OPS/mix-blend-mode.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", mapOf("style" to "margin:0"), listOf(content)))),
            listOf(EpubStyleSheet("OPS/style.css", "body { margin:0 } p { margin:0; font-size:16px; line-height:24px } $css")),
        )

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
