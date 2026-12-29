package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.syntheticUpperTrueTypeFont
import kotlin.test.Test
import kotlin.test.assertEquals

/** 首选字体没有拉丁探针时，CSS 行盒仍使用首选字体自身的真实度量。 */
class CoveredFontMetricTest {
    private val syntheticFamily = FontFamily(Font("合成度量字体", syntheticTrueTypeFont(),
        FontWeight.Normal, FontStyle.Normal))
    private val upperFamily = FontFamily(Font("高基线度量字体", syntheticUpperTrueTypeFont(),
        FontWeight.Normal, FontStyle.Normal))
    private val resolver = object : FontRunResolver {
        override val supportsFontRuns = true
        override fun invoke(names: List<String>) = resolve(names, 100f)
        override fun resolve(names: List<String>, stretch: Float) = when (names.firstOrNull()?.lowercase()) {
            "coveredprobe" -> syntheticFamily
            "upperprobe" -> upperFamily
            else -> null
        }
        override fun clusterEnds(text: String) = text.indices.map { it + 1 }
        override fun facesFor(family: FontFamily, weight: FontWeight, style: FontStyle) =
            if (family == syntheticFamily || family == upperFamily) listOf(FontRunFace({ family },
                { point -> point == ' '.code || point == 'A'.code || point == '甲'.code })) else emptyList()
    }
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 同字号切换内嵌字体时分别合并段落和行内字体的上下沿() {
        val css = "font-family:UpperProbe;font-size:13px;line-height:130%"
        val span = EpubElement("span", mapOf("style" to "font-family:CoveredProbe"), listOf(EpubText("甲")))
        val br = EpubElement("br", emptyMap(), emptyList())
        val lines = page(css, EpubText("甲"), br, span, br, EpubText("甲")).single().lines
        assertEquals(3, lines.size)
        assertEquals(16.9f, lines.first().rect.height, .01f)
        assertEquals(18.9f, lines[1].rect.height, .01f)
        assertEquals(35.8f, lines.last().rect.top - lines.first().rect.top, .01f)
        assertEquals(16.9f, lines.last().rect.height, .01f)
    }

    @Test
    fun `缺x拉丁探针的首选字体按已覆盖文字计算显式行高基线`() {
        val page = page(
            "font-family:CoveredProbe,sans-serif;font-size:20px;line-height:32px",
            EpubText("甲甲"),
        ).single()
        val line = page.lines.single()
        assertEquals(32f, line.rect.height, .001f)
        assertEquals(22f, line.baseline - line.rect.top, .001f)
    }

    @Test
    fun `缺x拉丁探针的首选字体保留行内图片的真实下沿`() {
        val image = EpubElement("img", mapOf("src" to "a.png", "style" to "width:20px;height:24px"), emptyList())
        val page = page(
            "font-family:CoveredProbe,sans-serif;font-size:20px;line-height:normal",
            EpubText("甲"), image, EpubText("甲"),
            imageFor = { ImageBitmap(20, 24) },
        ).single()
        val line = page.lines.single()
        assertEquals(28f, line.rect.height, .001f)
        assertEquals(24f, line.baseline - line.rect.top, .001f)
    }

    private fun page(
        declaration: String,
        vararg content: EpubNode,
        imageFor: (String) -> ImageBitmap? = { null },
    ): List<ReaderPage> {
        val chapter = chapter("p { $declaration }", *content)
        return paginateChapter(
            chapter, styleChapter(chapter, baseLineHeight = null),
            240, 200, measurer, fontFamilyFor = resolver, trimTextEdges = false, imageFor = imageFor,
        )
    }

    private fun chapter(css: String, vararg content: EpubNode): EpubChapter {
        val path = "EPUB/chapter.xhtml"
        val paragraph = EpubElement("p", emptyMap(), content.toList())
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        return EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(EpubStyleSheet(path,
            "html, body, p { margin: 0; padding: 0 } $css")))
    }
}
