package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.math.ceil

class CssTextAutospaceLayoutTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `显式自动间距参与正式断行测量且绘制文本和来源保持一致`() {
        val text = "中A中A中A中A中A中A中A中A中A中A中A中A中A中A中A中A"
        val plain = pages(text, "none")
        val spaced = pages(text, "normal")

        assertTrue(spaced.sumOf { it.lines.size } > plain.sumOf { it.lines.size })
        assertEquals(text, spaced.joinToString("") { it.sourceText })
        assertEquals(plain.joinToString("") { it.sourceText }, spaced.joinToString("") { it.sourceText })
        assertTrue(spaced.flatMap { it.lines }.any { line ->
            line.textLayout.layoutInput.text.spanStyles.any { it.item.letterSpacing.isSp && it.item.letterSpacing.value == 2.25f }
        })
    }

    @Test
    fun `自动间距边界换行后不把间距计入行尾`() {
        val style = TextStyle(fontFamily = FontFamily.Serif, fontSize = 18.sp)
        val cjk = measurer.measure(AnnotatedString("中"), style = style, softWrap = false)
        val maxWidth = ceil(cjk.getLineRight(0)).toInt()
        val lines = pages("中A", "normal", maxWidth.toFloat()).flatMap { it.lines }

        assertEquals(2, lines.size)
        assertEquals("中", lines.first().textLayout.layoutInput.text.text)
        assertEquals(cjk.getLineRight(0), lines.first().rect.width, 0.01f)
        assertEquals("中A", pages("中A", "normal", maxWidth.toFloat()).joinToString("") { it.sourceText })
        for (alignment in listOf("center", "right")) {
            val width = maxWidth + 7f
            val referenceLines = pages("中A", "none", width, alignment).flatMap { it.lines }
            val adjustedLines = pages("中A", "normal", width, alignment).flatMap { it.lines }
            assertEquals(2, referenceLines.size)
            assertEquals(2, adjustedLines.size)
            val reference = referenceLines.first()
            val adjusted = adjustedLines.first()
            assertEquals(reference.rect.left, adjusted.rect.left, 0.01f,
                "$alignment ref=${reference.rect}, auto=${adjusted.rect}, origins=${reference.layoutOrigin}/${adjusted.layoutOrigin}")
        }
    }

    private fun pages(text: String, autospace: String, width: Float = 90f, alignment: String = "left"): List<ReaderPage> {
        val path = "EPUB/chapter.xhtml"
        val paragraph = EpubElement("p", emptyMap(), listOf(EpubText(text)))
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(
            EpubStyleSheet(path, "html,body,p{margin:0;padding:0} p{width:${width}px;font-family:serif;font-size:18px;line-height:24px;text-autospace:$autospace;text-align:$alignment}"),
        ))
        return paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 100, 800, measurer, trimTextEdges = false)
    }
}
