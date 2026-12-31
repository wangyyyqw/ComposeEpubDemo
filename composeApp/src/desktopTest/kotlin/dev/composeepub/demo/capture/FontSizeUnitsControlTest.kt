package dev.composeepub.demo.capture

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ChapterLayoutContract
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapterWithImageMetadata
import dev.composeepub.demo.position.progressBookEntries
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FontSizeUnitsControlTest {
    @Test
    fun `阅读覆盖下八段字号和包括首尾在内的完整行盒`() {
        verify(CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f))
    }

    @Test
    fun `作者模式保留自然行高固定行高和百分比行高`() {
        verify(null)
    }

    private fun verify(reader: CssReaderStyle?) {
        val html = paragraphs.entries.joinToString("") { (name, text) -> "<p class='$name'>$text</p>" }
        withEpubBook(progressBookEntries(listOf(html), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = captureProjectedChapter(prepareChapterStyles(chapter, baseFontSize = 16f,
                baseLineHeight = if (reader == null) 1.6f else null, readerStyle = reader))
            val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
            val page = paginateChapterWithImageMetadata(chapter, styled.root, 358, 812, measurer,
                fontFamilyFor = { FontFamily.Serif }, trimTextEdges = false, checkCancellation = {},
                layoutContract = ChapterLayoutContract.FrozenPublication).single()
            val body = styled.root.children.filterIsInstance<StyledElement>().single { it.tag == "body" }
            assertEquals(paragraphs.values.joinToString(""), page.sourceText)
            val sections = body.children.filterIsInstance<StyledElement>().filter { it.tag == "p" }
            assertEquals(paragraphs.keys.toList(), sections.map { it.attributes["class"] })
            for (section in sections) {
                val name = section.attributes.getValue("class")
                val size = if (reader == null) authorSizes.getValue(name) else when (name) {
                    "em" -> 18f * 1.4f
                    "pct", "rem" -> 18f * 1.2f
                    else -> 18f
                }
                val height = when {
                    reader != null && name == "lhpct" -> size * 1.5f
                    reader != null -> size * 1.6f
                    name == "lhn" -> null
                    name == "lhpx" -> 28f
                    name == "lhpct" -> 17f * 1.5f
                    else -> size * 1.6f
                }
                assertEquals(size, section.style.fontSize, 0.001f, name)
                if (height == null) assertNull(section.style.lineHeight, name)
                else assertEquals(height, assertNotNull(section.style.lineHeight), 0.001f, name)
                val path = assertNotNull(section.sourcePath) + 0
                val lines = page.lines.filter { line -> line.sourceRuns.any { it.domPath == path } }
                assertTrue(lines.isNotEmpty(), name)
                verifyLines(name, lines, size, height, measurer)
            }
        }
    }

    private fun verifyLines(name: String, lines: List<ReaderLine>, size: Float, height: Float?, measurer: TextMeasurer) {
        for (line in lines) {
            assertEquals(size, line.textLayout.layoutInput.style.fontSize.value, 0.001f, name)
            assertEquals(0f, line.textTopTrim, name)
            assertEquals(0f, line.textBottomTrim, name)
            assertEquals(height ?: naturalHeight(measurer, line), line.rect.height, 0.01f, name)
        }
    }

    // 用桌面原生字体测量本行字符和基础字体样字，normal 的期望值不依赖某台机器的固定字高。
    private fun naturalHeight(measurer: TextMeasurer, line: ReaderLine): Float {
        val input = line.textLayout.layoutInput
        val style = input.style.copy(lineHeight = TextUnit.Unspecified, textAlign = TextAlign.Start, textIndent = TextIndent.None)
        val texts = listOf(AnnotatedString("x"), input.text.subSequence(line.layoutStart, line.layoutEnd))
        val extents = texts.map { text ->
            val measured = measurer.measure(text, style, softWrap = false, overflow = TextOverflow.Visible,
                layoutDirection = input.layoutDirection, density = cssDensity)
            val cursor = measured.getCursorRect(0)
            (measured.firstBaseline - cursor.top) to (cursor.bottom - measured.firstBaseline)
        }
        return (extents.maxOf { it.first }.roundToInt() + extents.maxOf { it.second }.roundToInt()).toFloat()
    }

    private companion object {
        val paragraphs = linkedMapOf(
            "px" to "15px 绝对字号", "em" to "1.4em 相对父级字号", "pct" to "120% 百分比字号",
            "pt" to "11pt 点单位（约 14.67px）", "rem" to "1.2rem 相对根字号",
            "lhn" to "line-height: normal 的行盒高度由字体决定", "lhpx" to "line-height: 28px 固定行高",
            "lhpct" to "line-height: 150% 百分比行高",
        )
        val authorSizes = mapOf("px" to 15f, "em" to 17f * 1.4f, "pct" to 17f * 1.2f,
            "pt" to 11f * 96f / 72f, "rem" to 16f * 1.2f, "lhn" to 17f, "lhpx" to 17f, "lhpct" to 17f)
        const val css = """
            body { margin: 0; padding: 0; font-family: "builtin_song"; font-size: 17px; }
            p { margin: 6px 0; }
            .px { font-size: 15px; } .em { font-size: 1.4em; } .pct { font-size: 120%; }
            .pt { font-size: 11pt; } .rem { font-size: 1.2rem; } .lhn { line-height: normal; }
            .lhpx { line-height: 28px; } .lhpct { line-height: 150%; }
        """
    }
}
