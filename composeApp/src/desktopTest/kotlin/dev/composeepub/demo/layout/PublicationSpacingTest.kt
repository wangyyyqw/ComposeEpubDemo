package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PublicationSpacingTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 正式分页回收页边行距但保留章首标题和局部上边距() {
        val css = "body{line-height:2}h1{font-size:1.5em;margin:12px 0 0}p{margin:.4em 0}.intro{margin-top:15px}"
        val body = "<h1>标题</h1><p>正文</p><p>结尾</p>"
        val trimmed = pages(body, css).single().lines
        val full = pages(body, css, trim = false).single().lines
        assertEquals(12f, trimmed.first().rect.top, .01f)
        assertEquals(43.2f, full.first().rect.height, .01f)
        assertTrue(trimmed.first().rect.height < full.first().rect.height)
        assertEquals(28.8f, trimmed[1].rect.height, .01f)
        assertEquals(6.4f, trimmed[1].rect.top - trimmed.first().rect.bottom, .01f)
        assertTrue(trimmed.last().rect.height < full.last().rect.height)
        assertEquals(0f, pages("<p>正文</p>", css).single().lines.first().rect.top)
        assertEquals(15f, pages("<p class='intro'>题记</p>", css).single().lines.first().rect.top)
    }

    @Test
    fun 连续矢量插图分别带上自己的图注且保留图片原文锚点() {
        val body = "<figure><img src='a.svg'/><figcaption>图一</figcaption></figure>" +
            "<figure><img src='b.svg'/><figcaption>图二</figcaption></figure>"
        val css = "figure{margin:0;text-align:center}img{width:100px;height:80px}figcaption{line-height:24px}"
        val result = pages(body, css)
        assertEquals(2, result.size)
        assertEquals(listOf("图一", "图二"), result.map { it.sourceText })
        assertEquals(listOf(0, 2), result.map { it.images.single().anchorOffset })
        for (page in result) {
            assertEquals(0f, page.images.single().rect.top)
            assertEquals(page.images.single().rect.bottom, page.lines.single().rect.top, .01f)
        }
        assertEquals("图一图二", pages(body, css, height = 240).single().sourceText)
        for (rule in listOf("figcaption{text-align:left}", "figure+figure{break-before:page}", "figure{break-inside:avoid}")) {
            assertEquals("图一", pages(body, css + rule).first().sourceText, rule)
        }
    }

    @Test
    fun 列表首尾项与列表边距相加后再和相邻块折叠() {
        val body = "<p>首</p><ul><li>甲</li><li>乙</li></ul><ol><li>丙</li><li>丁</li></ol><p>末</p>"
        val css = "ol,ul{margin:12px 0 18px 30px;padding:0}li{margin:5px 0 7px}"
        fun gaps(extra: String) = pages(body, css + extra, height = 500).single().lines.zipWithNext { a, b ->
            kotlin.math.round(b.rect.top - a.rect.bottom).toInt()
        }
        assertEquals(listOf(17, 7, 25, 7, 25), gaps(""))
        assertEquals(listOf(11, 4, 25, 4, 25), gaps("li{margin-top:-3px}p{margin:14px 0 11px}"))
        assertEquals(listOf(20, 7, 31, 7, 31), gaps("ol,ul{padding:3px 0 6px}"))
    }

    @Test
    fun 带底色渐变或侧边框的列表把上下内距留在盒内() {
        val html = "<p>首</p><ol><li>甲</li><li>乙</li></ol><p>末</p>"
        for (decoration in listOf("background:#fceeca", "background:linear-gradient(red,blue)", "border-left:4px solid red")) {
            val css = "p{margin-bottom:12px}ol{margin:0 0 7px;padding:6px 0 9px 50px;$decoration}li{margin:0}"
            val page = pages(html, css, height = 240, trim = false).single()
            val (first, a, b, last) = page.lines
            val box = page.borders.singleOrNull()?.rect ?: page.backgrounds.single().rect
            assertEquals(12f, box.top - first.rect.bottom, .01f, decoration)
            assertEquals(6f, a.rect.top - box.top, .01f, decoration)
            assertEquals(9f, box.bottom - b.rect.bottom, .01f, decoration)
            assertEquals(7f, last.rect.top - box.bottom, .01f, decoration)
            assertEquals("首甲乙末", page.sourceText)
        }
    }

    @Test
    fun 浮图章节的短图注保留在插图下方且后段独立换页() {
        val body = "<p><img class='thumb' src='a.svg'/>甲</p>" +
            "<figure><img src='b.svg'/><figcaption>图注</figcaption></figure><p>乙</p>"
        val css = "figure{text-align:center}img{width:100px;height:80px}" +
            ".thumb{float:left;width:20px;height:12px}figcaption{line-height:24px;margin-top:6px}"
        val result = pages(body, css, height = 150)
        assertEquals(listOf("\uFFFC甲图注", "乙"), result.map { it.sourceText })
        assertEquals(6f, result.first().lines.last().rect.top - result.first().images.last().rect.bottom, .01f)
        assertEquals(2, result.first().images.size)
        assertEquals(1, pages(body, css, height = 200).size)
    }

    @Test
    fun 页底只有图能放下时图注一起移页且超高图组恢复自然分页() {
        val body = "<p>前</p><figure><img src='a.svg'/><figcaption>船名<br/>停靠地</figcaption></figure><p>后</p>"
        val css = "p{line-height:32px}figure{padding:4px}img{display:block;width:100px;height:80px}" +
            "figcaption{line-height:24px;margin-top:6px}"
        val kept = pages(body, css, height = 155, trim = false)
        assertTrue(kept.first().images.isEmpty())
        assertEquals("前", kept.first().sourceText)
        assertEquals("船名\n停靠地", kept[1].sourceText)
        assertEquals(6f, kept[1].lines.first().rect.top - kept[1].images.single().rect.bottom, .01f)
        for (result in listOf(pages(body, css, height = 120, trim = false),
            pages(body, css + "figcaption{break-before:page}", height = 155, trim = false))) {
            assertEquals(1, result.first().images.size)
            assertEquals("前船名\n停靠地后", result.joinToString("") { it.sourceText })
            assertTrue(result.all { it.images.isNotEmpty() || it.lines.isNotEmpty() })
        }
    }

    private fun pages(body: String, css: String, height: Int = 160, trim: Boolean = true): List<ReaderPage> {
        val reset = "html,body,p,figure,figcaption{margin:0;padding:0}"
        val entries = progressBookEntries(listOf(body), reset + css) + mapOf(
            "OPS/a.svg" to "<svg xmlns='http://www.w3.org/2000/svg' width='100' height='80'/>".encodeToByteArray(),
            "OPS/b.svg" to "<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 100 80'/>".encodeToByteArray(),
        )
        lateinit var result: List<ReaderPage>
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, CssReaderStyle(fontSize = 18f), baseFontSize = 16f, baseLineHeight = null)
            result = paginateChapterWithImageMetadata(chapter, styled, 240, height, measurer,
                trimTextEdges = trim, checkCancellation = {}, imageMetadataFor = { book.probeImageResource(it) },
                layoutContract = ChapterLayoutContract.FrozenPublication)
        }
        return result
    }
}
