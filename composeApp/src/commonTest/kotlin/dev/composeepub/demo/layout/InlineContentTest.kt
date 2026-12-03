package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.SpanStyle
import dev.composeepub.demo.css.CssWhiteSpace
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class InlineContentTest {
    private val style = InlineStyle(SpanStyle())
    private val image = ResolvedImage("EPUB/signal.png", null, Size(18f, 12f))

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
}
