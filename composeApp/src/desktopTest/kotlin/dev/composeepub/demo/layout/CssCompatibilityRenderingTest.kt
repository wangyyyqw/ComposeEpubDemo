package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.paintDisplayBoxPage
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CssCompatibilityRenderingTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 双向嵌入降级与普通段落一致且块方向改变后命中仍回到原文() {
        for (direction in listOf("ltr", "rtl")) {
            val normal = mixedGeometry("span", direction)
            assertEquals(normal, mixedGeometry("span", direction, "unicode-bidi:embed"))
            assertTrue(normal.getValue('1').center.x < normal.getValue('2').center.x)
            assertTrue(normal.getValue('ع').center.x > normal.getValue('ب').center.x)
        }
        assertNotEquals(mixedGeometry("span", "ltr"), mixedGeometry("span", "rtl"))
    }

    @Test
    fun 行内方向标签降级保留阿拉伯语读序与链接命中() {
        val inline = mixedGeometry("span", "ltr")
        assertEquals(inline, mixedGeometry("bdi", "ltr"))
        assertEquals(inline, mixedGeometry("bdo", "ltr"))
        assertTrue(inline.getValue('ع').center.x > inline.getValue('ب').center.x)
    }

    @Test
    fun 行内嵌入和方向控制符具有相同读序且不增加原文码元() {
        val isolated = "A12: (<a href='#home'>عرب</a>)؟"
        val visible = "A12: (عرب)؟"
        fun variant(css: String, open: String = "", close: String = "", width: Int): Map<Char, Rect> {
            val html = "<p>甲 <span dir='rtl' style='$css'>$open$isolated$close</span> 乙</p><p id='home'>归</p>"
            return geometry(html, BASE, "甲 $open$visible$close 乙", "ltr", width)
        }
        for (width in listOf(360, 108)) {
            val reference = variant("", "\u202B", "\u202C", width)
            assertNotEquals(reference, variant("", width = width))
            assertEquals(reference, variant("unicode-bidi:embed", width = width))
        }
    }

    @Test
    fun 无效简写保留蓝色芝麻的绘制而单独无效值不画标记() {
        val valid = emphasis("text-emphasis:sesame #0066cc")
        val fallback = emphasis("text-emphasis:sesame #0066cc; text-emphasis:circle bogus")
        val invalid = emphasis("text-emphasis:circle bogus")
        val normal = emphasis("")
        assertEquals("﹅", fallback.lines.single().emphasisRuns.single().item.mark?.layout?.layoutInput?.text?.text)
        assertTrue(invalid.lines.single().emphasisRuns.isEmpty())
        val validPixels = pixels(valid)
        assertContentEquals(validPixels, pixels(fallback))
        assertContentEquals(pixels(normal), pixels(invalid))
        assertTrue(validPixels.any { rgb -> (rgb and 0xFF) - ((rgb ushr 16) and 0xFF) > 100 })
    }

    private fun mixedGeometry(tag: String, direction: String, extra: String = ""): Map<Char, Rect> {
        val html = "<p>甲 A12 (<a href='#home'><$tag dir='ltr'>عرب</$tag></a>)؟ 乙</p><p id='home'>归</p>"
        return geometry(html, "$BASE p {direction:$direction; $extra}", "甲 A12 (عرب)؟ 乙", direction, 360)
    }

    private fun geometry(html: String, css: String, expected: String, direction: String, width: Int): Map<Char, Rect> {
        var result = emptyMap<Char, Rect>()
        withEpubBook(progressBookEntries(listOf(html), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter)
            val page = paginateChapter(chapter, styled, width, 240, measurer, trimTextEdges = false).single()
            assertEquals(expected + "归", page.sourceText)
            val line = page.lines.first()
            val resolved = if (direction == "rtl") ResolvedTextDirection.Rtl else ResolvedTextDirection.Ltr
            assertEquals(resolved, line.textLayout.getParagraphDirection(line.layoutStart))
            val cfi = ChapterCfiIndex(chapter)
            val coordinates = ChapterTextCoordinates(chapter, styled)
            result = expected.withIndex().filter { (_, char) -> !char.isWhitespace() && char.category != CharCategory.FORMAT }
                .associate { (index, char) ->
                val bounds = page.boundsForRange(index, index + 1).single()
                val hit = assertNotNull(page.hitTest(bounds.center, cfi), char.toString())
                assertEquals(index, hit.offset, char.toString())
                assertEquals(hit.point, cfi.resolve(assertNotNull(hit.cfi)))
                assertEquals(if (char in "عرب") "#home" else null, coordinates.nearestLink(hit.point.sourcePath)?.href)
                char to bounds
            }
        }
        return result
    }

    private fun emphasis(declarations: String): ReaderPage {
        var page: ReaderPage? = null
        withEpubBook(progressBookEntries(listOf("<p>甲乙丙</p>"), "$BASE p {margin-top:40px; $declarations}")) { book ->
            val chapter = book.loadChapter(0)
            page = paginateChapter(chapter, styleChapter(chapter), 240, 160, measurer, trimTextEdges = false).single()
        }
        return checkNotNull(page)
    }

    private fun pixels(page: ReaderPage): IntArray = paintDisplayBoxPage(page).let {
        it.getRGB(0, 0, it.width, it.height, null, 0, it.width)
    }

    private companion object {
        const val BASE = "html,body,p {margin:0;padding:0} p {font-size:20px;line-height:30px}"
    }
}
