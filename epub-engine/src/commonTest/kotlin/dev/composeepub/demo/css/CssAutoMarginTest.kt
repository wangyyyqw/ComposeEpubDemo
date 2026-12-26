package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import kotlin.test.Test
import kotlin.test.assertEquals

class CssAutoMarginTest {
    @Test
    fun 单侧自动边距扣除另一侧负边距后再判断剩余空间() {
        val chapter = EpubChapter(0, "a.xhtml", EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), listOf(
                box("margin-left:auto; margin-right:-40px"),
                box("margin-left:-40px; margin-right:auto"),
                box("margin-left:auto; margin-right:-20px"),
                box("margin:0 auto"),
            )),
        )), emptyList())
        val body = styleChapter(chapter).children.single() as StyledElement
        val margins = body.children.filterIsInstance<StyledElement>().map { node ->
            val width = node.style.resolveBoxWidth(100f)
            assertEquals(130f, width)
            val result = node.style.resolveBlockMargins(100f, width, replaced = false)
            result.left.value to result.right.value
        }
        assertEquals(listOf(10f to -40f, -40f to 10f, 0f to -20f, 0f to 0f), margins)
    }

    private fun box(style: String) = EpubElement("div", mapOf("style" to "width:130px; $style"), emptyList())
}
