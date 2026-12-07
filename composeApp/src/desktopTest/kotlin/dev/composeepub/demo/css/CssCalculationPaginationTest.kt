package dev.composeepub.demo.css

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import kotlin.test.Test
import kotlin.test.assertEquals

class CssCalculationPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `普通嵌套块按真实包含块计算尺寸并保持原文CFI和行框`() {
        val actual = pages("width:calc(100% - 20px)")
        val reference = pages("width:180px")
        assertEquals(182f, actual.single().borders.single { it.sides.left.color == 0xFFFF0000u }.rect.width)
        assertSameFlow(reference, actual)
    }

    @Test
    fun `浮动容器百分比表达式产生实际宽度且不改变原文端点`() {
        val actual = pages("float:left; width:calc(50% - 10px)")
        val reference = pages("float:left; width:90px")
        assertEquals(92f, actual.single().borders.single { it.sides.left.color == 0xFFFF0000u }.rect.width)
        assertSameFlow(reference, actual)
    }

    private fun pages(declaration: String): List<ReaderPage> {
        val chapter = EpubChapter(0, "OPS/c.xhtml", EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), listOf(EpubElement("div", mapOf("class" to "outer"), listOf(
                EpubElement("div", mapOf("class" to "inner"), listOf(EpubText("前😀后 abc"))),
            )))),
        )), listOf(EpubStyleSheet("OPS/s.css", """
            html,body { margin:0; padding:0; }
            .outer { width:200px; padding:10px; border:2px solid blue; }
            .inner { $declaration; height:40px; border:1px solid red; font-size:16px; line-height:20px; }
        """.trimIndent())))
        return paginateChapter(chapter, styleChapter(chapter), 300, 300, measurer)
    }

    private fun assertSameFlow(expected: List<ReaderPage>, actual: List<ReaderPage>) {
        assertEquals(expected.map { it.sourceText }, actual.map { it.sourceText })
        assertEquals(expected.map { it.firstCfi to it.endCfi }, actual.map { it.firstCfi to it.endCfi })
        assertEquals(expected.map { it.lines.map { line -> line.rect } }, actual.map { it.lines.map { line -> line.rect } })
    }
}
