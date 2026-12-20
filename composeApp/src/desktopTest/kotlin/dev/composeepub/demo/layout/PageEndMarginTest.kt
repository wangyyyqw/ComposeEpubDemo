package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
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
