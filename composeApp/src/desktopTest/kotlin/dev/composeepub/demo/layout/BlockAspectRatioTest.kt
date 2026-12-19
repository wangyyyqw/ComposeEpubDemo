package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

class BlockAspectRatioTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 普通块按比例补足自动尺寸并遵守边框盒和上下限() {
        val border = "padding:4px;border:2px solid;box-sizing:border-box"
        for ((css, size) in listOf(
            "height:40px" to Size(80f, 40f),
            "width:120px" to Size(120f, 60f),
            "width:120px;height:42px" to Size(120f, 42f),
            "" to Size(300f, 150f),
            "width:120px;$border" to Size(120f, 60f),
            "height:40px;$border" to Size(80f, 40f),
            "width:120px;min-height:70px" to Size(120f, 70f),
            "height:40px;max-width:60px" to Size(60f, 40f),
            "max-width:150px" to Size(150f, 75f),
        )) assertEquals(size, layout(css), css)
    }

    @Test
    fun 自动最小高度允许内容撑开且显式约束优先() {
        for ((css, height) in listOf(
            "" to 100f, "min-height:0" to 60f, "max-height:36px" to 36f,
            "overflow:hidden" to 60f, "min-height:70px" to 70f,
        )) assertEquals(Size(120f, height), layout("width:120px;$css", "100px"), css)
    }

    @Test
    fun 比例高度为子块计算百分比提供基准() {
        val page = page("width:120px", "calc(50% - 5px)")
        assertEquals(Size(120f, 25f), page.backgrounds.single { it.color == Color.Blue }.rect.size)
        assertEquals("正文", page.sourceText)
        assertEquals(60f, page.backgrounds.single { it.color == Color.Red }.rect.bottom)
    }

    private fun layout(css: String, childHeight: String? = null): Size =
        page(css, childHeight).backgrounds.single { it.color == Color.Red }.rect.size

    private fun page(css: String, childHeight: String?): ReaderPage {
        val children = if (childHeight == null) emptyList() else listOf(
            EpubElement("div", mapOf("style" to "background:blue;height:$childHeight"), emptyList()))
        val box = EpubElement("div", mapOf("id" to "box"), children)
        val after = EpubElement("p", emptyMap(), listOf(EpubText("正文")))
        val body = EpubElement("body", emptyMap(), listOf(box, after))
        val chapter = EpubChapter(0, "c.xhtml", EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet("c.css", "*{margin:0} #box{background:red;aspect-ratio:2;$css}")))
        return paginateChapter(chapter, styleChapter(chapter), 300, 500, measurer, trimTextEdges = false).single()
    }
}
