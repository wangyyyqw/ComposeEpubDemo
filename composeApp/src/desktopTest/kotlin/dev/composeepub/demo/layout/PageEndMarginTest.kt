package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PageEndMarginTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val intro = "<div><p>甲</p><p>乙</p></div>"
    private val frame = "div{border:1px solid transparent}p{margin-bottom:10px}"

    @Test
    fun 单页最小高度补白不挤走信息框末行且圆角虚线沿轮廓绘制() {
        val css = "body{min-height:160px}div{margin:18px 0;padding:6px;border:1px dashed black;border-radius:10px}"
        val page = pages("<div><p>制作信息</p><p>进行阅<br/>读。</p></div>", css, 160).single()
        assertTrue(page.sourceText.endsWith("读。"))
        val frame = page.borders.single()
        assertTrue(frame.ends)
        assertEquals(page.lines.last().rect.bottom + 7f, frame.rect.bottom, .1f)
        val image = ImageBitmap(100, 160)
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, Canvas(image), Size(100f, 160f)) {
            drawReaderPage(page)
        }
        val pixels = image.toPixelMap()
        val top = frame.rect.top.toInt()
        assertEquals(0f, pixels[0, top].alpha)
        assertTrue((1..5).any { x -> (1..5).any { y -> pixels[x, top + y].alpha > 0f } })
        val edge = (12..87).map { pixels[it, top].alpha }
        assertTrue(edge.any { it > 0f } && edge.any { it == 0f })
    }

    @Test
    fun `末段正外边距只占页内余量且透明底框不另起背景页`() {
        val css = "body{background:url(bg.png) center / cover no-repeat}" + frame
        for (height in listOf(52, 56, 62, 70)) {
            val page = pages(intro, css, height).single()
            assertEquals("甲乙", page.sourceText)
            assertNotNull(page.authorPageBackgroundImage)
            assertTrue(page.borders.single().ends)
            assertEquals(minOf(62f, height.toFloat()), page.borders.single().rect.bottom)
        }
    }

    @Test
    fun `只含内边距的容器保留页内段距和负外边距`() {
        val css = "div{padding-bottom:4px}p{margin-bottom:10px}"
        assertEquals(56f, pages(intro, css, 56).single().flowExtent)
        assertEquals(64f, pages(intro, css, 80).single().flowExtent)
        assertEquals(49f, pages(intro, css + "p:last-child{margin-bottom:-5px}", 56).single().flowExtent)
    }

    @Test
    fun `嵌套框和下内边距优先于末段外边距且放不下的正文仍换页`() {
        val body = "<div>$intro</div>"
        val css = "div{border:1px solid red;padding-bottom:2px}p{margin-bottom:10px}"
        val page = pages(body, css, 60).single()
        assertEquals(listOf(57f, 60f), page.borders.map { it.rect.bottom }.sorted())
        assertEquals(listOf("甲", "乙"), pages(body, css, 56).map { it.sourceText })
    }

    @Test
    fun `卷首图后的根元素百分比高度和内边距不单独生成尾页`() {
        val body = """<h1 style="display:none">第一卷</h1>
            <div style="margin:20% auto 8px"><img src="pic.png" width="100%"/></div>"""
        val css = "html,body{height:95%;padding:10px}body{padding:0;margin:0 1%;background:white}"
        val result = pages(body, css, 200)
        assertEquals(1, result.size, result.map { it.flowExtent }.toString())
        assertEquals(1, result.single().images.size)
        assertEquals(200f, result.single().flowExtent)
    }

    @Test
    fun `根元素补白不能把说明框的末行挤到下一页`() {
        val body = """<div><p>制作说明</p><p>第一行<br/>第二行<br/>末行</p></div>"""
        val css = "html,body{height:95%;padding:10px}body{padding:0;margin:0 1%}" +
            "div{margin:20% auto 2px;padding:4px;border:2px solid red;border-radius:5px}"
        val page = pages(body, css, 200).single()
        assertTrue(page.sourceText.endsWith("末行"))
        val frame = page.borders.single()
        assertTrue(frame.ends)
        assertEquals(page.lines.last().rect.bottom + 6f, frame.rect.bottom, .1f)
    }

    @Test
    fun `显式空白页和纯图片页不随末段外边距消失`() {
        val body = intro + "<div class='blank'></div><img src='pic.png'/>"
        val css = frame + ".blank{border:0;height:56px;break-before:page;break-after:page}img{display:block}"
        val pages = pages(body, css, 56)
        assertEquals(3, pages.size)
        assertEquals("甲乙", pages.first().sourceText)
        assertEquals(56f, pages[1].flowExtent)
        assertTrue(pages[1].lines.isEmpty() && pages[1].images.isEmpty())
        assertEquals(1, pages.last().images.size)
    }

    @Test
    fun 仅含换行的定高块整块占位且背景不产生空白续页() {
        val css = "body{background:url(bg.png) no-repeat center/cover}div{width:600px;height:800px;margin:auto}"
        val page = pages("<div><br/></div>", css, 713).single()
        assertNotNull(page.authorPageBackgroundImage)
        assertEquals(800f, page.flowExtent, .01f)
        assertEquals("", page.sourceText)
        assertTrue(page.lines.single().hardBreak)
        assertEquals(1, page.lines.single().sourceMarkers.size)
    }

    @Test
    fun 多个换行随定高块整体换页且前后正文与空行来源完整() {
        val css = "section{height:120px;padding:2px;border:1px solid}"
        val result = pages("<p>甲</p><section><br/><span><br/></span></section><p>乙</p>", css, 100)
        assertEquals(listOf("甲", "", "乙"), result.map { it.sourceText })
        val blank = result[1]
        assertEquals(126f, blank.flowExtent, .01f)
        assertEquals(2, blank.lines.size)
        assertTrue(blank.lines.all { it.hardBreak && it.sourceMarkers.size == 1 })
        assertTrue(blank.borders.single().ends)
    }

    @Test
    fun 仅换行的短框按原高占位且真实长文仍可跨页() {
        val css = "div{height:40px}"
        val short = pages("<div><br/></div><p>甲</p>", css, 80).single()
        assertEquals(40f, short.lines.last().rect.top, .01f)
        val text = pages("<div>甲<br/>乙<br/>丙<br/>丁</div>", "div{height:80px}", 40)
        assertEquals(2, text.size)
        assertEquals("甲乙丙丁", text.joinToString("") { it.sourceText }.replace("\n", ""))
    }

    @Test
    fun 自动高度中间盒切断百分比基准且末行和边框一起收尾() {
        val body = "<section><div>" + "甲乙丙丁".map { "<p>$it</p>" }.joinToString("") + "</div></section>"
        val css = "html,body{height:100%}div{border:1px solid;padding:3px;background:rgba(255,255,255,.8)}"
        for (size in listOf("height:300%", "height:calc(50% + 150px)", "min-height:200%", "max-height:10%")) {
            val result = pages(body, "$css div{$size}", 70)
            assertEquals(listOf("甲乙丙", "丁"), result.map { it.sourceText }, size)
            val last = result.last()
            assertTrue(last.borders.single().ends)
            assertEquals(last.lines.last().rect.bottom + 4f, last.borders.single().rect.bottom, .1f)
        }
    }

    @Test
    fun 隐藏和滚动容器分开折叠内外段距而单纯裁剪保持贯通() {
        val body = "<p>甲</p><section><p>乙</p></section><p>丙</p>"
        for (mode in listOf("visible", "clip", "visible clip", "hidden", "auto", "scroll", "visible scroll")) {
            val css = "p{margin:14px 0 16px}section{margin:22px 0 24px;overflow:$mode}section p{margin:8px 0}"
            val page = pages(body, css, 200).single()
            val (a, b, c) = page.lines
            val inside = if (mode in listOf("visible", "clip", "visible clip")) 0f else 8f
            assertEquals(22f + inside, b.rect.top - a.rect.bottom, .01f, mode)
            assertEquals(24f + inside, c.rect.top - b.rect.bottom, .01f, mode)
        }
    }

    @Test
    fun 裁剪容器末段外距不挤走正文且仅占剩余空间() {
        val css = "div{overflow:hidden}p:last-child{margin-bottom:12px}"
        for (height in listOf(40, 45, 52, 60)) {
            val page = pages(intro, css, height).single()
            assertEquals("甲乙", page.sourceText)
            assertEquals(minOf(52f, height.toFloat()), page.paintGroups.single().borderBox.bottom)
        }
    }

    @Test
    fun 百分比沿确定高度链求值且百分比内距仍基于宽度() {
        val body = "<section><div><p>甲</p></div></section>"
        val css = "html,body{height:100%}section{height:80%}div{height:50%;padding:5%;border:1px solid}"
        assertEquals(92f, pages(body, css, 200).single().borders.single().rect.height, .1f)
        val auto = pages(body, css + "section{height:auto}", 200).single()
        assertEquals(32f, auto.borders.single().rect.height, .1f)
    }

    private fun pages(body: String, css: String, height: Int): List<ReaderPage> {
        val reset = "html,body,div,p{margin:0;padding:0}body{font-size:16px;line-height:20px}"
        lateinit var result: List<ReaderPage>
        withEpubBook(progressBookEntries(listOf(body), reset + css)) { book ->
            val chapter = book.loadChapter(0)
            result = paginateChapterWithImageMetadata(chapter, styleChapter(chapter), 100, height, measurer,
                trimTextEdges = false, checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication,
                imageFor = { ImageBitmap(16, 16) })
        }
        return result
    }
}
