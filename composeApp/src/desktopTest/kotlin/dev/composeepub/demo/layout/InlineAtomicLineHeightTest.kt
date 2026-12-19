package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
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

class InlineAtomicLineHeightTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `行内盒与行内图片采用段落 strut 而非缺字回退度量`() {
        val box = EpubElement("span", mapOf("style" to "display:inline-block"), listOf(EpubText("盒")))
        val image = EpubElement("img", mapOf("src" to "a.png", "width" to "40", "height" to "14"), emptyList())
        val nodes = listOf(
            EpubElement("p", emptyMap(), listOf(EpubText("前"), box, EpubText("后"))),
            EpubElement("p", emptyMap(), listOf(EpubText("前"), image, EpubText("后"))),
        )
        val chapter = EpubChapter(
            0, "OPS/inline.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), nodes))),
            listOf(EpubStyleSheet("OPS/inline.css", "body,p{margin:0;padding:0}p{font-size:18px;line-height:1.6}")),
        )
        val pages = paginateChapter(
            chapter, styleChapter(chapter, baseFontSize = 18f, baseLineHeight = null),
            240, 200, measurer, trimTextEdges = false,
        ) { ImageBitmap(40, 14) }
        val lines = pages.single().lines
        assertEquals(2, lines.size)
        for (line in lines) assertEquals(28.8f, line.rect.height, .01f)
    }
}
