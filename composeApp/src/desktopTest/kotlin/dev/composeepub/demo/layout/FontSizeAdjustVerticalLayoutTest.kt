package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FontSizeAdjustVerticalLayoutTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `正立和合并数字按原CSS字号占格并按调整后字号绘制`() {
        val vertical = paragraph(listOf(
            EpubText("山"),
            EpubElement("span", mapOf("style" to "font-size:12.75px"), listOf(EpubText("川"))),
            EpubElement("span", mapOf("style" to "font-size:12.75px"), listOf(EpubText("2024"))),
        ), "p{text-orientation:upright;text-combine-upright:digits}")
        val glyphs = vertical.initialColumns.single().line.verticalGlyphs
        assertEquals(listOf("山", "川", "2024"), glyphs.map { it.layout.layoutInput.text.text })
        assertEquals(listOf(18f, 12.75f, 12.75f), glyphs.map { it.rect.height })
        assertEquals(listOf(27.sp, 19.125.sp, 19.125.sp), glyphs.map { it.layout.layoutInput.style.fontSize })
        assertTrue(glyphs.last().combined)
    }

    @Test
    fun `侧转字形按调整后实际宽度推进`() {
        val vertical = paragraph(listOf(
            EpubText("W"),
            EpubElement("span", mapOf("style" to "font-size:12.75px"), listOf(EpubText("A"))),
        ), "p{text-orientation:sideways}")
        val glyphs = vertical.initialColumns.single().line.verticalGlyphs
        assertEquals(listOf(27.sp, 19.125.sp), glyphs.map { it.layout.layoutInput.style.fontSize })
        for (glyph in glyphs) {
            assertEquals(90f, glyph.rotationDegrees)
            assertEquals(glyph.layout.getBoundingBox(0).width, glyph.rect.height, .001f)
        }
    }

    @Test
    fun `竖排初排和正式重测的三em下限保持原CSS字号`() {
        val vertical = paragraph(listOf(EpubText("山川日月天地玄黄")), "p{text-orientation:upright}", width = 1f)
        for (columns in listOf(vertical.initialColumns, vertical.measurePublicationColumn(1f))) {
            assertTrue(columns.isNotEmpty())
            for (column in columns) {
                assertEquals(54, column.line.textLayout.layoutInput.constraints.maxWidth)
                assertEquals(27.sp, column.line.textLayout.layoutInput.style.fontSize)
                assertTrue(column.line.verticalGlyphs.all { it.rect.height == 18f })
            }
        }
    }

    private fun paragraph(content: List<EpubNode>, css: String, width: Float = 160f): MeasuredVerticalParagraph {
        val body = EpubElement("body", emptyMap(), listOf(EpubElement("p", emptyMap(), content)))
        val chapter = EpubChapter(0, "OPS/vertical-adjust.xhtml", EpubElement("html", emptyMap(), listOf(body)), listOf(
            EpubStyleSheet("OPS/vertical-adjust.xhtml", "html,body,p{margin:0;padding:0} " +
                "p{writing-mode:vertical-rl;font:18px/30px monospace;font-size-adjust:.75}" + css),
        ))
        val root = styleChapter(chapter, baseLineHeight = null)
        val p = (root.children.single() as StyledElement).children.single() as StyledElement
        val layout = ParagraphLayout(measurer, ChapterCfiIndex(chapter), { null })
        val inline = InlineContent(0)
        p.children.forEach { append(it, p, inline, layout) }
        return layout.vertical(inline.finish(), p.style, FlowBox(0f, width, 400f, false))
    }

    private fun append(node: StyledNode, owner: StyledElement, content: InlineContent, layout: ParagraphLayout) {
        if (node is StyledText) {
            content.addText(node.text, layout.span(owner.style, null), owner.style.whiteSpace, node.sourcePath)
        } else {
            node as StyledElement
            node.children.forEach { append(it, node, content, layout) }
        }
    }
}
