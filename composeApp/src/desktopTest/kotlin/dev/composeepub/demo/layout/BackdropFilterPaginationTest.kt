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

/** 从正式 CSS、分页与页面绘制验证 backdrop-filter 的背板采样与裁剪。 */
class BackdropFilterPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 嵌套背板可透过定位父组但不能穿过半透明合成边界() {
        for ((opacity, expected) in listOf("1" to Color.Yellow, "0.5" to Color.Blue)) {
            val page = pages(
                "body { background:red } #base { width:140px; height:60px; background:blue }" +
                    "#parent { position:absolute; left:15px; top:0; z-index:1; width:90px; height:50px; opacity:$opacity }" +
                    "#box { width:50px; height:30px; backdrop-filter:invert(1) }",
                element("div", "container", element("div", "base"),
                    element("div", "parent", element("div", "box"))),
            ).single()
            assertNear(paint(page), 30, 10, expected, 1)
        }
    }

    @Test
    fun 背板采样已有兄弟而不处理自身前景与后续叠层() {
        val page = pages(
            "body { background:red } #base { width:140px; height:60px; background:blue }" +
                "#box { position:absolute; left:20px; top:0; width:80px; height:40px; backdrop-filter:invert(1) }" +
                "#front { width:20px; height:20px; background:lime }" +
                "#later { position:absolute; left:60px; top:0; width:10px; height:20px; background:black; z-index:2 }",
            element("div", "container", element("div", "base"),
                element("div", "box", element("div", "front")), element("div", "later")),
        ).single()
        val image = paint(page)
        assertNear(image, 10, 10, Color.Blue, 1)
        assertNear(image, 30, 10, Color.Green, 1)
        assertNear(image, 65, 10, Color.Black, 1)
        assertNear(image, 80, 10, Color.Yellow, 1)
        assertNear(image, 150, 10, Color.Red, 1)
    }

    @Test
    fun 平移的背板按目标位置采样且不吸入更高层() {
        val page = pages(
            "body { background:red } #base { position:absolute; left:90px; top:0; width:60px; height:50px; background:blue }" +
                "#box { position:absolute; top:0; left:0; width:60px; height:40px; transform:translateX(70px);" +
                "backdrop-filter:invert(1); z-index:1 }",
            element("div", "container", element("div", "base"), element("div", "box")),
        ).single()
        val image = paint(page)
        assertNear(image, 30, 10, Color.Red, 1)
        assertNear(image, 80, 10, Color.Cyan, 1)
        assertNear(image, 100, 10, Color.Yellow, 1)
        assertNear(image, 140, 10, Color.Blue, 1)
    }

    @Test
    fun `backdrop-filter 处理页面背景并裁剪在元素盒内`() {
        val page = pages(
            "body { background:#ff0000 } " +
                "#box { width:80px; height:40px; backdrop-filter:grayscale(1) }",
            element("div", "box"),
        ).single()
        val group = assertNotNull(page.paintGroups.singleOrNull())
        assertEquals(listOf("grayscale"), group.backdropFilters.map { it.kind.name.lowercase() })
        assertTrue(group.filters.isEmpty())
        val image = paint(page)
        assertNear(image, 10, 10, Color(54, 54, 54), 2)
        assertNear(image, 100, 10, Color.Red, 2)
        assertNear(image, 10, 60, Color.Red, 2)
    }

    @Test
    fun `透明圆角背景滤镜只覆盖圆角盒内部并保留页背颜色`() {
        val page = pages(
            "body { background:#ff0000 } " +
                "#box { width:80px; height:40px; border-radius:16px; backdrop-filter:grayscale(1) }",
            element("div", "box"),
        ).single()
        val group = assertNotNull(page.paintGroups.singleOrNull())
        assertNotNull(assertNotNull(group.backdropBox).radius)
        val image = paint(page)
        assertNear(image, 1, 1, Color.Red, 2)
        assertNear(image, 40, 20, Color(54, 54, 54), 2)
        assertNear(image, 88, 10, Color.Red, 2)
    }

    @Test
    fun `backdrop-filter 链按声明顺序合成并支持 webkit 前缀`() {
        val standard = pages(
            "body { background:#ff0000 } " +
                "#box { width:80px; height:40px; backdrop-filter:grayscale(1) invert(1) }",
            element("div", "box"),
        ).single()
        assertNear(paint(standard), 10, 10, Color(201, 201, 201), 3)

        val prefixed = pages(
            "body { background:#00ff00 } " +
                "#box { width:80px; height:40px; -webkit-backdrop-filter:invert(1) }",
            element("div", "box"),
        ).single()
        assertNear(paint(prefixed), 10, 10, Color(255, 0, 255), 2)
    }

    @Test
    fun `backdrop-filter 不改变分页原文行框与 CFI`() {
        val filtered = pages(
            "#box { backdrop-filter:blur(2px) }",
            element("div", "box", *Array(8) { paragraph("第${it}段背面滤镜正文") }),
            height = 100,
        )
        val plain = pages(
            "",
            element("div", "box", *Array(8) { paragraph("第${it}段背面滤镜正文") }),
            height = 100,
        )
        assertEquals(plain.map { it.sourceText }, filtered.map { it.sourceText })
        assertEquals(plain.map { it.firstOffset to it.endOffset }, filtered.map { it.firstOffset to it.endOffset })
        assertEquals(plain.flatMap { it.lines }.map { it.rect }, filtered.flatMap { it.lines }.map { it.rect })
        assertEquals(
            plain.flatMap { it.lines }.map { it.firstCfi to it.endCfi },
            filtered.flatMap { it.lines }.map { it.firstCfi to it.endCfi },
        )
        assertTrue(filtered.all { page -> page.paintGroups.all { it.backdropFilters.isNotEmpty() } })
    }

    private fun pages(css: String, content: EpubNode, height: Int = 320): List<ReaderPage> {
        val chapter = chapterFor(css, content)
        return paginateChapter(chapter, styleChapter(chapter), 240, height, measurer, trimTextEdges = false)
    }

    private fun chapterFor(css: String, content: EpubNode): EpubChapter =
        EpubChapter(
            0, "OPS/backdrop-filter.xhtml",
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
