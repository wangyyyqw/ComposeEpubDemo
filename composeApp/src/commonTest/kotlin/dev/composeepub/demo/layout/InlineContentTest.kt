package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssWhiteSpace
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InlineContentTest {
    private val style = InlineStyle(SpanStyle())
    private val image = ResolvedImage("EPUB/signal.png", null, Size(18f, 12f))

    @Test
    fun `显式自动间距叠加在左侧字距且不改原文来源`() {
        val autospaceStyle = style.copy(
            span = SpanStyle(letterSpacing = 1.5.sp),
            autospace = true,
            autospaceSpacing = 2.25f,
        )
        val paragraph = InlineContent(0).apply {
            addText("中", autospaceStyle, CssWhiteSpace.Normal, listOf(0))
            addText("A", autospaceStyle, CssWhiteSpace.Normal, listOf(1))
            addText("中", autospaceStyle, CssWhiteSpace.Normal, listOf(2))
        }.finish()

        assertEquals("中A中", paragraph.sourceText)
        assertEquals("中A中", paragraph.text.text)
        assertEquals(listOf(0 to 1, 1 to 2, 2 to 3), paragraph.sourceRuns.map { it.layoutStart to it.layoutEnd })
        assertEquals(3.75f, paragraph.text.spanStyles.single { it.start == 0 && it.end == 1 }.item.letterSpacing.value)
        assertEquals(3.75f, paragraph.text.spanStyles.single { it.start == 1 && it.end == 2 }.item.letterSpacing.value)
    }

    @Test
    fun `空原子盒两侧空格保持独立来源而盒内尾空白不泄漏`() {
        val paragraph = InlineContent(10).apply {
            addText("甲 ", style, CssWhiteSpace.Normal, listOf(0))
            openInlineMark()
            addText(" \t", style, CssWhiteSpace.Normal, listOf(1, 0))
            endInlineBox()
            addText(" 乙", style, CssWhiteSpace.Normal, listOf(2))
        }.finish()

        assertEquals("甲  乙", paragraph.text.text)
        assertEquals("甲  乙", paragraph.sourceText)
        assertEquals(listOf(listOf(0), listOf(2)), paragraph.sourceRuns.map { it.domPath })
        assertEquals(listOf(10 to 12, 12 to 14), paragraph.sourceRuns.map { it.firstOffset to it.endOffset })
        assertTrue(paragraph.sourceRuns.all { it.aliases.isEmpty() })
        assertTrue(paragraph.sourceMarkers.isEmpty())
    }

    @Test
    fun `段首空原子盒之后空格与图片前空格按来源保留`() {
        val paragraph = InlineContent(0).apply {
            openInlineMark()
            endInlineBox()
            addText(" 甲 ", style, CssWhiteSpace.Normal, listOf(0))
            addImage(image, style, listOf(1))
            addText(" 乙", style, CssWhiteSpace.Normal, listOf(2))
        }.finish()

        assertEquals(" 甲 \uFFFC 乙", paragraph.sourceText)
        assertEquals(3, paragraph.images.single().anchorOffset)
        assertEquals(3 to 4, paragraph.sourceMarkers.single().let { it.firstOffset to it.endOffset })
        assertEquals(6, paragraph.sourceRuns.last().endOffset)
    }

    @Test
    fun mixedTextAnchorsCountImageAndHardBreakButExcludeGeneratedText() {
        val paragraph = InlineContent(10).apply {
            addText("〔导读〕", style, CssWhiteSpace.Normal, null)
            addText("图前  A😀", style, CssWhiteSpace.Normal, listOf(0))
            addImage(image, style, listOf(1))
            addText("图后 B。", style, CssWhiteSpace.Normal, listOf(2))
            addBreak(style, listOf(3))
            addText(" 换行后", style, CssWhiteSpace.Normal, listOf(4))
        }.finish()

        assertEquals("图前 A😀\uFFFC图后 B。\n换行后", paragraph.sourceText)
        assertEquals("〔导读〕" + paragraph.sourceText, paragraph.text.text)
        val (objectMarker, hardBreak) = paragraph.sourceMarkers
        assertEquals(ReaderSourceMarkerKind.Image, objectMarker.kind)
        assertEquals(16 to 17, objectMarker.firstOffset to objectMarker.endOffset)
        assertEquals(16, paragraph.images.single().anchorOffset)
        assertEquals(ReaderSourceMarkerKind.HardBreak, hardBreak.kind)
        assertEquals(22 to 23, hardBreak.firstOffset to hardBreak.endOffset)
        assertEquals(listOf(3), hardBreak.domPath)
        assertNull(hardBreak.domStart)
        assertEquals(23, paragraph.sourceRuns.last().firstOffset)
        val collapsed = paragraph.sourceRuns.single { it.firstOffset == 12 }
        assertEquals(2 to 4, collapsed.domStart to collapsed.domEnd)
    }

    @Test
    fun imagesWithoutTextShareTheInsertionPoint() {
        val paragraph = InlineContent(12).apply {
            addImage(image, style, listOf(0))
            addImage(image, style, listOf(1))
        }.finish()

        assertEquals("", paragraph.sourceText)
        assertEquals(listOf(12, 12), paragraph.images.map(InlineImage::anchorOffset))
        assertEquals(listOf(12 to 12, 12 to 12), paragraph.sourceMarkers.map { it.firstOffset to it.endOffset })
    }

    @Test
    fun `跨节点折叠空格保留全部来源且主 run 不重叠`() {
        val first = listOf(0)
        val middle = listOf(1, 0)
        val last = listOf(2)
        val paragraph = InlineContent(10).apply {
            addText("A ", style, CssWhiteSpace.Normal, first)
            addText(" \t\r\n ", style, CssWhiteSpace.Normal, middle)
            addText(" B", style, CssWhiteSpace.Normal, last)
        }.finish()

        assertEquals("A B", paragraph.text.text)
        assertEquals("A B", paragraph.sourceText)
        assertEquals(listOf(10 to 12, 12 to 13), paragraph.sourceRuns.map { it.firstOffset to it.endOffset })
        assertEquals(listOf(0 to 2, 2 to 3), paragraph.sourceRuns.map { it.layoutStart to it.layoutEnd })
        assertEquals(first, paragraph.sourceRuns.first().domPath)
        assertEquals(0 to 2, paragraph.sourceRuns.first().let { it.domStart to it.domEnd })
        assertEquals(listOf(
            ReaderSourceAlias(1, middle, 0, 5), ReaderSourceAlias(1, last, 0, 1),
        ), paragraph.sourceRuns.first().aliases)
        assertTrue(paragraph.sourceRuns.last().aliases.isEmpty())
        assertTrue(paragraph.sourceMarkers.isEmpty())
    }

    @Test
    fun `生成空白只共享真实来源而不创建原文来源`() {
        val first = listOf(0)
        val second = listOf(1)
        val paragraph = InlineContent(0).apply {
            addText("G ", style, CssWhiteSpace.Normal, null)
            addText(" \t", style, CssWhiteSpace.Normal, first)
            addText("  ", style, CssWhiteSpace.Normal, null)
            addText(" ", style, CssWhiteSpace.Normal, second)
            addText("B", style, CssWhiteSpace.Normal, listOf(2))
            addText(" Z", style, CssWhiteSpace.Normal, null)
        }.finish()

        assertEquals("G B Z", paragraph.text.text)
        assertEquals(" B", paragraph.sourceText)
        assertEquals(listOf(1 to 2, 2 to 3), paragraph.sourceRuns.map { it.layoutStart to it.layoutEnd })
        assertEquals(first, paragraph.sourceRuns.first().domPath)
        assertEquals(0 to 2, paragraph.sourceRuns.first().let { it.domStart to it.domEnd })
        assertEquals(listOf(ReaderSourceAlias(1, second, 0, 1)), paragraph.sourceRuns.first().aliases)
    }

    @Test
    fun `显式换行丢弃而pre-line保留换行前空白且段尾不遗留来源`() {
        for ((whiteSpace, expected) in listOf(
            CssWhiteSpace.Normal to "A\nB", CssWhiteSpace.PreLine to "A \nB",
        )) {
            val paragraph = InlineContent(0).apply {
                addText("A ", style, whiteSpace, listOf(0))
                addText(" \t", style, whiteSpace, listOf(1))
                if (whiteSpace == CssWhiteSpace.Normal) addBreak(style, listOf(2))
                else addText("\n", style, whiteSpace, listOf(2))
                addText(" B ", style, whiteSpace, listOf(3))
                addText("  ", style, whiteSpace, listOf(4))
            }.finish()

            assertEquals(expected, paragraph.text.text)
            assertEquals(expected, paragraph.sourceText)
            val breakOffset = expected.indexOf('\n')
            val ranges = listOf(0 to breakOffset, breakOffset + 1 to expected.length)
            assertEquals(ranges, paragraph.sourceRuns.map { it.firstOffset to it.endOffset })
            assertEquals(ranges, paragraph.sourceRuns.map { it.layoutStart to it.layoutEnd })
            assertEquals(listOf(listOf(0), listOf(3)), paragraph.sourceRuns.map { it.domPath })
            assertEquals(listOf(0 to breakOffset, 1 to 2), paragraph.sourceRuns.map { it.domStart to it.domEnd })
            val aliases = if (whiteSpace == CssWhiteSpace.PreLine) listOf(ReaderSourceAlias(1, listOf(1), 0, 2)) else emptyList()
            assertEquals(aliases, paragraph.sourceRuns.first().aliases)
            assertTrue(paragraph.sourceRuns.last().aliases.isEmpty())
            assertEquals(ReaderSourceMarkerKind.HardBreak, paragraph.sourceMarkers.single().kind)
        }
    }
}
