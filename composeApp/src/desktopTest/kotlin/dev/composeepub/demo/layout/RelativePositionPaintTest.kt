package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.hitTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RelativePositionPaintTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `相对定位只偏移绘制与命中且不影响后续流位置`() {
        val css = """
            html, body { margin: 0; padding: 0 }
            p { margin: 0; font-size: 20px; line-height: 30px; font-family: monospace }
            section { left: 30px }
            .a { position: relative; left: inherit; background: red }
            .b { position: relative; left: 30px; top: 12px }
            .c { position: relative; right: 12px; bottom: 5px }
            .d { position: relative; left: 25px; right: 99px; top: -4px; bottom: 99px }
            .e { position: relative }
        """.trimIndent()
        val root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(
            EpubElement("section", emptyMap(), listOf("a", "b").map { paragraph(it, it) }),
            paragraph("c", "c"), paragraph("d", "d"), paragraph("e", "e"),
        ))))
        val chapter = EpubChapter(
            0, "OPS/relative.xhtml", root, listOf(EpubStyleSheet("OPS/relative.css", css)),
        )
        val styled = styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
        assertEquals(CssPosition.Relative, styled.findClass("a")?.style?.position)
        val pages = paginateChapter(chapter, styled, 240, 320, measurer, trimTextEdges = false)
        val page = pages.single()
        assertEquals(5, page.lines.size)
        val lines = page.lines
        val normalX = lines[4].layoutOrigin.x
        val ascent = lines[0].baseline - lines[0].rect.top
        assertEquals(normalX + 30f, lines[0].layoutOrigin.x, .01f)
        assertEquals(normalX + 30f, lines[1].layoutOrigin.x, .01f)
        assertEquals(normalX - 12f, lines[2].layoutOrigin.x, .01f)
        assertEquals(normalX + 25f, lines[3].layoutOrigin.x, .01f)
        assertEquals(normalX, lines[4].layoutOrigin.x, .01f)
        assertEquals(0f, lines[0].rect.top, .01f)
        assertEquals(42f, lines[1].baseline - lines[0].baseline, .01f)
        assertEquals(ascent + 55f, lines[2].baseline, .01f)
        assertEquals(ascent + 86f, lines[3].baseline, .01f)
        assertEquals(ascent + 120f, lines[4].baseline, .01f)
        assertEquals(30f, page.backgrounds.single().rect.left, .01f)
        val index = ChapterCfiIndex(chapter)
        val first = page.lines[0]
        val hit = page.hitTest(Offset(first.rect.center.x, first.rect.center.y), index)
        assertNotNull(hit)
        assertTrue(hit.offset in page.sourceText.indices)
        assertEquals(null, page.hitTest(Offset(first.rect.left - 16f, first.rect.center.y), index))
    }

    @Test
    fun 逻辑定位改变实际绘制和命中位置() {
        val css = "html,body,p{margin:0;padding:0} p{position:relative;inset-inline:24px auto;inset-block-start:12px;background:red}"
        val root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(paragraph("a", "文")))))
        val chapter = EpubChapter(0, "a.xhtml", root, listOf(EpubStyleSheet("a.css", css)))
        val page = paginateChapter(chapter, styleChapter(chapter), 240, 320, measurer, trimTextEdges = false).single()
        assertEquals(Offset(24f, 12f), page.backgrounds.single().rect.topLeft)
        val center = page.lines.single().rect.center
        assertNotNull(page.hitTest(center, ChapterCfiIndex(chapter)))
    }

    private fun paragraph(className: String, text: String) = EpubElement(
        "p", mapOf("class" to className), listOf(EpubText(text)),
    )

    private fun StyledElement.findClass(name: String): StyledElement? {
        if (attributes["class"]?.split(Regex("\\s+"))?.contains(name) == true) return this
        return children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.findClass(name) }
    }
}
