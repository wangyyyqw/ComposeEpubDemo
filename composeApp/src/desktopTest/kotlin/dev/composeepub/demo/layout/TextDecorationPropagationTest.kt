package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 正式 EPUB 入口验证祖先装饰的绘制传播；不改变子元素的 CSS 非继承计算值。 */
class TextDecorationPropagationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val both = TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
    private val baseCss = "html,body,div,p { margin:0;padding:0 } p { font-size:20px;line-height:30px } "

    @Test
    fun `行内专名下边框随文字断行且不覆盖前后正文和透明波浪线占位`() {
        val name = "鐵琴銅劍樓南宋建安虞氏刊本"
        val body = "<p>前<span class='name'>$name</span>后<span class='wave'>四部叢刊</span></p>"
        val css = ".name {border-bottom:1px solid #000} .wave {border-bottom:2px solid transparent}"
        fixture(body, css) { _, pages ->
            val page = pages.single()
            assertEquals("前${name}后四部叢刊", page.sourceText)
            val borders = page.borders.sortedBy { it.rect.top }
            assertEquals(2, borders.size)
            assertTrue(borders.all { it.sides.bottom.effectiveWidth == 1f && it.sides.bottom.color == 0xff000000u })
            assertTrue(borders.first().rect.left > page.lines.first().rect.left)
            assertTrue(borders.last().rect.right < page.lines.last().rect.right)
        }
    }

    @Test
    fun `竖排合并字形保留跨块祖先装饰且none不撤销也不泄漏到兄弟`() {
        for (mode in listOf("vertical-rl", "vertical-lr")) {
            val body = "<div class='ancestor'><p class='v lead'>甲<span id='combine'>1234</span>" +
                "<span id='none' style='text-decoration:none'>乙</span></p><p class='v'>丙</p></div><p class='v'>末</p>"
            val css = ".ancestor { text-decoration:underline } .lead { text-decoration:line-through } " +
                ".v { writing-mode:$mode } #combine { text-combine-upright:digits }"
            fixture(body, css) { styled, pages ->
                assertTrue(styled.withId("combine").style.textDecorationLines.isEmpty())
                assertTrue(styled.withId("none").style.textDecorationLines.isEmpty())
                val glyphs = pages.flatMap { it.lines }.flatMap { it.verticalGlyphs }
                assertEquals(listOf("甲", "1234", "乙", "丙", "末"), glyphs.map { it.layout.layoutInput.text.text })
                assertTrue(glyphs[1].combined)
                assertEquals(listOf(both, both, both, TextDecoration.Underline, null), glyphs.map { it.decoration })
                assertEquals("甲1234乙丙末", pages.joinToString("") { it.sourceText })
            }
        }
    }

    @Test
    fun `水平真实布局累计嵌套装饰并在普通兄弟和行内块边界恢复`() {
        val body = "<p>甲<span style='text-decoration:underline'>乙<span id='none' style='text-decoration:none'>丙</span>" +
            "<s>丁</s><span style='display:inline-block'>庚</span>戊</span>己</p><p>末</p>"
        fixture(body) { styled, pages ->
            assertTrue(styled.withId("none").style.textDecorationLines.isEmpty())
            // 原子盒内部独立排版；按原文来源读取全部真实行，宿主对象占位不属于正文。
            val rendered = pages.flatMap { it.lines + it.tableLines }.flatMap { line ->
                val text = line.textLayout.layoutInput.text
                line.sourceRuns.flatMap { run ->
                    (run.layoutStart until run.layoutEnd).map { offset ->
                        (run.firstOffset + offset - run.layoutStart) to (text[offset].toString() to
                            text.spanStyles.single { offset >= it.start && offset < it.end }.item.textDecoration)
                    }
                }
            }.sortedBy { it.first }.map { it.second }
            assertEquals(listOf("甲", "乙", "丙", "丁", "庚", "戊", "己", "末"), rendered.map { it.first })
            assertEquals(listOf(null, TextDecoration.Underline, TextDecoration.Underline, both, null,
                TextDecoration.Underline, null, null), rendered.map { it.second })
            assertEquals("甲乙丙丁庚戊己末", pages.joinToString("") { it.sourceText })
        }
    }

    private fun fixture(body: String, css: String = "", check: (StyledElement, List<ReaderPage>) -> Unit) {
        withEpubBook(progressBookEntries(listOf(body), baseCss + css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter)
            check(styled, paginateChapter(chapter, styled, 240, 240, measurer, trimTextEdges = false))
        }
    }

    private fun StyledElement.withId(id: String): StyledElement =
        findId(id) ?: error("缺少测试元素：$id")

    private fun StyledElement.findId(id: String): StyledElement? =
        if (attributes["id"] == id) this else children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.findId(id) }
}
