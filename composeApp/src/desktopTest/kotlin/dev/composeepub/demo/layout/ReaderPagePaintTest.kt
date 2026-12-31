package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssTextDecorationLine
import dev.composeepub.demo.css.CssTextDecorationStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReaderPagePaintTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val night = ReaderPaintPalette(Color.Black, Color(0xFFBABDB7))

    private val splitInk = "linear-gradient(to right,red 0% 50%,blue 50% 100%)"

    @Test
    fun 渐变只绘制文字轮廓且保留排版和命中() {
        val plain = pages(chapter("", paragraph(EpubText("MMMMMMMMMMMMMMM")))).single()
        val fills = listOf(
            "duokan-text-fill:$splitInk",
            "background:$splitInk;background-clip:text;color:transparent",
            "background:$splitInk;-webkit-background-clip:text;-webkit-text-fill-color:transparent",
        )
        for (fill in fills) {
            val page = pages(chapter("p{$fill}", paragraph(EpubText(plain.sourceText)))).single()
            val image = paint(page, prepareReaderPagePaint(page, night))
            assertTrue(pixels(image, Color.Blue) > 40, fill)
            assertTrue(pixels(image, Color.Red) > 40, fill)
            assertEquals(Color.Black.toArgb(), image.getRGB(237, 6), fill)
            assertEquals(plain.firstCfi, page.firstCfi)
            assertEquals(plain.endCfi, page.endCfi)
            assertEquals(plain.boundsForRange(0, 15), page.boundsForRange(0, 15))
            val ink = paint(page, prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black, true)))
            assertEquals(0, pixels(ink, Color.Red) + pixels(ink, Color.Blue))
            assertTrue(pixels(ink, Color.Black) > 80)
        }
    }

    @Test
    fun 行内短标题按自身宽度填色且同段其他文字保留原色() {
        val content = paragraph(span("-duokan-text-fill:$splitInk", "MMMM"), span("color:lime", "MMM"))
        val page = pages(chapter("", content)).single()
        val image = paint(page, prepareReaderPagePaint(page, night))
        assertTrue(pixels(image, Color.Red) > 15)
        assertTrue(pixels(image, Color.Blue) > 15)
        assertTrue(pixels(image, Color.Green) > 15)
        assertTrue((0..30).none { y -> (90..220).any { x -> image.getRGB(x, y) == Color.Blue.toArgb() } })
    }

    @Test
    fun 行内色带跨越子样式但相邻同样式元素独立起算() {
        fun title(vararg children: EpubNode) = EpubElement("span", mapOf("class" to "title"), children.toList())
        val four = EpubText("MMMM")
        val content = arrayOf(
            paragraph(title(four, span("font-weight:bold", "MMMM"), four)),
            paragraph(title(span("color:lime", "MMMM"), EpubText("MMMMMMMM"))),
            paragraph(title(EpubText("MMMMMM")), title(EpubText("MMMMMM"))),
            paragraph(title(four, title(four), EpubText("MMMMMMMM"))),
        )
        for (fill in listOf("duokan-text-fill:$splitInk", "background:$splitInk;background-clip:text;color:transparent")) {
            val page = pages(chapter(".title{$fill}", *content)).single()
            val image = paint(page, prepareReaderPagePaint(page, night))
            assertEquals("RRRRRRBBBBBBGGGGRRBBBBBBRRRBBBRRRBBBRRRRRRBBBBBBBBBB", letterColors(page, image), fill)
        }
    }

    @Test
    fun 行内渐变在强制换行与自动换行后延续色带() {
        val style = "duokan-text-fill:$splitInk"
        val text = "M".repeat(24)
        for (align in listOf("left", "justify")) {
            val chapter = chapter("p{text-align:$align;white-space:pre-wrap}",
                paragraph(span(style, "MMMMMMMM\nMMMMMMMM")), paragraph(span(style, text)))
            val page = pages(chapter).single()
            assertEquals(4, page.lines.size)
            val image = paint(page, prepareReaderPagePaint(page, night))
            assertEquals("R".repeat(8) + "B".repeat(8) + "R".repeat(12) + "B".repeat(12), letterColors(page, image), align)
        }
    }

    @Test
    fun 行内渐变按父级方向连接不同长度的片段() {
        val style = "background:$splitInk;background-clip:text;color:transparent;direction:ltr"
        val content = paragraph(span(style, "MMMMMMMM\nMMMM"))
        val page = pages(chapter("p{direction:rtl;text-align:left;white-space:pre-wrap}", content)).single()
        val image = paint(page, prepareReaderPagePaint(page, night))
        assertEquals("RRBBBBBBRRRR", letterColors(page, image))
    }

    @Test
    fun 显式复制行内背景时每行独立着色() {
        val base = "background:$splitInk;background-clip:text;color:transparent;"
        for (property in listOf("box-decoration-break", "-webkit-box-decoration-break")) {
            val content = paragraph(span("$base$property:clone", "MMMMMMMM\nMMMMMMMM"))
            val page = pages(chapter("p{white-space:pre-wrap}", content)).single()
            val image = paint(page, prepareReaderPagePaint(page, night))
            assertEquals("RRRRBBBBRRRRBBBB", letterColors(page, image), property)
        }
    }

    private fun letterColors(page: ReaderPage, image: BufferedImage) = buildString {
        for (index in page.sourceText.indices) {
            if (page.sourceText[index] != 'M') continue
            val box = page.boundsForRange(index, index + 1).single()
            val area = image.getSubimage(box.left.toInt(), box.top.toInt(), box.width.toInt(), box.height.toInt())
            val red = pixels(area, Color.Red)
            val blue = pixels(area, Color.Blue)
            val green = pixels(area, Color.Green)
            assertTrue(maxOf(red, blue, green) > 0, "第 ${index + 1} 个字没有填色")
            append(if (red > blue && red > green) 'R' else if (blue > green) 'B' else 'G')
        }
    }

    @Test
    fun 后续纯色能覆盖多看填色且隐藏内容不被画刷复活() {
        val content = paragraph(span("duokan-text-fill:$splitInk;color:lime", "MMMM"),
            span("duokan-text-fill:$splitInk;visibility:hidden", "MMMM"))
        val page = pages(chapter("", content)).single()
        val image = paint(page, prepareReaderPagePaint(page, night))
        assertTrue(pixels(image, Color.Green) > 15)
        assertEquals(0, pixels(image, Color.Red) + pixels(image, Color.Blue))
    }

    @Test
    fun 墨水屏按作者局部底色选择字色且能恢复渐变() {
        val fill = "linear-gradient(to right,white 0% 50%,blue 50% 100%)"
        val page = pages(chapter("p{background:black;duokan-text-fill:$fill}",
            paragraph(EpubText("MMMMMMMMMMMMMMM")))).single()
        val ink = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black, inkMode = true))
        val image = paint(page, ink)
        assertTrue((0..26).any { y -> (0..195).count { x -> image.getRGB(x, y) == Color.White.toArgb() } > 15 })
        assertEquals(0, pixels(image, Color.Blue))
        assertTrue(pixels(paint(page, prepareReaderPagePaint(page, night)), Color.Blue) > 40)
    }

    @Test
    fun 裁剪文字继承到子元素且前景色与当前色能覆盖() {
        val page = pages(chapter("p{background:$splitInk;background-clip:text;color:transparent}",
            paragraph(span("font-weight:bold", "MMMM"), span("color:lime", "MMMM"), EpubText("MMMMMMM")))).single()
        val image = paint(page, prepareReaderPagePaint(page, night))
        for (color in listOf(Color.Red, Color.Blue, Color.Green)) assertTrue(pixels(image, color) > 30, "$color")
        val solid = pages(chapter("p{background:lime;background-clip:text;color:transparent}",
            paragraph(EpubText("MMMM")))).single()
        val raster = paint(solid, prepareReaderPagePaint(solid, night))
        assertTrue(pixels(raster, Color.Green) > 15)
        assertEquals(Color.Black.toArgb(), raster.getRGB(200, 10))
    }

    @Test
    fun 两端对齐重排的软换行仍沿用整段渐变坐标() {
        val text = "M".repeat(48)
        val css = "p{text-align:justify;line-height:32px}"
        val fill = "p{duokan-text-fill:linear-gradient(to bottom,red 0% 50%,blue 50% 100%)}"
        val plain = pages(chapter(css, paragraph(EpubText(text)))).single()
        val page = pages(chapter(css + fill, paragraph(EpubText(text)))).single()
        assertTrue(page.lines.size >= 3)
        assertEquals(plain.lines.map { it.rect }, page.lines.map { it.rect })
        val image = paint(page, prepareReaderPagePaint(page, night))
        val middle = page.lines.size * 16
        val upper = image.getSubimage(0, 0, image.width, middle)
        val lower = image.getSubimage(0, middle, image.width, middle)
        assertEquals(0, pixels(upper, Color.Blue))
        assertEquals(0, pixels(lower, Color.Red))
        assertTrue(pixels(upper, Color.Red) > 80 && pixels(lower, Color.Blue) > 80)
    }

    @Test
    fun 跨页渐变保留段落原点且不改变断行与来源() {
        val text = List(8) { "MMMMMMMMMMMMMMM" }.joinToString("\n")
        val css = "p{white-space:pre;line-height:32px}"
        val fill = "p{duokan-text-fill:linear-gradient(to bottom,red 0% 50%,blue 50% 100%)}"
        val normal = pages(chapter(css, paragraph(EpubText(text))), 128)
        val actual = pages(chapter(css + fill, paragraph(EpubText(text))), 128)
        assertTrue(actual.size >= 2)
        assertEquals(normal.map { it.firstCfi to it.sourceText }, actual.map { it.firstCfi to it.sourceText })
        val first = paint(actual.first(), prepareReaderPagePaint(actual.first(), night))
        val last = paint(actual.last(), prepareReaderPagePaint(actual.last(), night))
        assertTrue(pixels(first, Color.Red) > 80)
        assertEquals(0, pixels(first, Color.Blue))
        assertTrue(pixels(last, Color.Blue) > 80)
        assertEquals(0, pixels(last, Color.Red))
    }

    @Test
    fun `真实重测改变字形像素且原页来源几何命中不变`() {
        val chapter = chapter("", paragraph(EpubText("ABCD")))
        val page = pages(chapter).single()
        val original = page.textSlices.single().layout
        val before = page.lines.map { it.rect to it.baseline }
        val paint = prepareReaderPagePaint(page, night)
        val painted = paint.layoutFor(original)
        assertNotSame(original.multiParagraph, painted.multiParagraph)
        assertGeometry(original, painted)
        assertEquals(before, page.lines.map { it.rect to it.baseline })
        assertEquals("ABCD", page.sourceText)
        assertTrue(pixels(paint(page, paint), Color(0xFFE6E6E6)) > 0)
        val index = ChapterCfiIndex(chapter)
        for (offset in page.sourceText.indices) {
            val rect = page.boundsForRange(offset, offset + 1).single()
            assertEquals(offset, assertNotNull(page.hitTest(rect.center, index)).offset)
        }
        assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
        assertNotNull(index.resolve(assertNotNull(page.endCfi)))
    }

    @Test
    fun `显式红色保留同底色兜底透明和隐藏文字不复活`() {
        val chapter = chapter("", paragraph(span("color: red", "R"), span("color: black", "B"),
            span("color: transparent", "T"), span("visibility: hidden", "H")))
        val page = pages(chapter).single()
        val image = paint(page, prepareReaderPagePaint(page, night))
        assertTrue(pixels(image, Color.Red) > 0)
        assertTrue(pixels(image, Color(0xFFE6E6E6)) > 0)
        for (offset in 2..3) {
            val rect = page.boundsForRange(offset, offset + 1).single()
            for (y in rect.top.toInt() until rect.bottom.toInt()) {
                for (x in rect.left.toInt() until rect.right.toInt()) assertEquals(Color.Black.toArgb(), image.getRGB(x, y))
            }
        }
        for (layout in page.textSlices.map { it.layout }) assertGeometry(layout, prepareReaderPagePaint(page, night).layoutFor(layout))
    }

    @Test
    fun 白底上有对比阴影的显式白字保留原色() {
        val page = pages(chapter("p { color:white; text-shadow:0 0 5px blue }", paragraph(EpubText("A")))).single()
        val layout = page.textSlices.single().layout
        val day = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
        assertSame(layout, day.layoutFor(layout))
        val ink = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black, true))
        assertNotSame(layout, ink.layoutFor(layout))
    }

    @Test
    fun `真实body页底启用显式色保留块背景与用户纸底不能冒充`() {
        val body = chapter("body { background: black }", paragraph(span("color: black", "B")))
        val page = pages(body).single()
        assertEquals(Color.Black, page.authorPageBackground)
        val palette = ReaderPaintPalette(Color.White, Color(0xFFCCCCCC))
        val bodyPaint = prepareReaderPagePaint(page, palette)
        assertSame(page.textSlices.single().layout, bodyPaint.layoutFor(page.textSlices.single().layout))
        assertEquals(0, pixels(paint(page, bodyPaint), palette.text))
        val block = pages(chapter("p { background: black }", paragraph(span("color: black", "B")))).single()
        assertNull(block.authorPageBackground)
        assertTrue(pixels(paint(block, prepareReaderPagePaint(block, palette)), Color(0xFFE6E6E6)) > 0)
        val plain = pages(chapter("", paragraph(EpubText("A")))).single()
        assertNull(plain.authorPageBackground)
        // 主题浅灰与白纸不足 2:1 时，默认正文用黑色。
        assertTrue(pixels(paint(plain, prepareReaderPagePaint(plain, palette)), Color.Black) > 0)
    }

    @Test
    fun 深色卡片深灰正文恢复可读且透明字强调色和后续正文互不影响() {
        val card = EpubElement("div", mapOf("style" to "background:#101010"), listOf(paragraph(
            span("color:#222", "ABC"), span("color:#300", "DEF"), span("color:transparent", "G"),
        )))
        val page = pages(chapter("", card, paragraph(EpubText("HIJ")))).single()
        val day = ReaderPaintPalette(Color.White, Color.Black)
        val prepared = prepareReaderPagePaint(page, day)
        val image = paint(page, prepared)
        assertTrue(pixels(image, Color(0xFF330000)) > 0)
        for ((i, line) in page.lines.withIndex()) {
            val color = if (i == 0) Color.White else Color.Black
            val area = image.getSubimage(0, line.rect.top.toInt(), 40, line.rect.height.toInt())
            assertTrue(pixels(area, color) > 0)
        }
        for (slice in page.textSlices) assertGeometry(slice.layout, prepared.layoutFor(slice.layout))
        val style = ReaderPaintStyle(0xFF222222u, 0xFF101010u, explicit = true)
        assertEquals(Color(0xFFE6E6E6), night.textColor(style, false))
        assertEquals(Color(0xFF222222), night.textColor(style, true))
        assertEquals(0f, night.textColor(style.copy(color = 0u), false).alpha)
    }

    @Test
    fun `生成内容跨页切片以及作者浅字暗卡保留有效背景来源`() {
        val content = EpubText("ABCD ".repeat(30).trimEnd())
        val chapter = chapter("p::before { content: '引'; color: red } p { background: #111 }", paragraph(content))
        val bookPages = pages(chapter, height = 64)
        assertTrue(bookPages.size > 1)
        assertEquals(content.text, bookPages.joinToString("") { it.sourceText })
        for (page in bookPages) {
            val paint = prepareReaderPagePaint(page, night)
            for (slice in page.textSlices) assertGeometry(slice.layout, paint.layoutFor(slice.layout))
            assertTrue(pixels(paint(page, paint), Color(0xFFE6E6E6)) > 0)
        }
        assertTrue(pixels(paint(bookPages.first(), prepareReaderPagePaint(bookPages.first(), night)), Color.Red) > 0)
        val card = pages(chapter("p { background: #111; color: white }", paragraph(EpubText("ABC")))).single()
        assertTrue(pixels(paint(card, prepareReaderPagePaint(card, night)), Color.White) > 0)
    }

    @Test
    fun `CJK最终单行参数正负缩进及RTL复杂span逐码元几何严格等值`() {
        val cases = listOf(
            "p { text-align: justify; text-indent: 36px }" to paragraph(EpubText("山川一夜落寒雪，石阶前后映晨光。".repeat(4))),
            "p { text-align: justify; text-indent: -18px }" to paragraph(EpubText("山川一夜落寒雪，石阶前后映晨光。".repeat(4))),
            "p { direction: rtl; text-align: right }" to paragraph(EpubText("אבג ABC דהו")),
            "" to paragraph(EpubText("AB "), span("font-weight:bold;font-style:italic", "Bold"), span("vertical-align:super", "2"), EpubText(" 😀C")),
            "" to paragraph(EpubText("of"), span("color:#24211e", "fi"), EpubText("ce")),
            "" to paragraph(EpubText("A"), EpubElement("img", mapOf("src" to "marker.png",
                "style" to "width:22px;height:12px"), emptyList()), EpubText("B")),
            "p { white-space: pre-wrap }" to paragraph(EpubText("AB  \n\nCD  ")),
        )
        for ((css, node) in cases) {
            for (page in pages(chapter(css, node))) {
                val paint = prepareReaderPagePaint(page, night)
                for (slice in page.textSlices) assertGeometry(slice.layout, paint.layoutFor(slice.layout))
            }
        }
    }

    @Test
    fun `作者底色透明或隐藏不触发整页策略且父背景保持合成`() {
        for (css in listOf("body { background: transparent }", "body { background: red; visibility: hidden }")) {
            assertNull(pages(chapter(css, paragraph(EpubText("ABC")))).single().authorPageBackground)
        }
        val page = pages(chapter("p { background: blue }", paragraph(span("background: rgba(255,0,0,.5)", "ABC")))).single()
        val source = ReaderPaintStyle.decode(page.textSlices.single().layout.layoutInput.text
            .getStringAnnotations(ReaderPaintAnnotation, 0, 1).single().item)
        assertEquals(readerPaintBackground(0xFF0000FFu, 0x80FF0000u), source.background)
        assertFalse(source.explicit)
    }

    @Test
    fun `墨水屏文字按实际底色覆盖作者颜色并保留全透明文字`() {
        val ink = ReaderPaintPalette(Color.White, Color.Black, inkMode = true)
        val red = ReaderPaintStyle(0xFFFF0000u, 0xFFFFFFFFu, explicit = true)
        val redOnDark = red.copy(background = 0xFF101010u)
        val transparent = ReaderPaintStyle(0x00FF0000u, 0xFF000000u, explicit = true)

        assertEquals(Color.Black, ink.textColor(red, preserveExplicit = true))
        assertEquals(Color.White, ink.textColor(redOnDark, preserveExplicit = true))
        assertEquals(0f, ink.textColor(transparent, preserveExplicit = true).alpha)
    }

    @Test
    fun `墨水屏仅压正文文字且保留作者彩色整页背景`() {
        val page = pages(chapter("body { background: #336699 }", paragraph(span("color: red", "A")))).single()
        val ink = ReaderPaintPalette(Color.White, Color.Black, inkMode = true)
        val inkPaint = prepareReaderPagePaint(page, ink)
        val image = paint(page, inkPaint)

        assertEquals(Color(0xFF336699), page.authorPageBackground)
        assertSame(ink, inkPaint.palette)
        assertGeometry(page.textSlices.single().layout, inkPaint.layoutFor(page.textSlices.single().layout))
        assertTrue(inkPaint.layoutFor(page.textSlices.single().layout).layoutInput.text.spanStyles
            .any { it.item.color == Color.Black || it.item.color == Color.White })
        assertEquals(Color(0xFF336699).toArgb(), image.getRGB(0, 0))
    }

    @Test
    fun `墨水屏不以块或表格渐变首色推断正文底色并精确重绘`() {
        val gradient = "linear-gradient(to right, #000000, #ffffff)"
        val cases = listOf(
            "p { background: $gradient }" to
                paragraph(span("color: red", "A")),
            "" to paragraph(span("color: red; background: $gradient", "A")),
            "table { border-spacing: 0 }" to oneCellTable(
                EpubElement("div", emptyMap(), listOf(
                    EpubElement("p", mapOf("style" to "background: $gradient"), listOf(span("color: red", "A"))),
                )),
            ),
            "table { border-spacing: 0 }" to oneCellTable(
                paragraph(span("color: red; background: $gradient", "A")),
            ),
            "table { border-spacing: 0 }" to oneCellTable(
                paragraph(span("color: red", "A")), "background: $gradient",
            ),
        )
        val ink = ReaderPaintPalette(Color.White, Color.Black, inkMode = true)
        for ((css, node) in cases) {
            val page = pages(chapter(css, node)).single()
            val original = page.textSlices.single().layout
            val annotation = original.layoutInput.text
                .getStringAnnotations(ReaderPaintAnnotation, 0, original.layoutInput.text.length).single()
            val source = ReaderPaintStyle.decode(annotation.item)
            val painted = prepareReaderPagePaint(page, ink)
            val text = painted.layoutFor(original).layoutInput.text
            val actualColor = text.spanStyles
                .filter { it.start == annotation.start && it.end == annotation.end }
                .last().item.color

            assertNull(source.background)
            assertEquals(Color.Black, actualColor)
        }
    }

    @Test
    fun `墨水屏表格文字按单元格纯色底色选择黑白`() {
        val page = pages(chapter(
            "table { border-spacing: 0 }",
            oneCellTable(EpubElement("div", emptyMap(), listOf(paragraph(EpubText("A")))), "background-color: #000000"),
        )).single()
        val original = page.textSlices.single().layout
        val annotation = original.layoutInput.text
            .getStringAnnotations(ReaderPaintAnnotation, 0, original.layoutInput.text.length).single()
        val source = ReaderPaintStyle.decode(annotation.item)
        val painted = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black, inkMode = true))
        val text = painted.layoutFor(original).layoutInput.text
        val actualColor = text.spanStyles
            .filter { it.start == annotation.start && it.end == annotation.end }
            .last().item.color

        assertEquals(0xFF000000u, source.background)
        assertEquals(Color.White, actualColor)
    }

    @Test
    fun `圆角实线与双线使用背景外缘且内圈保留底色`() {
        val palette = ReaderPaintPalette(Color.White, Color.Black)
        for (style in listOf("solid", "double")) {
            val page = decoratedPage("border:6px $style red;border-radius:20% / 12px;background:lime")
            val box = page.borders.single().rect
            val image = paint(page, prepareReaderPagePaint(page, palette))
            val x = box.left.toInt()
            val y = box.top.toInt()
            assertEquals(Color.White.toArgb(), image.getRGB(x, y))
            assertEquals(Color.Red.toArgb(), image.getRGB(x + 1, box.center.y.toInt()))
            val middle = if (style == "solid") Color.Red else Color.Green
            assertEquals(middle.toArgb(), image.getRGB(x + 3, box.center.y.toInt()))
            assertEquals(Color.Green.toArgb(), image.getRGB(box.center.x.toInt(), y + 7))
        }
    }

    @Test
    fun `文字阴影支持多看别名继承和取消且不改变原文与行框`() {
        val palette = ReaderPaintPalette(Color.White, Color.Black)
        fun sample(css: String) = pages(chapter(css, paragraph(span("", "ABC"), span("text-shadow:none", "DEF")))).single()
        val base = sample("")
        for (name in listOf("text-shadow", "duokan-text-shadow", "-duokan-text-shadow")) {
            val page = sample("p { $name: .3em 3px 0 red; text-shadow: 0 0 -2px green }")
            val image = paint(page, prepareReaderPagePaint(page, palette))
            assertTrue(pixels(image, Color.Red) > 0)
            assertEquals(base.lines.map { it.rect }, page.lines.map { it.rect })
            assertEquals(base.firstCfi, page.firstCfi)
            assertEquals(base.sourceText, page.sourceText)
            val spans = page.textSlices.first().layout.layoutInput.text.spanStyles
            assertTrue(spans.any { it.start == 0 && it.item.shadow?.color == Color.Red })
            assertTrue(spans.none { it.end > 3 && it.item.shadow != null })
        }
    }

    @Test
    fun `多层文字阴影按声明顺序全部绘制且不改变行框`() {
        val palette = ReaderPaintPalette(Color.White, Color.Black)
        val content = paragraph(EpubText("ABC"))
        val base = pages(chapter("", content)).single()
        val page = pages(chapter("p { text-shadow: 6px 4px 0 red, -6px -4px 0 blue }", content)).single()
        val image = paint(page, prepareReaderPagePaint(page, palette))
        assertTrue(pixels(image, Color.Red) > 0)
        assertTrue(pixels(image, Color.Blue) > 0)
        assertEquals(base.lines.map { it.rect }, page.lines.map { it.rect })
        assertEquals(base.sourceText, page.sourceText)
        val span = page.textSlices.first().layout.layoutInput.text.spanStyles.first { it.end >= 3 }
        assertEquals(Color.Red, span.item.shadow?.color)
    }

    @Test
    fun 多看和标准多层阴影只覆盖可见字形并保留字孔与空格() {
        val palette = ReaderPaintPalette(Color.White, Color.Black)
        val body = paragraph(span("visibility:hidden", "X"), span("color:transparent", "O O"), span("text-shadow:none", "Y"))
        for (name in listOf("text-shadow", "duokan-text-shadow", "-duokan-text-shadow")) {
            val page = pages(chapter("p { $name: 80px 0 red, 160px 0 blue }", body)).single()
            val prepared = prepareReaderPagePaint(page, palette)
            val image = paint(page, prepared)
            val repeated = paint(page, prepared)
            assertTrue(pixels(image, Color.Red) > 0)
            for (y in 0 until 32) for (x in 0 until 80) {
                val first = image.getRGB(x + 80, y)
                val second = image.getRGB(x + 160, y)
                assertEquals(first and 0xff, (second shr 16) and 0xff, "$name ($x,$y)")
                assertEquals(second, repeated.getRGB(x + 160, y))
            }
        }
    }

    @Test
    fun 阴影按声明顺序覆盖并包含多看波浪线() {
        val palette = ReaderPaintPalette(Color.White, Color.Black)
        val text = paragraph(EpubText("OO"))
        val style = "text-shadow: 80px 0 red, 160px 0 blue, 160px 0 lime"
        fun render(decoration: String): BufferedImage {
            val page = pages(chapter("p { $style; $decoration }", text)).single()
            return paint(page, prepareReaderPagePaint(page, palette))
        }
        val plain = render("")
        val marked = render("text-decoration:duokan-wavyline;duokan-text-decoration-width:2px")
        assertTrue(pixels(plain, Color.Blue) > 0)
        assertEquals(0, pixels(plain, Color.Green))
        assertTrue(pixels(marked, Color.Blue) > pixels(plain, Color.Blue))
        assertTrue(pixels(marked, Color.Red) > pixels(plain, Color.Red))
    }

    @Test
    fun 汉字波浪线默认避开基线下方笔画并保留作者偏移() {
        val wave = "text-decoration:duokan-wavyline;duokan-text-decoration-width:1px"
        val page = pages(chapter("", paragraph(span(wave, "四部叢刊"),
            span("$wave;text-underline-offset:1px", "音釋"), span(wave, "AB")))).single()
        val prepared = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
        val lines = prepared.underlines.values.flatten()
        assertTrue((lines[0].underlineOffset ?: 0f) > 1f)
        assertEquals(1f, lines[1].underlineOffset)
        assertEquals(null, lines[2].underlineOffset)
    }

    @Test
    fun `横排波浪下划线按作者颜色跨行绘制且保留原文坐标`() {
        val content = paragraph(span("font-weight:bold", "abcdefghij".repeat(5)))
        val base = pages(chapter("", content)).single()
        val page = pages(chapter("p { text-decoration: underline wavy red }", content)).single()
        val prepared = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
        val strokes = prepared.underlines.values.flatten()
        assertTrue(strokes.size > 1)
        assertTrue(strokes.all { it.color == Color.Red && it.style.name == "Wavy" })
        assertTrue(pixels(paint(page, prepared), Color.Red) > 0)
        assertEquals(base.lines.map { it.rect }, page.lines.map { it.rect })
        assertEquals(base.firstCfi, page.firstCfi)
        assertEquals(base.sourceText, page.sourceText)
    }

    @Test
    fun 祖先下划线贯穿子样式并独立保留颜色线宽和偏移() {
        val content = paragraph(EpubText("A"), span("color:blue;text-decoration:none", "B"),
            span("text-decoration:underline blue 3px;text-underline-offset:1px", "C"), EpubText("D"))
        val page = pages(chapter("p{color:red;text-decoration:underline 2px;text-underline-offset:25%}", content)).single()
        val prepared = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
        val lines = prepared.underlines.values.single()
        assertEquals(listOf(0 to 4, 2 to 3), lines.map { it.start to it.end })
        assertEquals(listOf(Color.Red, Color.Blue), lines.map { it.color })
        assertEquals(listOf(2f, 3f), lines.map { it.rect.height })
        assertEquals(listOf(6f, 1f), lines.map { it.underlineOffset })
        val image = paint(page, prepared)
        assertTrue((0 until 32).any { y -> (1..53).all { x -> image.getRGB(x, y) == Color.Red.toArgb() } })
    }

    @Test
    fun 单元格波浪线穿过块级段落和行内删除线() {
        val table = oneCellTable(
            paragraph(EpubText("A"), span("text-decoration:line-through blue 2px", "B"), EpubText("C")),
            "text-decoration:duokan-wavyline red 2px",
        )
        val page = pages(chapter("table{border-spacing:0}", table)).single()
        val prepared = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
        val lines = prepared.underlines.values.flatten()
        assertEquals(listOf(0 to 3, 1 to 2), lines.map { it.start to it.end })
        assertEquals(listOf(Color.Red, Color.Blue), lines.map { it.color })
        assertEquals(listOf("Wavy", "Solid"), lines.map { it.style.name })
    }

    @Test
    fun 祖先装饰仅在有阴影的子跨度投影() {
        val content = paragraph(EpubText("O"), span("text-shadow:80px 0 blue,160px 0 lime", "O"), EpubText("O"))
        fun render(css: String): BufferedImage {
            val page = pages(chapter(css, content)).single()
            return paint(page, prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black)))
        }
        val plain = render("")
        val marked = render("p{text-decoration:underline red 2px;text-underline-offset:3px}")
        for (color in listOf(Color.Blue, Color.Green)) {
            assertTrue(pixels(marked, color) - pixels(plain, color) in 20..32)
        }
    }

    @Test
    fun 多看装饰宽度与标准线宽在相邻字间保持独立() {
        val content = paragraph(
            span("text-decoration:duokan-wavyline;duokan-text-decoration-width:3px;duokan-text-decoration-color:red", "AB"),
            span("text-decoration:underline wavy red 5px", "CD"),
        )
        val page = pages(chapter("", content)).single()
        val prepared = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
        val lines = prepared.underlines.values.flatten()
        assertEquals(listOf(3f, 5f), lines.map { it.rect.height })
        assertTrue(lines.all { it.color == Color.Red && it.style.name == "Wavy" })
        assertTrue(pixels(paint(page, prepared), Color.Red) > 0)
    }

    @Test
    fun 独立文字行的双线允许越过行底且仍服从作者裁剪() {
        fun rows(overflow: String): List<Int> {
            val page = pages(chapter("p{overflow:$overflow;line-height:24px;height:24px}",
                paragraph(span("text-decoration:underline double red 2px;text-underline-offset:12px", "ABCD")))).single()
            val image = paint(page, prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black)))
            return (0 until image.height).filter { y -> image.getRGB(5, y) == Color.Red.toArgb() }
        }
        val visible = rows("visible")
        assertEquals(4, visible.size)
        assertTrue(visible.first() >= 24)
        assertTrue(rows("hidden").isEmpty())
    }

    @Test
    fun 细点线的线段与空隙等长() {
        val page = pages(chapter("", paragraph(span("text-decoration:underline dotted red 1px", "ABCDEFG")))).single()
        val image = paint(page, prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black)))
        val red = (0 until 60).filter { x -> (0 until 32).any { y -> image.getRGB(x, y) == Color.Red.toArgb() } }
        assertEquals((0 until 60 step 2).toList(), red)
    }

    @Test
    fun 三倍屏的粗点与虚线按设备线宽分配完整两端() {
        fun segments(style: CssTextDecorationStyle): Int {
            val image = ImageBitmap(300, 12)
            val rect = Rect(0f, 1f, 100f, 3f)
            val line = ReaderUnderline(0, 5, rect, Color.Red, style, CssTextDecorationLine.Underline)
            CanvasDrawScope().draw(Density(3f), LayoutDirection.Ltr, Canvas(image), Size(300f, 12f)) {
                scale(density, pivot = Offset.Zero) { drawCssDecoration(rect, line, BlendMode.SrcOver) }
            }
            val pixels = image.toPixelMap()
            fun ink(x: Int) = pixels[x, 6].alpha > .5f
            assertTrue(ink(0) && ink(299))
            return (0 until 300).count { ink(it) && (it == 0 || !ink(it - 1)) }
        }
        assertEquals(26, segments(CssTextDecorationStyle.Dotted))
        assertEquals(17, segments(CssTextDecorationStyle.Dashed))
    }

    @Test
    fun `同一段相邻装饰保持各自颜色与线型`() {
        val content = paragraph(span("text-decoration: underline double red", "AB"),
            span("text-decoration: underline dashed blue", "CD"),
            span("text-decoration: line-through dotted green", "EF"))
        val page = pages(chapter("", content)).single()
        val prepared = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
        val strokes = prepared.underlines.values.flatten()
        assertEquals(listOf("Double", "Dashed", "Dotted"), strokes.map { it.style.name })
        assertEquals(listOf(Color.Red, Color.Blue, Color(0xff008000)), strokes.map { it.color })
        assertEquals(listOf(0, 2, 4), strokes.map { it.start })
        val image = paint(page, prepared)
        for (stroke in strokes) assertTrue(pixels(image, stroke.color) > 0)
    }

    @Test
    fun 透明盒外阴影与轮廓按原边框盒绘制且不改变段落几何() {
        val original = decoratedPage("")
        val page = decoratedPage("box-shadow: 10px 0 0 1px rgb(255, 0, 0), 0 0 4px blue; " +
            "outline: solid currentColor; outline-width:.2em; outline-offset:2px; overflow:hidden")
        val image = paint(page, prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black)))
        val box = page.backgrounds.single().rect
        val y = box.center.y.toInt()
        val right = box.right.toInt()
        assertEquals(Color.White.toArgb(), image.getRGB(right - 1, y))
        assertEquals(Color.Red.toArgb(), image.getRGB(right + 1, y))
        assertEquals(Color.Blue.toArgb(), image.getRGB(right + 3, y))
        assertEquals(Color.Red.toArgb(), image.getRGB(right + 10, y))
        assertEquals(Color.White.toArgb(), image.getRGB(right + 11, y))
        assertEquals(original.lines.map { it.rect }, page.lines.map { it.rect })
        assertEquals(original.sourceText, page.sourceText)
        assertEquals(original.firstCfi, page.firstCfi)
    }

    @Test
    fun 内阴影不进入透明边框且外阴影支持模糊() {
        val page = decoratedPage("background:white;border:5px solid transparent;box-shadow:inset 6px 0 red")
        val image = paint(page, prepareReaderPagePaint(page, night))
        val box = page.backgrounds.single().rect
        val y = box.bottom.toInt() - 10
        val left = box.left.toInt()
        assertEquals(Color.White.toArgb(), image.getRGB(left + 3, y))
        assertEquals(Color.Red.toArgb(), image.getRGB(left + 7, y))
        assertEquals(Color.White.toArgb(), image.getRGB(left + 13, y))
        val blurred = decoratedPage("box-shadow: 5px 0 6px red; border-radius:8px")
        val painted = paint(blurred, prepareReaderPagePaint(blurred, night))
        val rect = blurred.backgrounds.single().rect
        val pixel = painted.getRGB(rect.right.toInt() + 5, rect.center.y.toInt())
        assertTrue((pixel shr 16 and 255) in 1..254)
    }

    @Test
    fun 单轴与静态滚动裁剪保留父盒自身轮廓() {
        for (rule in listOf("overflow:auto", "overflow:scroll", "overflow-x:hidden", "overflow-y:clip", "overflow:hidden auto")) {
            val page = decoratedPage("$rule;outline:2px solid blue", "p {width:120px;background:red}")
            val image = paint(page, prepareReaderPagePaint(page, night))
            val box = page.paintGroups.single { it.clipOverflow }.borderBox
            val y = box.center.y.toInt()
            val right = box.right.toInt()
            assertEquals(Color.Red.toArgb(), image.getRGB(right - 1, y), rule)
            assertEquals(Color.Blue.toArgb(), image.getRGB(right + 1, y), rule)
            val outside = if (rule == "overflow-y:clip") Color.Red else Color.Black
            assertEquals(outside.toArgb(), image.getRGB(right + 10, y), rule)
        }
    }

    @Test
    fun 多看与标准渐变字保留重复色带的起始位置() {
        val gradient = "repeating-linear-gradient(to right,red 25% 50%,blue 50% 75%)"
        for (fill in listOf("duokan-text-fill:$gradient", "background:$gradient;background-clip:text;color:transparent")) {
            val content = paragraph(span(fill, "MMMMMMMMMMMM"))
            val page = pages(chapter("", content)).single()
            val image = paint(page, prepareReaderPagePaint(page, night))
            assertEquals("BBBRRRBBBRRR", letterColors(page, image), fill)
        }
    }

    @Test
    fun 多看与标准对角渐变字按标题范围而非固定角度分色() {
        val gradient = "linear-gradient(to bottom right,red 0% 50%,blue 50% 100%)"
        for (fill in listOf("duokan-text-fill:$gradient", "background:$gradient;background-clip:text;color:transparent")) {
            val page = pages(chapter("p{$fill}", paragraph(EpubText("M".repeat(15))))).single()
            val image = paint(page, prepareReaderPagePaint(page, night))
            assertTrue(pixels(image.getSubimage(60, 0, 40, 32), Color.Blue) > 5, fill)
            assertTrue(pixels(image.getSubimage(140, 0, 40, 32), Color.Red) > 5, fill)
        }
    }

    @Test
    fun 径向和圆锥渐变仅改变字形填色且多看与标准写法一致() {
        val text = "M".repeat(14)
        val plain = pages(chapter("", paragraph(EpubText(text)))).single()
        val gradients = listOf(
            "radial-gradient(circle at top right,red 50px,blue 55px)",
            "radial-gradient(ellipse,red 42%,blue 48%)",
            "radial-gradient(ellipse 3em 36%,red 60%,blue 68%)",
            "radial-gradient(closest-corner ellipse at 25% 60%,red 55%,blue 58%)",
            "repeating-radial-gradient(ellipse at 25% 60%,red 0px 15px,blue 15px 30px)",
            "conic-gradient(red,red,blue,blue)",
            "conic-gradient(from .25turn at 40% 50%,red 0 180deg,blue 0)",
            "repeating-conic-gradient(at 3em 50%,red -15deg 30deg,blue 30deg 75deg)",
        )
        for (gradient in gradients) {
            val standard = "background:$gradient;background-clip:text;color:transparent"
            var reference: IntArray? = null
            for (rule in listOf(standard, "duokan-text-fill:$gradient", "-duokan-text-fill:$gradient")) {
                val page = pages(chapter("p{$rule}", paragraph(EpubText(text)))).single()
                val image = paint(page, prepareReaderPagePaint(page, night))
                assertTrue(pixels(image, Color.Red) > 10, rule)
                assertTrue(pixels(image, Color.Blue) > 10, rule)
                assertEquals(Color.Black.toArgb(), image.getRGB(237, 6), rule)
                assertEquals(plain.boundsForRange(0, text.length), page.boundsForRange(0, text.length))
                assertEquals(plain.firstCfi, page.firstCfi)
                val colors = image.getRGB(0, 0, 240, 32, null, 0, 240)
                if (reference == null) reference = colors else assertTrue(reference.contentEquals(colors), rule)
                val ink = paint(page, prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black, true)))
                assertEquals(0, pixels(ink, Color.Red) + pixels(ink, Color.Blue))
                assertTrue(pixels(ink, Color.Black) > 80)
            }
        }
    }

    @Test
    fun 半透明文字在字形内覆盖纯色背景且子元素保留原底色() {
        val content = paragraph(
            EpubText("MMMM"), span("color:transparent", "MMMM"), span("color:lime", "MMMM"),
        )
        val css = "p{background:blue;background-clip:text;color:rgba(255,0,0,.5)}"
        val page = pages(chapter(css, content)).single()
        val painted = paint(page, prepareReaderPagePaint(page, night))
        for (color in listOf(Color(0xFF80007F), Color.Blue, Color.Green)) {
            assertTrue(pixels(painted, color) > 20, color.toString())
        }
        assertEquals(Color.Black.toArgb(), painted.getRGB(230, 12))
        assertEquals("M".repeat(12), page.sourceText)
    }

    @Test
    fun 文字前景与带底色的渐变按绘制顺序叠加且墨水屏不残留彩色() {
        val gradient = "linear-gradient(to right,rgba(255,0,0,.5) 50%,transparent 50%)"
        for (property in listOf("color", "-webkit-text-fill-color")) {
            val css = "p{background:lime $gradient;background-clip:text;$property:rgba(0,0,255,.5)}"
            val page = pages(chapter(css, paragraph(EpubText("M".repeat(15))))).single()
            val painted = paint(page, prepareReaderPagePaint(page, night))
            assertTrue(pixels(painted, Color(0xFF403F80)) > 20, property)
            assertTrue(pixels(painted, Color(0xFF007F80)) > 20, property)
            val ink = paint(page, prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black, true)))
            assertTrue(pixels(ink, Color.Black) > 30)
            assertEquals(0, pixels(ink, Color(0xFF403F80)) + pixels(ink, Color(0xFF007F80)))
        }
    }

    @Test
    fun 跨页盒只延续侧影且不在页缝重复投影() {
        val text = "AB CD ".repeat(18).trimEnd()
        val pages = pages(chapter("p { margin-left:20px; width:110px; box-shadow:8px 0 red }",
            paragraph(EpubText(text))), height = 90)
        assertTrue(pages.size > 1)
        for (page in pages) {
            val background = page.backgrounds.single()
            val box = assertNotNull(background.backgroundBox)
            assertFalse(box.starts && box.ends)
            val image = paint(page, prepareReaderPagePaint(page, night))
            val right = background.rect.right.toInt()
            for (y in 0 until image.height) {
                val inside = y + .5f in background.rect.top..background.rect.bottom
                val red = (0 until image.width).filter { image.getRGB(it, y) == Color.Red.toArgb() }
                assertEquals(if (inside) (right until right + 8).toList() else emptyList(), red, "行 $y")
            }
        }
    }

    @Test
    fun 圆角双线轮廓按外偏移绘制两个同心环() {
        val page = decoratedPage("border-radius:14px; outline:9px double red; outline-offset:2px")
        val image = paint(page, prepareReaderPagePaint(page, night))
        val rect = page.backgrounds.single().rect
        val top = rect.top.toInt()
        val left = rect.left.toInt()
        val red = Color.Red.toArgb()
        val rows = (1..12).filter { image.getRGB(rect.center.x.toInt(), top - it) == red }
        assertEquals(listOf(3, 4, 5, 9, 10, 11), rows)
        assertEquals(Color.Black.toArgb(), image.getRGB(left - 9, top - 9))
        assertEquals(red, image.getRGB(left - 3, top - 3))
    }

    @Test
    fun 分页切口保留闭合轮廓的圆角() {
        val css = "p{margin-left:20px;width:140px;border-radius:16px;outline:4px solid red;outline-offset:-4px}"
        val pages = pages(chapter(css, paragraph(EpubText("AB CD ".repeat(22)))), height = 96)
        assertTrue(pages.size >= 3)
        val page = pages[1]
        val background = page.backgrounds.single()
        val box = assertNotNull(background.backgroundBox)
        assertFalse(box.starts || box.ends)
        val image = paint(page, prepareReaderPagePaint(page, night))
        val x = background.rect.left.toInt()
        val y = background.rect.top.toInt()
        val red = Color.Red.toArgb()
        assertFalse(image.getRGB(x + 1, y + 1) == red)
        assertEquals(red, image.getRGB(x + 5, y + 5))
        assertEquals(red, image.getRGB(x + 40, y + 1))
    }

    @Test
    fun 负偏移轮廓覆盖盒内背景() {
        val rounded = decoratedPage("border-radius:12px; outline:2px solid red; outline-offset:-6px",
            "p {background:white}")
        val image = paint(rounded, prepareReaderPagePaint(rounded, night))
        val box = rounded.backgrounds.first { it.backgroundBox?.decoration != null }.rect
        val x = box.right.toInt() - 5
        assertEquals(Color.Red.toArgb(), image.getRGB(x, box.center.y.toInt()))
        assertEquals(Color.White.toArgb(), image.getRGB(x, box.top.toInt() + 5))
    }

    @Test
    fun 非法盒阴影整条回退且不覆盖已有颜色() {
        for (bad in listOf("8px red 0", "8px inset 0", "8px 0 red, 1px blue", "8px 0 red,", "8px 0 -1px red")) {
            val page = decoratedPage("box-shadow:8px 0;box-shadow:$bad")
            val box = page.backgrounds.single().rect
            val image = paint(page, prepareReaderPagePaint(page, night))
            assertEquals(Color.Blue.toArgb(), image.getRGB(box.right.toInt() + 4, box.center.y.toInt()), bad)
        }
    }

    @Test
    fun 内阴影沿透明边框内缘裁剪且外阴影扩张保留直角() {
        val page = decoratedPage("background:white;border:4px solid transparent;border-radius:8px 0;" +
            "box-shadow:inset 0 0 0 5px red,0 0 0 6px blue")
        val image = paint(page, prepareReaderPagePaint(page, night))
        val box = page.backgrounds.single().rect
        val left = box.left.toInt()
        val top = box.top.toInt()
        assertEquals(Color.White.toArgb(), image.getRGB(left + 4, top + 4))
        assertEquals(Color.Red.toArgb(), image.getRGB(left + 6, top + 6))
        assertEquals(Color.Blue.toArgb(), image.getRGB(box.right.toInt() + 5, top - 6))
    }

    @Test
    fun 小数偏移的两层内阴影在左右两端都保留部分覆盖() {
        val page = decoratedPage("background:#ddd;box-shadow:inset .125px 0 red,inset -.125px 0 blue")
        val image = paint(page, prepareReaderPagePaint(page, night))
        val box = page.backgrounds.single().rect
        val y = box.center.y.toInt()
        val left = image.getRGB(box.left.toInt(), y)
        val right = image.getRGB(box.right.toInt() - 1, y)
        assertTrue((left shr 16 and 255) in 223..227 && (left and 255) in 191..195)
        assertTrue((right and 255) in 223..227 && (right shr 16 and 255) in 191..195)
    }

    private fun decoratedPage(style: String, extra: String = ""): ReaderPage {
        val css = "body,p{margin:0} p{line-height:32px} div{margin:20px;width:80px;font:10px serif;color:blue;$style} $extra"
        lateinit var page: ReaderPage
        withEpubBook(progressBookEntries(listOf("<div><p>A</p></div><p>尾</p>"), css)) {
            page = pages(it.loadChapter(0)).single()
        }
        return page
    }

    private fun assertGeometry(original: TextLayoutResult, painted: TextLayoutResult) {
        val a = original.layoutInput
        val b = painted.layoutInput
        assertEquals(a.text.text, b.text.text)
        assertEquals(a.style, b.style)
        assertEquals(a.constraints, b.constraints)
        assertEquals(a.placeholders, b.placeholders)
        assertEquals(a.softWrap, b.softWrap)
        assertEquals(a.maxLines, b.maxLines)
        assertEquals(a.overflow, b.overflow)
        assertEquals(a.density, b.density)
        assertEquals(a.layoutDirection, b.layoutDirection)
        assertSame(a.fontFamilyResolver, b.fontFamilyResolver)
        assertEquals(original.size, painted.size)
        assertEquals(original.placeholderRects, painted.placeholderRects)
        assertEquals(original.lineCount, painted.lineCount)
        for (line in 0 until original.lineCount) {
            assertEquals(original.getLineStart(line), painted.getLineStart(line))
            assertEquals(original.getLineEnd(line), painted.getLineEnd(line))
            assertEquals(original.getLineEnd(line, true), painted.getLineEnd(line, true))
            assertEquals(original.getLineBaseline(line), painted.getLineBaseline(line))
        }
        for (offset in a.text.indices) assertEquals(original.getBoundingBox(offset), painted.getBoundingBox(offset), "offset=$offset")
    }

    @Test
    fun 偏移按发起下划线的字号求值且简写不重置继承() {
        val palette = ReaderPaintPalette(Color.White, Color.Black)
        fun offsets(css: String, body: EpubElement): List<Float?> {
            val page = pages(chapter(css, body)).single()
            return prepareReaderPagePaint(page, palette).underlines.values.single().map { it.underlineOffset }
        }
        val nested = paragraph(span("font-size:16px;text-decoration:underline red", "A"))
        assertEquals(listOf(4f), offsets("p{text-underline-offset:25%}", nested))
        assertEquals(listOf(6f), offsets("p{text-underline-offset:.25em}", nested))
        val ancestor = paragraph(span("font-size:16px;text-underline-offset:-8px", "A"))
        assertEquals(listOf(6f), offsets("p{text-underline-offset:25%;text-decoration:underline red}", ancestor))
        val adjacent = paragraph(
            span("text-underline-offset:var(--gap)", "A"),
            span("text-underline-offset:calc(25% - 1px)", "B"),
            span("text-underline-offset:auto", "C"),
            span("text-underline-offset:2px;text-underline-offset:bad", "D"),
        )
        assertEquals(listOf(-2f, 5f, null, 2f), offsets(
            "p{--gap:-2px;text-underline-offset:4px} span{text-decoration:underline red}", adjacent,
        ))
    }

    @Test
    fun 上移的下划线位于行内底色与字形之间() {
        val palette = ReaderPaintPalette(Color.White, Color.Black)
        fun render(background: String): BufferedImage {
            val content = paragraph(span("text-decoration:underline red 3px;text-underline-offset:-8px;$background", "OO"))
            return pages(chapter("p{color:black}", content)).single().let { paint(it, prepareReaderPagePaint(it, palette)) }
        }
        val image = render("background:lime")
        assertTrue(pixels(image, Color.Green) > 0)
        val reds = pixels(image, Color.Red)
        assertTrue(reds > 0)
        assertEquals(reds, pixels(render(""), Color.Red))
        val rows = (0 until 32).filter { y -> (0 until 32).any { x -> image.getRGB(x, y) == Color.Red.toArgb() } }
        assertEquals(3, rows.size)
        assertTrue(rows.any { y -> (0 until 32).any { x -> image.getRGB(x, y) == Color.Black.toArgb() } })
    }

    private fun pages(chapter: EpubChapter, height: Int = 320) = paginateChapter(
        chapter, styleChapter(chapter), 240, height, measurer, trimTextEdges = false,
    )

    private fun chapter(css: String, vararg nodes: EpubNode): EpubChapter {
        val path = "EPUB/appearance.xhtml"
        return EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), nodes.toList()))),
            listOf(EpubStyleSheet(path, "body { margin:0 } p { margin:0; font-size:24px; font-family:monospace; line-height:32px } $css")))
    }

    private fun paragraph(vararg children: EpubNode) = EpubElement("p", emptyMap(), children.toList())
    private fun span(style: String, text: String) = EpubElement("span", mapOf("style" to style), listOf(EpubText(text)))
    private fun oneCellTable(content: EpubElement, style: String? = null): EpubElement {
        val attributes = style?.let { mapOf("style" to it) } ?: emptyMap()
        return EpubElement("table", emptyMap(), listOf(EpubElement("tr", emptyMap(), listOf(
            EpubElement("td", attributes, listOf(content)),
        ))))
    }

    private fun paint(page: ReaderPage, paint: ReaderPagePaint): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
                drawRect(paint.palette.background)
                drawReaderPage(page, paint)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
            }
        }

    private fun pixels(image: BufferedImage, color: Color): Int = (0 until image.height).sumOf { y ->
        (0 until image.width).count { x -> image.getRGB(x, y) == color.toArgb() }
    }
}
