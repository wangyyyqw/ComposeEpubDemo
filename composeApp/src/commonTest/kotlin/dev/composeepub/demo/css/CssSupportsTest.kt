package dev.composeepub.demo.css

import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

class CssSupportsTest {
    @Test
    fun 网格与媒体查询相互嵌套时按版心选择声明且保留级联顺序() {
        val css = """
            div { display:block; width:42px }
            @supports (display:grid) and (grid-template-columns:repeat(2,minmax(0,1fr))) {
                div { display:grid; width:100px }
                @media (min-width:480px) { div { width:150px } }
            }
            @media (min-width:300px) {
                @supports (width:clamp(6em,28%,10em)) { div { padding:clamp(8px, 4vw, 20px) } }
            }
            @supports (display:unknown) { div { display:none !important } }
            div { padding-top:1px }
        """.trimIndent()
        for ((width, expected) in listOf(320 to 100f, 600 to 150f)) {
            val style = compute(css, width)
            assertEquals(CssDisplay.Grid, style.display)
            assertEquals(expected, style.width?.value)
            assertEquals(if (width == 320) 12.8f else 20f, style.padding.left.value, .01f)
            assertEquals(1f, style.padding.top.value)
        }
    }

    @Test
    fun 条件只用可解析的声明和单个选择器且无效分支不能覆盖正文() {
        val css = """
            @supports not (display:unknown) { div { width:72px } }
            @supports ((color:unknown) or selector(div:has(> b))) and (display:block) { div { height:42px } }
        """.trimIndent()
        for (bad in listOf("(width:1px;display:grid)", "(display:grid) or (color:red) and (width:1px)",
            "(width:clamp(1px,2px))", "selector(div, p)", "selector(div:unknown)", "(text-align:cenetr)",
            "not (display:block) or (color:red)")) {
            val style = compute(css + "@supports $bad { div { width:1px; height:1px } }", 320)
            assertEquals(CssLength(72f), style.width, bad)
            assertEquals(CssLength(42f), style.height, bad)
        }
    }

    private fun compute(css: String, width: Int): CssStyle {
        val item = EpubElement("div", emptyMap(), listOf(EpubText("观测站")))
        val body = EpubElement("body", emptyMap(), listOf(item))
        val chapter = EpubChapter(0, "c.xhtml", EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet("book.css", css)))
        val root = prepareStyledChapter(chapter, 16f, null, null, { null }, null, {},
            CssViewport(IntSize(width, 480))).root
        return ((root.children.single() as StyledElement).children.single() as StyledElement).style
    }
}
