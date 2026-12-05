package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals

/** word-spacing 只扩展真实词分隔空格，并进入正式分页 TLR。 */
class WordSpacingLayoutTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val baseCss = "html,body,p {margin:0;padding:0} " +
        "p {font-family:monospace;font-size:18px;line-height:32px;width:240px;text-align:left}"

    @Test
    fun `正负及行内wordSpacing按空格数量改变行宽`() {
        fun width(body: String, css: String = ""): Float = pages(body, css).single().lines.single().rect.width

        val plain = width("<p>A B C</p>")
        val positive = width("<p>A B C</p>", "p {word-spacing:10px}")
        val negative = width("<p>A B C</p>", "p {word-spacing:-5px}")
        assertEquals(plain + 20f, positive, .001f)
        assertEquals(plain - 10f, negative, .001f)

        val inlinePlain = width("<p>A B <span>C D</span></p>")
        val inline = width("<p>A B <span class='s'>C D</span></p>", ".s {word-spacing:20px}")
        assertEquals(inlinePlain + 20f, inline, .001f)
    }

    @Test
    fun `折叠空格只算一个而保留空白逐个计入`() {
        fun width(body: String, css: String = ""): Float = pages(body, css).single().lines.single().rect.width

        val single = width("<p>A B</p>")
        val collapsed = width("<p>A   B</p>")
        val collapsedSpaced = width("<p>A   B</p>", "p {word-spacing:10px}")
        assertEquals(single, collapsed, .001f)
        assertEquals(collapsed + 10f, collapsedSpaced, .001f)

        val preserved = width("<p>A   B</p>", "p {white-space:pre;word-spacing:10px}")
        val preservedPlain = width("<p>A   B</p>", "p {white-space:pre}")
        assertEquals(preservedPlain + 30f, preserved, .001f)
    }

    @Test
    fun `Unicode Zs 空格仅在可软断行时消费 wordSpacing`() {
        fun width(body: String, css: String = ""): Float = pages(body, css).single().lines.single().rect.width

        val nonBreaking = setOf('\u00A0', '\u2007', '\u202F')
        val spaces = listOf(
            '\u00A0', '\u1680', '\u2000', '\u2001', '\u2002', '\u2003', '\u2004',
            '\u2005', '\u2006', '\u2007', '\u2008', '\u2009', '\u200A', '\u202F', '\u205F', '\u3000',
        )
        for (space in spaces) {
            val plain = width("<p>A${space}B</p>")
            val spaced = width("<p>A${space}B</p>", "p {word-spacing:10px}")
            val expected = if (space in nonBreaking) plain else plain + 10f
            assertEquals(expected, spaced, .001f, "U+${space.code.toString(16).uppercase()}")
        }
    }

    private fun pages(body: String, css: String): List<ReaderPage> {
        var result = emptyList<ReaderPage>()
        withEpubBook(progressBookEntries(listOf(body), baseCss + css)) { book ->
            val chapter = book.loadChapter(0)
            result = paginateChapter(chapter, styleChapter(chapter), 320, 400, measurer, trimTextEdges = false)
        }
        return result
    }
}
