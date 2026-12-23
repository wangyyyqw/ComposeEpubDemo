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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MulticolPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 多栏底色和内边距随段落跨栏跨页且不重复着色() {
        val css = ".cols{column-count:2;column-gap:20px}p{background:rgba(255,0,0,.5);padding:2px 5px}"
        val chapter = chapter(css, listOf(lineText(12)), after = null)
        val pages = pages(chapter, height = 105)
        assertEquals(2, pages.size)
        assertEquals((0 until 12).joinToString("\n") { "L$it" }, pages.joinToString("") { it.sourceText })
        assertEquals(listOf(5f, 175f), pages.first().lines.map { it.rect.left }.distinct())
        assertEquals(2f, pages.first().lines.first().rect.top, .01f)
        assertEquals(0f, pages.last().lines.first().rect.top, .01f)
        val fills = pages.flatMap { it.backgrounds }
        assertEquals(4, fills.size)
        assertTrue(fills.all { it.rect.width == 150f })
        assertEquals(102f, fills.first().rect.height, .01f)
        assertEquals(22f, fills.last().rect.height, .01f)
        assertTrue(pages.flatMap { it.lines }.all { it.textLayout.layoutInput.constraints.maxWidth == 140 })
    }

    @Test
    fun `两列按均衡列高分布并保持原文顺序`() {
        val chapter = chapter(
            ".cols { column-count: 2; column-gap: 20px }",
            listOf(lineText(4)),
            after = "E",
        )
        val page = pages(chapter, height = 300).single()
        assertEquals("L0L1L2L3E", page.sourceText.replace("\n", ""))
        val text = page.lines.filter { it.rect.height > 0f }
        assertEquals(listOf(0f, 0f, 170f, 170f, 0f), text.map { it.rect.left })
        // 两列各两行，均衡高度 40；后续段落从多栏带底继续。
        assertEquals(listOf(0f, 20f, 0f, 20f, 40f), text.map { it.rect.top })
        val index = ChapterCfiIndex(chapter)
        assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
        assertNotNull(index.resolve(assertNotNull(page.endCfi)))
    }

    @Test
    fun `内容超过一页时按列续排且原文只出现一次`() {
        val chapter = chapter(
            ".cols { column-count: 2; column-gap: 20px }",
            listOf(lineText(12)),
            after = null,
        )
        val pages = pages(chapter, height = 100)
        assertEquals(2, pages.size)
        assertEquals(10, pages[0].lines.size)
        assertEquals(2, pages[1].lines.size)
        val expected = (0 until 12).joinToString("") { "L$it" }
        assertEquals(expected, pages.joinToString("") { it.sourceText }.replace("\n", ""))
        assertEquals(listOf(0f, 170f), pages[0].lines.map { it.rect.left }.distinct().sorted())
        val index = ChapterCfiIndex(chapter)
        pages.forEach { page ->
            assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(index.resolve(assertNotNull(page.endCfi)))
        }
    }

    @Test
    fun `column-width 与 column-gap 决定列数与列宽`() {
        val chapter = chapter(
            ".cols { column-count: 2; column-width: 120px; column-gap: 18px }",
            listOf(lineText(4)),
            after = null,
        )
        val page = pages(chapter, height = 300).single()
        assertEquals(listOf(0f, 0f, 169f, 169f), page.lines.map { it.rect.left })
    }

    @Test
    fun `column-gap normal 使用 1em 且支持三列`() {
        val normal = chapter(
            ".cols { column-count: 2 }",
            listOf(lineText(4)),
            after = null,
        )
        val normalPage = pages(normal, height = 300).single()
        assertEquals(listOf(0f, 168f), normalPage.lines.map { it.rect.left }.distinct().sorted())
        val three = chapter(
            ".cols { columns: 3 60px; column-gap: 8px }",
            listOf(lineText(6)),
            after = null,
        )
        val threePage = pages(three, height = 300).single()
        val lefts = threePage.lines.map { it.rect.left }
        assertEquals(0f, lefts[0], .01f)
        assertEquals(0f, lefts[1], .01f)
        assertEquals(109.333f, lefts[2], .01f)
        assertEquals(109.333f, lefts[3], .01f)
        assertEquals(218.667f, lefts[4], .01f)
        assertEquals(218.667f, lefts[5], .01f)
    }

    @Test
    fun `多栏容器直接文本也按列排版`() {
        val direct = mutableListOf<EpubNode>()
        repeat(4) { index ->
            if (index > 0) direct += EpubElement("br", emptyMap(), emptyList())
            direct += EpubText("D$index")
        }
        val chapter = chapter(".cols { column-count: 2; column-gap: 20px }", direct, after = null)
        val page = pages(chapter, height = 300).single()
        assertEquals("D0D1D2D3", page.sourceText.replace("\n", ""))
        assertEquals(listOf(0f, 0f, 170f, 170f), page.lines.map { it.rect.left })
    }

    @Test
    fun `多段落列首不重复正边距且后续块从最高列底部继续`() {
        val chapter = chapter(
            ".cols { column-count: 2; column-gap: 20px } p { margin: 0 0 8px }",
            listOf(lineText(3), lineText(3)),
            after = "E",
        )
        val page = pages(chapter, height = 300).single()
        assertEquals("L0L1L2L0L1L2E", page.sourceText.replace("\n", ""))
        val text = page.lines.filter { it.rect.height > 0f }
        assertEquals(listOf(0f, 170f), text.map { it.rect.left }.distinct().sorted())
        assertEquals(68f, text.last().rect.top, .01f)
    }

    @Test
    fun `多段落跨页时游标继续且原文无重复`() {
        val chapter = chapter(
            ".cols { column-count: 2; column-gap: 20px } p { margin: 0 0 8px }",
            List(6) { lineText(3) },
            after = "E",
        )
        val pages = pages(chapter, height = 100)
        assertTrue(pages.size >= 2)
        val expected = "L0L1L2".repeat(6) + "E"
        assertEquals(expected, pages.joinToString("") { it.sourceText }.replace("\n", ""))
        val index = ChapterCfiIndex(chapter)
        pages.forEach { page ->
            assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(index.resolve(assertNotNull(page.endCfi)))
        }
    }

    @Test
    fun `column-rule 绘制在列间隙中央`() {
        val chapter = chapter(
            ".cols { column-count: 2; column-gap: 20px; column-rule: 2px solid #cc0000 }",
            listOf(lineText(4)),
            after = null,
        )
        val page = pages(chapter, height = 300).single()
        val rule = page.borders.single()
        assertEquals(159f, rule.rect.left, .01f)
        assertEquals(2f, rule.rect.width, .01f)
        assertEquals(40f, rule.rect.height, .01f)
    }

    @Test
    fun `多栏内浮动回退普通块流而不丢原文`() {
        val float = chapter(
            ".cols { column-count: 2 } .f { float: left; width: 20px; height: 20px; background: #eee }",
            listOf(EpubElement("div", mapOf("class" to "f"), listOf(EpubText("图")))),
            after = "尾",
        )
        val floatPage = pages(float, height = 300).single()
        assertTrue(floatPage.sourceText.contains("图"))
        assertTrue(floatPage.sourceText.contains("尾"))
        assertTrue(floatPage.lines.none { it.rect.left > 0f })
    }

    @Test
    fun `多栏内固定高度块回退普通块流并保留盒装饰`() {
        val chapter = chapter(
            ".cols { column-count: 2 } .box { height: 30px; background: #eee }",
            listOf(EpubElement("div", mapOf("class" to "box"), emptyList())),
            after = "尾",
        )
        val page = pages(chapter, height = 300).single()
        assertEquals("尾", page.sourceText)
        assertEquals(30f, page.backgrounds.single().rect.height, .01f)
    }

    private fun lineText(count: Int): EpubNode {
        val children = mutableListOf<EpubNode>()
        repeat(count) { index ->
            if (index > 0) children += EpubElement("br", emptyMap(), emptyList())
            children += EpubText("L$index")
        }
        return EpubElement("p", emptyMap(), children)
    }

    private fun pages(chapter: EpubChapter, height: Int): List<ReaderPage> =
        paginateChapter(chapter, styleChapter(chapter), 320, height, measurer, trimTextEdges = false)

    private fun chapter(css: String, children: List<EpubNode>, after: String?): EpubChapter {
        val path = "OPS/columns.xhtml"
        val cols = EpubElement("div", mapOf("class" to "cols"), children)
        val blocks = mutableListOf<EpubNode>(cols)
        if (after != null) blocks += EpubElement("p", emptyMap(), listOf(EpubText(after)))
        val body = EpubElement("body", emptyMap(), blocks)
        val base = "html, body { margin: 0; padding: 0 } body { font-size: 16px; line-height: 20px }" +
            " div { margin: 0 } p { margin: 0 }"
        return EpubChapter(
            0, path, EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet(path, base + css)),
        )
    }
}
