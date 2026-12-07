package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.SpanStyle
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssWhiteSpace
import kotlin.test.Test
import kotlin.test.assertEquals

class InlineBoxMappingTest {
    private val style = InlineStyle(SpanStyle())
    private val atom = InlineBox(0, 11, listOf(1), CssStyle(), 19f, 19f, 4.5f, 4.5f, 0f, 0f, InlineImageAlignment())

    @Test
    fun `生成字符和零来源原子盒切片以真实来源边界保留图片及后文`() {
        val paragraph = InlineContent(10).apply {
            addText("G", style, CssWhiteSpace.Normal, null)
            addText("甲", style, CssWhiteSpace.Normal, listOf(0))
            addBox(atom, style)
            addImage(ResolvedImage("x", null, Size(8f, 9f)), style, listOf(2))
            addText("乙😀", style, CssWhiteSpace.Normal, listOf(3))
        }.finish()
        assertEquals("G甲\uFFFC\uFFFC乙😀", paragraph.text.text)
        assertEquals("甲\uFFFC乙😀", paragraph.sourceText)
        assertEquals(listOf(10, 10, 11, 11, 12, 13, 14, 15),
            (0..paragraph.text.length).map { paragraph.sourceBoundaryAt(it) })
        val slice = paragraph.slice(2, paragraph.text.length)
        assertEquals(11, slice.firstOffset)
        assertEquals("\uFFFC乙😀", slice.sourceText)
        assertEquals(0, slice.boxes.single().layoutOffset)
        assertEquals(1, slice.images.single().layoutOffset)
        assertEquals(11, slice.images.single().anchorOffset)
        assertEquals(2 to 5, slice.sourceRuns.single().let { it.layoutStart to it.layoutEnd })
        assertEquals(12 to 15, slice.sourceRuns.single().let { it.firstOffset to it.endOffset })
    }

    @Test
    fun `空盒两侧空格与代理对可按布局边界切片且不增加来源字符`() {
        val paragraph = InlineContent(0).apply {
            addText("甲😀 ", style, CssWhiteSpace.Normal, listOf(0))
            openInlineMark()
            addBox(atom.copy(anchorOffset = sourceOffset), style)
            endInlineBox()
            addText(" 乙", style, CssWhiteSpace.Normal, listOf(2))
        }.finish()
        assertEquals("甲😀  乙", paragraph.sourceText)
        assertEquals(7, paragraph.text.length)
        assertEquals(4, paragraph.sourceBoundaryAt(5))
        val tail = paragraph.slice(5, 7)
        assertEquals(" 乙", tail.sourceText)
        assertEquals(4, tail.firstOffset)
        assertEquals(0 to 2, tail.sourceRuns.single().let { it.layoutStart to it.layoutEnd })
        assertEquals(4 to 6, tail.sourceRuns.single().let { it.firstOffset to it.endOffset })
    }
}
