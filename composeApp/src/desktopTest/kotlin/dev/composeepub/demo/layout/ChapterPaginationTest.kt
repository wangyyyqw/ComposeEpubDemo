package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.hitTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ChapterPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `短段落只在页首和页末裁行距`() {
        val chapter = chapter("p { margin: 13px 0 9px; line-height: 48px }") {
            listOf("第一段", "第二段", "第三段").map { paragraph(EpubText(it)) }
        }
        val full = pages(chapter, 300, trim = false).single().lines
        val trimmed = pages(chapter, 300).single().lines

        assertEquals(13f, full.first().rect.top)
        assertEquals(0f, trimmed.first().rect.top)
        assertTrue(trimmed.first().rect.height < full.first().rect.height)
        assertEquals(full[1].rect.height, trimmed[1].rect.height, 0.001f)
        assertTrue(trimmed.last().rect.height < full.last().rect.height)
        assertEquals(13f, trimmed[1].rect.top - trimmed[0].rect.bottom, 0.001f)
        assertEquals(13f, trimmed[2].rect.top - trimmed[1].rect.bottom, 0.001f)
        assertEquals(
            trimmed.first().baseline,
            trimmed.first().textLayout.firstBaseline + trimmed.first().layoutOrigin.y,
            0.001f,
        )
    }

    @Test
    fun `容行考虑候选页末留白但跨块保留内边距`() {
        val chapter = chapter("p { margin: 0; line-height: 60px } #padded { padding-top: 4px }") {
            listOf(paragraph(EpubText("One")), paragraph(EpubText("Two")))
        }
        assertEquals(listOf("One", "Two"), pages(chapter, 91, trim = false).map(ReaderPage::sourceText))
        assertEquals("OneTwo", pages(chapter, 91).single().sourceText)

        val padded = chapter("p { margin: 7px 0 0; padding: 4px 0 3px; line-height: 60px }") {
            listOf(paragraph(EpubText("One")))
        }
        val line = pages(padded, 100).single().lines.single()
        assertEquals(11f, line.rect.top)
        assertEquals(60f, line.rect.height)
    }

    @Test
    fun `跨页的行内图与硬换行保留章内偏移和页边 CFI`() {
        val chapter = chapter("p { margin: 0; line-height: 38px } img { width: 18px; height: 12px; vertical-align: middle }") {
            listOf(paragraph(EpubText("A😀"), image("marker"), EpubText("B"), EpubElement("br", emptyMap(), emptyList()), EpubText("Next")))
        }
        val index = ChapterCfiIndex(chapter)
        val pages = pages(chapter, 48)
        assertEquals(listOf("A😀\uFFFCB\n", "Next"), pages.map(ReaderPage::sourceText))
        val (first, second) = pages
        val line = first.lines.single()
        val image = first.images.single()

        assertEquals(6, first.endOffset)
        assertEquals(first.endOffset, second.firstOffset)
        assertEquals(3, image.anchorOffset)
        assertEquals(DocumentPoint(listOf(0, 0, 1), null), index.resolve(assertNotNull(image.cfi)))
        assertEquals(line.baseline - (12f / 2f + 18f / 4f), image.rect.top, 0.001f)
        assertTrue(image.rect.top >= line.rect.top && image.rect.bottom <= line.rect.bottom)
        assertEquals(image.cfi, first.hitTest(image.rect.center, index)?.cfi)
        assertTrue(line.hardBreak)
        assertEquals(listOf(3 to 4, 5 to 6), line.sourceMarkers.map { it.firstOffset to it.endOffset })
        assertEquals(DocumentPoint(listOf(0, 0, 2), 1), index.resolve(assertNotNull(first.endCfi)))
        assertEquals(DocumentPoint(listOf(0, 0, 4), 0), index.resolve(assertNotNull(second.firstCfi)))
    }

    @Test
    fun `零长度图页首尾指向实际图叶`() {
        val chapter = chapter("img { display: block; break-after: page; width: 18px; height: 12px }") {
            listOf(image("cover"), paragraph(EpubText("正文")))
        }
        val pages = pages(chapter, 100)
        assertEquals(listOf("", "正文"), pages.map(ReaderPage::sourceText))
        val (imagePage, textPage) = pages
        val anchor = imagePage.images.single().cfi
        assertEquals(DocumentPoint(listOf(0, 0), null), ChapterCfiIndex(chapter).resolve(assertNotNull(anchor)))
        assertEquals(anchor, imagePage.firstCfi)
        assertEquals(anchor, imagePage.endCfi)
        assertEquals(imagePage.endOffset, textPage.firstOffset)
    }

    private fun pages(chapter: EpubChapter, height: Int, trim: Boolean = true) = paginateChapter(
        chapter, styleChapter(chapter), 300, height, measurer, trimTextEdges = trim,
    )

    private fun chapter(css: String, content: () -> List<EpubNode>): EpubChapter {
        val path = "EPUB/chapter.xhtml"
        val body = EpubElement("body", emptyMap(), content())
        return EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(EpubStyleSheet(path, css)))
    }

    private fun paragraph(vararg children: EpubNode) = EpubElement("p", emptyMap(), children.toList())

    private fun image(id: String) = EpubElement("img", mapOf("src" to "signal.png", "id" to id), emptyList())
}
