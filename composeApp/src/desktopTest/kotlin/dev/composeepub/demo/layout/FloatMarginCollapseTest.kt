package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals

class FloatMarginCollapseTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `首个子块上外边距折叠到浮动起点且绕排按移动后的底边换行`() {
        val body = "<div class='f'>左浮动</div>" +
            "<p>浮动右侧的文字会绕排，这是一段用来观察绕排效果的较长文字，需要超过两行才能看见。</p>"
        val page = render(body, ".f{float:left;width:120px;height:60px;margin-right:10px} p{margin:6px 0}")
        val lines = page.lines
        assertEquals(6f, lines.first { it.displayText() == "左浮动" }.rect.top, .01f)
        val wrapped = lines.filter { it.displayText().startsWith("浮动右侧") }.first()
        assertEquals(6f, wrapped.rect.top, .01f)
        assertEquals(130f, wrapped.rect.left, .01f)
        assertEquals(130f, lines.first { it.displayText().startsWith("较长文字") }.rect.left, .01f)
        assertEquals(0f, lines.first { it.displayText().startsWith("能看见") }.rect.left, .01f)
    }

    @Test
    fun `祖先背景随首个子块外边距折叠下移且不吞掉清除浮动前的浮动`() {
        val body = "<div class='wrap'><div class='fl'>左</div>" +
            "<p>绕排正文需要足够长才能形成多行并观察左侧浮动旁的缩进与行距变化。</p></div>"
        val page = render(
            body,
            ".wrap{background:#eee}.fl{float:left;width:90px;height:56px;margin-right:8px}" +
                "p{margin:6px 0;line-height:28.8px;font-size:18px}",
        )
        val wrap = page.backgrounds.single { it.color != null && it.rect.height > 20f }
        assertEquals(6f, wrap.rect.top, .01f)
        val fl = page.lines.first { it.displayText() == "左" }
        assertEquals(6f, fl.rect.top, .01f)
        val bodyLine = page.lines.first { it.displayText().startsWith("绕排正文") }
        assertEquals(6f, bodyLine.rect.top, .01f)
        assertEquals(98f, bodyLine.rect.left, .01f)
    }

    @Test
    fun `声明clear的子块不把上外边距折叠给祖先`() {
        val body = "<div class='f'>浮动</div><p class='cl'>清除</p>"
        val page = render(body, ".f{float:left;width:120px;height:40px} p{margin:10px 0}.cl{clear:both}")
        assertEquals(0f, page.lines.first { it.displayText() == "浮动" }.rect.top, .01f)
    }

    private fun ReaderLine.displayText(): String =
        textLayout.layoutInput.text.text.substring(layoutStart, layoutEnd)

    private fun render(body: String, extra: String): ReaderPage {
        val css = "html,body{margin:0;padding:0;font-size:18px;line-height:28.8px}$extra"
        lateinit var page: ReaderPage
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseFontSize = 18f, baseLineHeight = null)
            page = paginateChapter(chapter, styled, 358, 600, measurer, trimTextEdges = false) { null }.single()
        }
        return page
    }
}
