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
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FloatTextEdgeTrimTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `后续左右浮动令章首标题使用完整自然行框`() {
        for (side in listOf("left", "right")) {
            val chapter = chapter(".float { float:$side }", listOf(
                element("h1", EpubText("长度与浮动验收")),
                element("div", element("div", EpubText("浮动"), cssClass = "float")),
                element("p", EpubText("正文绕排然后继续阅读。".repeat(20))),
            ))
            val actual = pages(chapter)
            assertEquals(geometry(pages(chapter, trim = false)), geometry(actual), side)
        }
    }

    @Test
    fun `浮动后续页的行框绘制原点与命中保持同一几何和CFI`() {
        val chapter = chapter(".float { float:left }", listOf(
            element("h1", EpubText("长度与浮动验收")),
            element("div", EpubText("浮动"), cssClass = "float"),
            element("p", EpubText("连续正文跨页仍保留完整行高。".repeat(40))),
        ))
        val actual = pages(chapter, height = 130)
        assertTrue(actual.size > 2)
        assertEquals(geometry(pages(chapter, height = 130, trim = false)), geometry(actual))
        val index = ChapterCfiIndex(chapter)
        for (page in actual) {
            for (line in page.lines.filter { it.endOffset > it.firstOffset }) {
                val glyph = page.boundsForRange(line.firstOffset, line.firstOffset + 1).first()
                val hit = assertNotNull(page.hitTest(glyph.center, index))
                assertNotNull(index.resolve(assertNotNull(hit.cfi)))
                assertTrue(hit.offset in line.firstOffset..line.endOffset)
                assertNotNull(index.resolve(assertNotNull(line.firstCfi)))
                assertNotNull(index.resolve(assertNotNull(line.endCfi)))
            }
        }
        actual.zipWithNext().forEach { (first, next) -> assertEquals(first.endOffset, next.firstOffset) }
    }

    @Test
    fun `隐藏子树内的浮动不改变普通标题裁边`() {
        val content = listOf<EpubNode>(element("h1", EpubText("普通标题")), element("p", EpubText("普通正文")))
        val hidden = element("div", element("div", EpubText("不可见浮动"), cssClass = "float"), cssClass = "hidden")
        val expected = pages(chapter("", content))
        val actual = pages(chapter(".hidden { display:none } .float { float:left }", content + hidden))
        assertEquals(geometry(expected), geometry(actual))
    }

    @Test
    fun `无浮动章节继续执行页首和页尾文字裁边`() {
        val chapter = chapter("", listOf(element("h1", EpubText("普通标题")), element("p", EpubText("普通正文"))))
        val actual = pages(chapter)
        val full = pages(chapter, trim = false)
        assertTrue(actual.first().lines.first().baseline < full.first().lines.first().baseline)
        assertTrue(actual.last().lines.last().rect.bottom < full.last().lines.last().rect.bottom)
    }

    private fun pages(chapter: EpubChapter, height: Int = 300, trim: Boolean = true) = paginateChapter(
        chapter, styleChapter(chapter, baseLineHeight = null), 358, height, measurer, trimTextEdges = trim,
    )

    private fun chapter(extra: String, content: List<EpubNode>): EpubChapter {
        val path = "OPS/float-trim.xhtml"
        val css = "html,body,h1,p,div { margin:0; padding:0 } body { font-size:18px; line-height:1.6 } " +
            "h1 { margin-bottom:1em } .float { width:80px; height:45px } " + extra
        return EpubChapter(0, path, element("html", element("body", *content.toTypedArray())),
            listOf(EpubStyleSheet(path, css)))
    }

    private fun element(tag: String, vararg children: EpubNode, cssClass: String? = null) =
        EpubElement(tag, cssClass?.let { mapOf("class" to it) }.orEmpty(), children.toList())

    private fun geometry(pages: List<ReaderPage>): List<Any?> = pages.map { page -> listOf(
        page.firstOffset, page.endOffset, page.sourceText, page.firstCfi, page.endCfi,
        page.lines.map { listOf(it.firstOffset, it.endOffset, it.rect, it.baseline,
            it.firstCfi, it.endCfi, it.layoutOrigin, it.layoutStart, it.layoutEnd) },
        page.textSlices.map { listOf(it.origin, it.top, it.bottom) },
    ) }
}
