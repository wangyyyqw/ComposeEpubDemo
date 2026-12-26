package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssTextEmphasisPosition
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import java.io.ByteArrayInputStream
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 强调标记走正式章节入口、最终 TLR 和页坐标；不伪造 TLR 或 CFI。 */
class TextEmphasisLayoutTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val night = ReaderPaintPalette(Color.Black, Color(0xFFBABDB7))
    private val baseCss = "html,body,p {margin:0;padding:0} p {font-size:20px;line-height:30px;margin-top:40px}"

    @Test
    fun `横排真实半字号标记保留来源且显式颜色可在主题纸上绘制`() {
        val body = "<p>甲<span style='text-emphasis:filled circle #ff0000'>乙</span>丙</p>"
        pages(body, "").single().let { page ->
            assertEquals("甲乙丙", page.sourceText)
            val line = page.lines.single()
            val run = line.emphasisRuns.single()
            assertEquals("●", run.item.mark?.layout?.layoutInput?.text?.text)
            assertTrue(run.item.mark!!.layout.size.width > 0f)
            val before = page.lines.map { it.rect to it.baseline }
            val paint = prepareReaderPagePaint(page, night)
            assertTrue(hasRed(page, paint))
            assertTrue(redBounds(page, paint).second < line.baseline, "over 标记应在基线上方")
            assertEquals(before, page.lines.map { it.rect to it.baseline })
        }
    }

    @Test
    fun `横排under标记绘制在基线下方且不改变来源`() {
        val body = "<p>甲<span style='text-emphasis:filled circle #ff0000;text-emphasis-position:under'>乙</span>丙</p>"
        pages(body, "").single().let { page ->
            assertEquals("甲乙丙", page.sourceText)
            val line = page.lines.single()
            val paint = prepareReaderPagePaint(page, night)
            assertTrue(redBounds(page, paint).first > line.baseline, "under 标记应在基线下方")
        }
    }

    @Test
    fun 横排下方实心圆贴近基文字框且不重复计算字体留白() {
        val css = "p{line-height:130%}span{text-emphasis:filled circle red;text-emphasis-position:under}"
        val page = pages("<p>一条<span>线索</span>。</p>", css).single()
        val line = page.lines.single()
        val mark = checkNotNull(line.emphasisRuns.single().item.mark)
        val layout = mark.layout
        val emBottom = (mark.baseFontSize + mark.baseDescent - mark.baseAscent) / 2f
        val baseline = line.baseline + ceil(emBottom + layout.firstBaseline)
        val expected = redBounds(page, null) {
            drawText(layout, topLeft = Offset(40f, baseline - layout.firstBaseline))
        }
        assertTrue(expected.first > line.baseline && expected.first <= expected.second)
        assertEquals(expected, redBounds(page, null))
    }

    @Test
    fun `横排十种形状与自定义首字素均排成真实半字号标记`() {
        for ((declaration, glyph) in listOf(
            "dot" to "•", "open dot" to "◦", "circle" to "●", "open circle" to "○",
            "double-circle" to "◉", "open double-circle" to "◎",
            "triangle" to "▲", "open triangle" to "△", "sesame" to "﹅", "open sesame" to "﹆",
        )) {
            val body = "<p>甲<span style='text-emphasis:$declaration #ff0000'>乙</span>丙</p>"
            val page = pages(body, "").single()
            val run = page.lines.single().emphasisRuns.single()
            assertEquals(glyph, run.item.mark?.layout?.layoutInput?.text?.text, declaration)
            val markSize = run.item.mark!!.layout.layoutInput.style.fontSize.value
            assertTrue(abs(markSize - 10f) < .01f, "$declaration 标记字号应为主文字一半，实际 $markSize")
            assertTrue(hasRed(page, prepareReaderPagePaint(page, night)), declaration)
        }
        for (expected in listOf("😀", "🇨🇳", "e\u0301")) {
            val custom = pages("<p>甲<span class='e'>乙</span>丙</p>", ".e {text-emphasis:'${expected}X' #ff0000}")
                .single().lines.single().emphasisRuns.single()
            assertEquals(expected, custom.item.mark?.layout?.layoutInput?.text?.text)
        }
    }

    @Test
    fun `横排currentcolor强调随夜间主题重着色并重测标记`() {
        val body = "<p>甲<span style='text-emphasis:filled circle'>乙</span>丙</p>"
        pages(body, "").single().let { page ->
            val mark = page.lines.single().emphasisRuns.single().item.mark!!
            val repainted = prepareReaderPagePaint(page, night).layoutFor(mark.layout)
            assertNotSame(mark.layout, repainted)
            val repaintedColor = repainted.layoutInput.text.spanStyles.last().item.color
            assertTrue(repaintedColor != Color(0xFF24211E))
            assertTrue(repaintedColor.luminance() > .5f)
        }
    }

    @Test
    fun `横排隐藏文字保留强调区间但不绘制标记`() {
        val body = "<p>甲<span style='visibility:hidden;text-emphasis:filled circle #ff0000'>乙</span>丙</p>"
        val page = pages(body, "").single()
        assertEquals("甲乙丙", page.sourceText)
        assertTrue(page.lines.single().emphasisRuns.single().item.visible.not())
        assertTrue(!hasRed(page, prepareReaderPagePaint(page, night)))
    }

    @Test
    fun 横排行内继承与取消跨行保留各自颜色和位置() {
        val css = "p{width:84px;text-emphasis:circle red}.alternate{text-emphasis-color:blue;text-emphasis-position:under}"
        val body = "<p>前<span style='text-emphasis:none'>取消</span><span class='alternate'>加重</span>后续文字</p>"
        val page = pages(body, css).single()
        assertEquals("前取消加重后续文字", page.sourceText)
        assertTrue(page.lines.size > 1)
        val runs = page.lines.flatMap { line -> line.emphasisRuns.map { range ->
            line.textLayout.layoutInput.text.text.substring(range.start, range.end) to range.item
        } }
        assertEquals("前后续文字", runs.filter { it.second.color == 0xFFFF0000u }.joinToString("") { it.first })
        val blue = runs.filter { it.second.color == 0xFF0000FFu }
        assertEquals("加重", blue.joinToString("") { it.first })
        assertTrue(blue.all { it.second.position.isUnder })
    }

    @Test
    fun `竖排左右侧别与合字数字保留每格一枚真实标记`() {
        for (mode in listOf("vertical-rl", "vertical-lr")) for ((value, expected) in listOf(
            "over right" to CssTextEmphasisPosition.Over,
            "under right" to CssTextEmphasisPosition.Under,
            "over left" to CssTextEmphasisPosition.OverLeft,
            "under left" to CssTextEmphasisPosition.UnderLeft,
        )) {
            val css = "$baseCss .v {writing-mode:$mode;text-emphasis:filled circle #ff0000;" +
                "text-emphasis-position:$value} .combine {text-combine-upright:digits}"
            val body = "<p class='v'>甲<span class='combine'>1234</span>乙</p>"
            val page = pages(body, css).single()
            page.lines.single().verticalGlyphs.let { glyphs ->
                assertEquals(listOf("甲", "1234", "乙"), glyphs.map { it.layout.layoutInput.text.text })
                assertEquals(listOf(expected, expected, expected), glyphs.map { it.emphasis?.position })
                assertTrue(glyphs.all { it.emphasis?.mark?.layout?.layoutInput?.text?.text == "●" })
            }
            assertTrue(hasRed(page, prepareReaderPagePaint(page, night)))
        }
    }

    @Test
    fun `竖排currentcolor着重号在无主题重绘时仍跟随文字色`() {
        val css = "$baseCss .v {writing-mode:vertical-rl;color:#ff0000;text-emphasis:filled circle}"
        val page = pages("<p class='v'>甲乙</p>", css).single()
        assertTrue(page.lines.single().verticalGlyphs.all { it.emphasis?.color == null })
        val (top, bottom) = redBounds(page, null) { glyphs ->
            for (glyph in glyphs) drawReaderVerticalEmphasis(glyph, null)
        }
        assertTrue(top != Int.MAX_VALUE && bottom >= top)
    }

    @Test
    fun `竖排空心芝麻保留真实字形轮廓且不与实心和颜色串用`() {
        for (side in listOf("left", "right")) {
            val body = "<p class='v'>甲</p>"
            val css = ".v{writing-mode:vertical-rl;text-emphasis:open sesame #cc0000;text-emphasis-position:over $side}"
            val page = pages(body, css).single()
            val glyph = page.lines.single().verticalGlyphs.single()
            val layout = checkNotNull(glyph.emphasis?.mark).layout
            assertEquals("﹆", layout.layoutInput.text.text)
            val actual = raster(page, null) { drawReaderVerticalEmphasis(glyph, null) }
            val center = if (side == "left") glyph.rect.left + layout.size.width / 2f + 1f else {
                glyph.rect.right - layout.size.width / 2f - 1f
            }
            val expected = raster(page, null) {
                drawText(layout, topLeft = Offset(center - layout.size.width / 2f,
                    glyph.rect.center.y - layout.size.height / 2f))
            }
            fun pixels(image: BufferedImage) = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
            val observed = pixels(actual)
            assertTrue(observed.any { pixel -> (pixel ushr 16 and 255) > (pixel and 255) })
            assertContentEquals(pixels(expected), observed)
            val filled = pages(body, css.replace("open sesame #cc0000", "filled sesame #0066cc")).single()
            val filledImage = raster(filled, null) { glyphs -> drawReaderVerticalEmphasis(glyphs.single(), null) }
            val filledInk = pixels(filledImage)
            assertTrue(filledInk.any { pixel -> (pixel and 255) > (pixel ushr 16 and 255) })
            assertTrue(filledInk.none { pixel -> (pixel ushr 16 and 255) > (pixel and 255) })
        }
    }

    @Test
    fun 竖排标点豁免继承取消和隐藏遵守同一着重号筛选() {
        val body = "<p class='v'>甲 ，<span style='visibility:hidden'>乙</span>" +
            "<span style='text-emphasis:none'>丙</span>#%@<br/>丁。</p>"
        val css = ".v{writing-mode:vertical-rl;text-emphasis:circle red}"
        val page = pages(body, css).single()
        val unmarked = pages(body, css + ".v{text-emphasis:none}").single()
        assertEquals(unmarked.sourceText, page.sourceText)
        assertEquals(unmarked.lines.map { it.rect to (it.firstCfi to it.endCfi) }, page.lines.map { it.rect to (it.firstCfi to it.endCfi) })
        val glyphs = page.lines.flatMap { it.verticalGlyphs }.associateBy { it.layout.layoutInput.text.text }
        for (text in listOf(" ", "，", "。", "丙")) assertNull(glyphs.getValue(text).emphasis, text)
        for (text in listOf("甲", "#", "%", "@", "丁")) assertTrue(glyphs.getValue(text).emphasis?.visible == true, text)
        val hidden = glyphs.getValue("乙")
        assertEquals(false, hidden.emphasis?.visible)
        assertEquals(Int.MIN_VALUE, redBounds(page, null) { drawReaderVerticalEmphasis(hidden, null) }.second)
        assertTrue(hasRed(page, prepareReaderPagePaint(page, night)))
    }

    @Test
    fun 竖排几何着重号与标记字体使用同一墨水主题颜色() {
        val body = "<p class='v'>甲<span style='text-emphasis-color:red'>乙</span></p>"
        val page = pages(body, ".v{writing-mode:vertical-rl;color:red;text-emphasis:circle}").single()
        val ink = prepareReaderPagePaint(page, night.copy(inkMode = true))
        for (glyph in page.lines.single().verticalGlyphs) {
            val mark = checkNotNull(glyph.emphasis?.mark).layout
            assertEquals(Color.White, ink.layoutFor(mark).layoutInput.text.spanStyles.last().item.color)
            val raw = redBounds(page, null) { drawReaderVerticalEmphasis(glyph, null) }
            assertTrue(raw.first <= raw.second)
            assertEquals(Int.MIN_VALUE, redBounds(page, ink) { drawReaderVerticalEmphasis(glyph, ink) }.second)
        }
    }

    @Test
    fun `横排under只给段落末尾增加一个基文字号十二分之一行高`() {
        fun secondLineTop(position: String): Float {
            val css = "$baseCss p {text-emphasis:filled circle;text-emphasis-position:$position}"
            val body = "<p>甲乙</p><p>丙</p>"
            return pages(body, css).single().lines[1].rect.top
        }
        val diff = secondLineTop("under") - secondLineTop("over")
        assertTrue(abs(diff - 2.4f) < .05f, "under 只应增加 20px 基文字号的 0.12em，实际 $diff")
    }

    @Test
    fun `页首与续页的上方标记完整保留且内部行距不变`() {
        val source = "甲乙丙丁".repeat(12)
        val css = "p{margin:0;width:80px;line-height:30px;text-emphasis:filled dot red}"
        val paginated = pages("<p>$source</p>", css, height = 68, trim = true)
        assertTrue(paginated.size > 1)
        assertEquals(source, paginated.joinToString("") { it.sourceText })
        for (page in paginated) {
            val line = page.lines.first()
            val (top, bottom) = redBounds(page, null)
            assertTrue(top < line.rect.top + 5f && top <= bottom, "页首标记应保留在基文上方")
            assertTrue(top < line.baseline - 15f)
            page.lines.getOrNull(1)?.let { assertEquals(30f, it.baseline - line.baseline, .05f) }
        }
        val scroll = ScrollChapterLayout.fromPages(paginated.first().spineIndex, paginated)
        assertEquals(paginated.map { redBounds(it, null) }, scroll.segments.map { redBounds(it.content, null) })
        val short = pages("<p>甲</p>", css, height = 5, trim = true)
        assertEquals("甲", short.joinToString("") { it.sourceText })
        assertTrue(short.all { it.sourceText.isNotEmpty() })
    }

    @Test
    fun `接近页尾的下方标记完整保留且不重复占位`() {
        val body = "<p>正文</p><p class='under'>下标</p>"
        val css = "p{margin:0;line-height:30px}.under{line-height:18px;text-emphasis:circle red;" +
            "text-emphasis-position:under}"
        val roomy = pages(body, css, trim = true).single()
        val tight = pages(body, css, height = 50, trim = true)
        assertTrue(tight.all { it.sourceText.isNotEmpty() })
        assertEquals(roomy.sourceText, tight.joinToString("") { it.sourceText })
        fun pixelHeight(page: ReaderPage): Int {
            val (top, bottom) = redBounds(page, null)
            assertTrue(top <= bottom && top > page.lines.last().baseline)
            return bottom - top + 1
        }
        assertEquals(pixelHeight(roomy), pixelHeight(tight.last()))
    }

    private fun pages(body: String, css: String, height: Int = 240, trim: Boolean = false): List<ReaderPage> {
        var result = emptyList<ReaderPage>()
        withEpubBook(progressBookEntries(listOf(body), baseCss + css)) { book ->
            val chapter = book.loadChapter(0)
            result = paginateChapter(chapter, styleChapter(chapter), 240, height, measurer, trimTextEdges = trim)
        }
        return result
    }

    private fun hasRed(page: ReaderPage, paint: ReaderPagePaint): Boolean {
        val (top, bottom) = redBounds(page, paint)
        return top != Int.MAX_VALUE && bottom >= top
    }

    private fun redBounds(page: ReaderPage, paint: ReaderPagePaint?): Pair<Int, Int> =
        redBounds(page, paint) { drawReaderPage(page, paint) }

    private fun redBounds(
        page: ReaderPage,
        paint: ReaderPagePaint?,
        draw: androidx.compose.ui.graphics.drawscope.DrawScope.(List<ReaderVerticalGlyph>) -> Unit,
    ): Pair<Int, Int> {
        val image = raster(page, paint, draw)
        var top = Int.MAX_VALUE
        var bottom = Int.MIN_VALUE
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val rgb = image.getRGB(x, y)
            val red = (rgb shr 16) and 0xFF
            val green = (rgb shr 8) and 0xFF
            val blue = rgb and 0xFF
            if (red > 100 && red - maxOf(green, blue) > 30) {
                top = minOf(top, y)
                bottom = maxOf(bottom, y)
            }
        }
        return top to bottom
    }

    private fun raster(
        page: ReaderPage,
        paint: ReaderPagePaint?,
        draw: androidx.compose.ui.graphics.drawscope.DrawScope.(List<ReaderVerticalGlyph>) -> Unit,
    ): BufferedImage = Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
        CanvasDrawScope().draw(
            cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
            Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat()),
        ) {
            drawRect(paint?.palette?.background ?: Color.White)
            draw(page.lines.flatMap { it.verticalGlyphs })
        }
        surface.makeImageSnapshot().use { snapshot ->
            ImageIO.read(ByteArrayInputStream(checkNotNull(snapshot.encodeToData(EncodedImageFormat.PNG)).bytes))
        }
    }
}
