package dev.composeepub.demo.position

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.layout.paginateChapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PagePositionTest {
    @Test
    fun `字形和图片框可往返到原文位置`() {
        val path = "chapter.xhtml"
        val paragraph = EpubElement("p", emptyMap(), listOf(
            EpubText("A😀"),
            EpubElement("img", mapOf("src" to "image.png", "width" to "28", "height" to "16"), emptyList()),
            EpubText("B"),
        ))
        val bidi = EpubElement("p", mapOf("dir" to "rtl"), listOf(EpubText("אב")))
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
            EpubElement("head", emptyMap(), emptyList()),
            EpubElement("body", emptyMap(), listOf(paragraph, bidi)),
        )), listOf(EpubStyleSheet(path, "p:first-child::before { content: '标题 '; }")))
        val index = ChapterCfiIndex(chapter)
        val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)
        val page = paginateChapter(chapter, styleChapter(chapter), 320, 480, measurer).single()

        assertEquals("A😀\uFFFCBאב", page.sourceText)
        val emoji = page.boundsForRange(1, 3).single()
        assertEquals(listOf(emoji), page.boundsForRange(2, 3))
        val textHit = assertNotNull(page.hitTest(emoji.center, index))
        assertEquals(1, textHit.offset)
        assertEquals(DocumentPoint(listOf(1, 0, 0), 1), textHit.point)
        assertEquals(textHit.point, index.resolve(assertNotNull(textHit.cfi)))

        val image = page.images.single()
        val imageHit = assertNotNull(page.hitTest(image.rect.center, index))
        assertEquals(3, imageHit.offset)
        assertEquals(DocumentPoint(listOf(1, 0, 1), null), imageHit.point)
        assertEquals(imageHit.point, index.resolve(assertNotNull(imageHit.cfi)))
        assertEquals(listOf(image.rect), page.boundsForRange(3, 4))

        val first = page.lines.first()
        val generated = first.textLayout.getBoundingBox(first.layoutStart).translate(first.layoutOrigin)
        assertNull(page.hitTest(generated.center, index))
        val (right, left) = page.boundsForRange(5, 7)
        assertTrue(right.center.x > left.center.x)
        assertEquals(6, assertNotNull(page.hitTest(left.center, index)).offset)
    }
}
