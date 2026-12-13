package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CancellationException
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 冻结空浮动与百分比高案例，经正式 EPUB、样式、分页及页面绘制入口验证。 */
class DecoratedFloatPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val baseCss = "html,body,p,div {margin:0;padding:0} " +
        "body {font-family:monospace;font-size:16px;line-height:20px;text-align:left}"

    @Test
    fun `浮动按行内字号测量表情且文字变体和非浮动沿用原生字宽`() {
        val css = ".f{float:left;width:100px}span{font-size:24px;letter-spacing:2px}"
        fun width(text: String, contract: ChapterLayoutContract, style: String = css) =
            render("<div class='f'><span>$text</span></div>", style, contract = contract).pages.single().lines.single().rect.width
        val formal = ChapterLayoutContract.FrozenPublication
        val raw = ChapterLayoutContract.RawViewport
        assertEquals(26f, width("❤️", formal), .01f)
        assertEquals(26f, width("⌚", formal), .01f)
        assertEquals(width("❤︎", raw), width("❤︎", formal), .01f)
        assertEquals(width("😀", raw, ""), width("😀", formal, ""), .01f)
    }

    @Test
    fun `正式浮动每个表情簇占一字位且保留原文命中与彩色绘制`() {
        for ((side, size) in listOf("left" to 16, "right" to 22)) {
            val text = "😀👩🏽‍🚀"
            val css = ".f{float:$side;width:2em;font-size:${size}px;line-height:1.6}"
            val result = render("<div class='f'>$text</div>", css, contract = ChapterLayoutContract.FrozenPublication)
            assertSource(result, text)
            val page = result.pages.single()
            val line = page.lines.single()
            assertEquals(size * 2f, line.rect.width, .01f)
            assertEquals(size * 1.6f, line.rect.height, .01f)
            val index = ChapterCfiIndex(result.chapter)
            for ((i, offset) in listOf(0, 2).withIndex()) {
                val point = Offset(line.rect.left + (i + .5f) * size, line.rect.center.y)
                val hit = assertNotNull(page.hitTest(point, index))
                assertEquals(offset, hit.offset)
                assertEquals(size.toFloat(), hit.rect.width, .01f)
                assertNotNull(index.resolve(assertNotNull(hit.cfi)))
            }
            val image = paint(page)
            assertTrue(image.getRGB(0, 0, image.width, image.height, null, 0, image.width).any {
                (it shr 16 and 255) > (it and 255) + 64
            })
        }
    }

    @Test
    fun `完全空的浮动盒保留占位和页面但不制造文字或CFI`() {
        val result = render("<div class='float'></div><p>正文</p>",
            ".float {float:left;width:60px;height:50px}")
        assertSource(result, "正文")
        val page = result.pages.single()
        assertEquals(1, page.lines.size)
        assertEquals(60f, page.lines.single().rect.left, .01f)
        val only = render("<div class='float'></div>",
            ".float {float:left;width:60px;height:50px;background:blue}").pages.single()
        assertTrue(only.lines.isEmpty())
        assertTrue(only.textSlices.isEmpty())
        assertEquals("", only.sourceText)
        assertEquals(0 to 0, only.firstOffset to only.endOffset)
        assertNull(only.firstCfi)
        assertNull(only.endCfi)
        assertEquals(60f, only.backgrounds.single().rect.width, .01f)
        assertEquals(50f, only.backgrounds.single().rect.height, .01f)
    }

    @Test
    fun `左右装饰浮动同排且文字背景边框共用透明度合成组`() {
        val result = render("<div class='left'>A</div><div class='right'>B</div><p>绕排文字</p>",
            ".left,.right {width:60px;height:50px;padding:2px;border:2px solid black;opacity:.5} " +
                ".left {float:left;background:red} .right {float:right;background:blue}")
        assertSource(result, "AB绕排文字")
        val page = result.pages.single()
        val backgrounds = page.backgrounds.sortedBy { it.rect.left }
        assertEquals(2, backgrounds.size)
        assertEquals(0f, backgrounds[0].rect.left, .01f)
        assertEquals(252f, backgrounds[1].rect.left, .01f)
        assertTrue(backgrounds.all { it.rect.top == 0f && it.rect.width == 68f && it.rect.height == 58f })
        assertEquals(2, page.borders.size)
        for (background in backgrounds) {
            val group = page.paintGroups.single { it.id == background.paintGroupId }
            assertEquals(.5f, group.opacity)
            assertTrue(page.borders.any { it.paintGroupId == group.id && it.rect == background.rect })
            assertTrue(page.textSlices.any { it.paintGroupId == group.id })
        }
        val text = page.lines.last()
        assertTrue(text.rect.left >= 68f && text.rect.right <= 252f)
        val pixels = paint(page)
        assertPixel(pixels, 20, 35, Color(255, 127, 127))
        assertPixel(pixels, 270, 35, Color(127, 127, 255))
        assertPixel(pixels, 1, 30, Color(127, 127, 127))
    }

    @Test
    fun `小数浮动边框的双重背景裁剪及合成匹配冻结像素`() {
        val page = render("<div class='f'></div>",
            ".f{float:left;margin-left:4px;margin-top:6.600006px;width:46px;height:20px;" +
                "border:2px solid #333;background:#ef6a55;opacity:.65}").pages.single()
        val image = paint(page, dpr = 3)
        val frozen = mapOf(18 to 0xFFFFFFFF, 19 to 0xFFF8F7F7, 20 to 0xFF797979,
            25 to 0xFF92817E, 26 to 0xFFF49D90, 91 to 0xFFAD9E9B, 92 to 0xFFFFFFFF)
        for ((row, color) in frozen) assertEquals(color.toInt(), image.getRGB(60, row), "第 $row 行")
    }

    @Test
    fun `透明度组内的彩色字形在实底与半透明底上分别合成一次`() {
        for (opaque in listOf(true, false)) {
            val css = if (opaque) "#ef6a55" else "rgba(239,106,85,.5)"
            val page = render("<div class='f'>Alpha</div>",
                ".f{float:left;width:100px;height:40px;padding:6px;background:$css;color:#245687;opacity:.65}").pages.single()
            val slice = page.textSlices.single()
            val base = page.backgrounds.single()
            val expected = paint(page, 3) {
                drawContext.canvas.saveLayer(base.rect, Paint().apply { alpha = .65f })
                drawReaderSolidRect(base.rect, checkNotNull(base.color), BlendMode.SrcOver)
                drawText(slice.layout, topLeft = slice.origin + Offset(0f, slice.paintShiftY),
                    blendMode = if (opaque) BlendMode.SrcAtop else BlendMode.SrcOver)
                drawContext.canvas.restore()
            }
            val actual = paint(page, 3)
            fun pixels(image: BufferedImage) = image.getRGB(0, 0, 300, 120, null, 0, 300)
            assertTrue(pixels(expected).contentEquals(pixels(actual)), css)
        }
    }

    @Test
    fun `浮动装饰裁剪不截断声明高度之外的可见文字`() {
        val page = render("<div class='f'>first<br/>second</div>",
            ".f{float:left;width:70px;height:4px;border:2px solid #333;background:red;opacity:.65}").pages.single()
        val background = page.backgrounds.single()
        val line = page.lines.last()
        assertTrue(line.rect.top > background.rect.bottom)
        assertTrue(page.paintGroups.all { it.contentClip == null })
        val image = paint(page)
        val top = line.rect.top.toInt()
        assertTrue(image.getRGB(0, top, image.width, line.rect.height.toInt(), null, 0, image.width).any { it != -1 })
    }

    @Test
    fun `浮动自身变换不增加装饰分片裁剪`() {
        val page = render("<div class='f'></div>",
            ".f{float:left;width:60px;height:30px;transform:translateY(2px);border:2px solid #333;background:red}").pages.single()
        assertNull(page.backgrounds.single().decorationClip)
        assertNull(page.borders.single().decorationClip)
    }

    @Test
    fun `祖先负外边距中的浮动保留实际装饰裁剪范围`() {
        val page = render("<div class='outer'><div class='inner'></div></div>",
            ".outer{margin-top:20px;margin-left:-3px;padding:4px;width:140px;height:100px;border:2px solid #333;background:red}" +
                ".inner{float:left;margin-top:6.6px;width:30px;height:20px;border:2px solid #666;background:blue}").pages.single()
        assertEquals(2, page.backgrounds.size)
        val nested = page.backgrounds.single { it.color == Color.Blue }
        assertTrue(nested.rect.top > 30f)
        val clip = assertNotNull(nested.decorationClip)
        assertEquals(nested.rect.top, clip.top)
        assertEquals(nested.rect.bottom, clip.bottom)
        assertTrue(clip.left <= nested.rect.left && clip.right >= nested.rect.right)
        assertEquals(clip, page.borders.single { it.rect == nested.rect }.decorationClip)
    }

    @Test
    fun `父子透明度嵌套在纯浮动父盒中仍各合成一次`() {
        val page = render("<div class='parent'><div class='float'>A</div></div>",
            ".parent {opacity:.5} .float {float:left;width:60px;height:40px;background:red;opacity:.4}")
            .pages.single()
        assertEquals(2, page.paintGroups.size)
        val child = page.paintGroups.single { it.opacity == .4f }
        val parent = page.paintGroups.single { it.opacity == .5f }
        assertEquals(parent.id, child.parentId)
        assertPixel(paint(page), 20, 30, Color(255, 204, 204))
    }

    @Test
    fun `同侧空浮动宽度不足时下移且clear等待最后一排`() {
        val result = render(
            "<div class='row'><div class='box blue'></div><div class='box green'></div>" +
                "<div class='box red'></div><p class='clear'>尾</p></div>",
            ".row {width:140px;margin-left:17px} .box {float:left;width:50px;height:50px} " +
                ".blue {background:blue} .green {background:green} .red {background:red} .clear {clear:both}",
        )
        assertSource(result, "尾")
        val page = result.pages.single()
        val rects = page.backgrounds.map { it.rect }
        assertEquals(listOf(17f to 0f, 67f to 0f, 17f to 50f), rects.map { it.left to it.top })
        assertEquals(100f, page.lines.single().rect.top, .01f)
    }

    @Test
    fun `父盒上边距边框和内边距只在浮动开头消费一次`() {
        val result = render("<div class='row'><div class='box'></div><div class='box'></div>" +
            "<div class='box'></div><p class='clear'>后</p></div>",
            ".row {margin-top:30px;padding-top:7px;border-top:2px solid black} " +
                ".box {float:left;width:50px;height:50px;background:blue} .clear {clear:both}")
        assertSource(result, "后")
        val page = result.pages.single()
        assertEquals(listOf(0f, 50f, 100f), page.backgrounds.map { it.rect.left })
        assertTrue(page.backgrounds.all { it.rect.top == 39f })
        assertEquals(89f, page.lines.single().rect.top, .01f)
    }

    @Test
    fun `窄父盒中的百分比浮动与半透明背景只按父宽计算并合成一次`() {
        val result = render("<div class='row'><div class='box'>&#160;</div><div class='box'>&#160;</div></div>" +
            "<p class='clear'>后</p>",
            ".row {width:140px;margin-left:17px} .box {float:left;width:50%;height:50px;" +
                "background:rgba(0,0,255,.5);opacity:.5} .clear {clear:both}")
        assertSource(result, "后")
        val page = result.pages.single()
        assertEquals(listOf(17f, 87f), page.backgrounds.map { it.rect.left })
        assertTrue(page.backgrounds.all { it.rect.width == 70f && it.rect.height == 50f })
        val pixels = paint(page)
        assertPixel(pixels, 25, 30, Color(191, 191, 255))
        assertPixel(pixels, 95, 30, Color(191, 191, 255))
        assertEquals(50f, page.lines.last().rect.top, .01f)
    }

    @Test
    fun `段内行内元素左右浮动使用同一盒模型且不吞掉后续正文`() {
        val result = render("<p><span class='left'>左</span><span class='right'>右</span>正文</p>",
            ".left,.right {width:50px;height:40px;background:blue} " +
                ".left {float:left} .right {float:right}")
        assertSource(result, "左右正文")
        val page = result.pages.single()
        assertEquals(listOf(0f, 270f), page.backgrounds.map { it.rect.left })
        assertTrue(page.backgrounds.all { it.rect.top == 0f })
        assertTrue(page.lines.last().rect.left >= 50f && page.lines.last().rect.right <= 270f)
    }

    @Test
    fun `左右不等高浮动的clear只清除指定侧`() {
        val result = render("<div class='left'></div><div class='right'></div>" +
            "<p class='clearLeft'>左清除</p><p class='clearBoth'>全部清除</p>",
            ".left {float:left;width:50px;height:40px;background:red} " +
                ".right {float:right;width:50px;height:80px;background:blue} " +
                ".clearLeft {clear:left} .clearBoth {clear:both}")
        assertSource(result, "左清除全部清除")
        val lines = result.pages.single().lines
        assertEquals(40f, lines[0].rect.top, .01f)
        assertTrue(lines[0].rect.right <= 270f)
        assertEquals(80f, lines[1].rect.top, .01f)
    }

    @Test
    fun `浮动百分比高取直接包含块确定高或自动盒宽度`() {
        val cases = listOf(
            "" to 128f,
            "body {height:200px}" to 128f,
            ".parent {height:200px}" to 80f,
            "html {height:100%} body {height:50%} .parent {height:100%}" to 80f,
            ".parent {height:0}" to 0f,
        )
        for ((css, expected) in cases) {
            val page = render("<div class='parent'><div class='float'></div></div>",
                ".float {float:left;width:60px;height:40%;padding:2px;background:blue} $css")
                .pages.single()
            assertEquals(expected + 4f, page.backgrounds.single().rect.height, .01f, css)
        }
        val cut = render("<div class='outer'><div><div class='float'></div></div></div>",
            ".outer {height:200px} .float {float:left;width:60px;height:40%;background:blue}")
        assertEquals(128f, cut.pages.single().backgrounds.single().rect.height, .01f)
    }

    @Test
    fun `直接body浮动的百分比高和borderBox使用正式包含块`() {
        for ((parentCss, expected) in listOf("" to 128f, "body {height:200px}" to 80f,
            "html {height:100%} body {height:50%}" to 80f)) {
            val page = render("<div class='float'></div>",
                ".float {float:left;width:60px;height:40%;box-sizing:border-box;padding:2px;" +
                    "border:2px solid black;background:blue} $parentCss").pages.single()
            assertEquals(expected, page.backgrounds.single().rect.height, .01f, parentCss)
        }
    }

    @Test
    fun `浮动百分比最小最大高在自动高父盒中不用页高`() {
        for ((constraint, expected) in listOf("min-height:25%" to 80f, "max-height:1%" to 3.2f)) {
            val page = render("<div class='float'><br/></div>",
                ".float {float:left;width:60px;$constraint;background:blue}").pages.single()
            assertEquals(expected, page.backgrounds.single().rect.height, .01f, constraint)
            assertEquals("", page.sourceText)
            assertNull(page.firstCfi)
            assertNull(page.endCfi)
        }
    }

    @Test
    fun `页底装饰浮动整体移页并保持跨页文本和CFI连续`() {
        val text = "后续绕排内容😀。".repeat(15)
        val result = render("<p class='lead'>前</p><div class='float'>浮😀</div><p>$text</p>",
            ".lead {height:70px} .float {float:right;width:70px;height:50px;background:blue;opacity:.5}",
            height = 100)
        assertTrue(result.pages.size > 2)
        assertEquals("前", result.pages.first().sourceText)
        assertTrue(result.pages.first().backgrounds.isEmpty())
        assertEquals(0f, result.pages[1].backgrounds.single().rect.top, .01f)
        assertSource(result, "前浮😀$text")
    }

    @Test
    fun `换排后的空浮动页底不足时整体移到下一页`() {
        val result = render("<p class='lead'>前</p><div class='one'></div><div class='two'></div>" +
            "<p class='clear'>后</p>",
            ".lead {height:40px} .one,.two {float:left;width:200px;height:40px} " +
                ".one {background:red} .two {background:blue} .clear {clear:both}", height = 100)
        assertSource(result, "前后")
        assertEquals(2, result.pages.size)
        assertEquals(40f, result.pages[0].backgrounds.single().rect.top, .01f)
        assertEquals(0f, result.pages[1].backgrounds.single().rect.top, .01f)
        assertEquals(40f, result.pages[1].lines.single().rect.top, .01f)
    }

    @Test
    fun `透明浮动仍占位且保留文本而不绘制`() {
        val result = render("<div class='float'>隐😀</div><p>后</p>",
            ".float {float:left;width:60px;height:50px;background:red;border:2px solid black;opacity:0}")
        assertSource(result, "隐😀后")
        val page = result.pages.single()
        assertTrue(page.lines.last().rect.left >= 64f)
        assertPixel(paint(page), 20, 30, Color.White)
    }

    @Test
    fun `多个装饰浮动构流取消后重排与正常结果一致`() {
        val body = (0..20).joinToString("") { "<div class='float'>字$it😀</div>" } + "<p class='clear'>尾</p>"
        withEpubBook(progressBookEntries(listOf(body), baseCss +
            ".float {float:left;width:70px;height:45px;background:red;opacity:.5} .clear {clear:both}")) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter)
            val expected = paginateChapter(chapter, styled, 320, 150, measurer, trimTextEdges = false)
            var checks = 0
            assertFailsWith<CancellationException> {
                paginateChapterWithCancellation(chapter, styled, 320, 150, measurer,
                    trimTextEdges = false, checkCancellation = {
                        if (++checks == 160) throw CancellationException("取消装饰浮动构流")
                    })
            }
            assertEquals(160, checks)
            val actual = paginateChapter(chapter, styled, 320, 150, measurer, trimTextEdges = false)
            assertEquals(expected.map { it.sourceText }, actual.map { it.sourceText })
            assertEquals(expected.map { it.backgrounds }, actual.map { it.backgrounds })
            assertEquals(expected.map { it.paintGroups }, actual.map { it.paintGroups })
            assertSource(Result(chapter, actual), (0..20).joinToString("") { "字$it😀" } + "尾")
        }
    }

    private data class Result(val chapter: EpubChapter, val pages: List<ReaderPage>)

    private fun render(
        body: String, css: String, height: Int = 400, contract: ChapterLayoutContract = ChapterLayoutContract.RawViewport,
    ): Result {
        var result: Result? = null
        withEpubBook(progressBookEntries(listOf(body), baseCss + css)) { book ->
            val chapter = book.loadChapter(0)
            result = Result(chapter, paginateChapterWithImageMetadata(chapter, styleChapter(chapter), 320, height, measurer,
                trimTextEdges = false, checkCancellation = {}, layoutContract = contract, imageFor = { null }))
        }
        return assertNotNull(result)
    }

    private fun assertSource(result: Result, text: String) {
        assertEquals(text, result.pages.joinToString("") { it.sourceText })
        val cfi = ChapterCfiIndex(result.chapter)
        var offset = 0
        for (page in result.pages) {
            assertEquals(offset, page.firstOffset)
            offset = page.endOffset
            if (page.sourceText.isNotEmpty()) {
                assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
                assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
            }
        }
        assertEquals(text.length, offset)
    }

    private fun paint(
        page: ReaderPage, dpr: Int = 1, draw: DrawScope.() -> Unit = { drawReaderPage(page) },
    ): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth * dpr, page.viewportHeight * dpr).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth * dpr.toFloat(), page.viewportHeight * dpr.toFloat())) {
                drawRect(Color.White)
                scale(dpr.toFloat(), pivot = Offset.Zero, block = draw)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { data ->
                    ImageIO.read(ByteArrayInputStream(data.bytes))
                }
            }
        }

    private fun assertPixel(image: BufferedImage, x: Int, y: Int, expected: Color) {
        val actual = Color(image.getRGB(x, y))
        assertTrue(abs(actual.red - expected.red) < .012f && abs(actual.green - expected.green) < .012f &&
            abs(actual.blue - expected.blue) < .012f, "像素($x,$y)：$actual，预期$expected")
    }
}
