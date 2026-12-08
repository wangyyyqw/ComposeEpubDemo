package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** C26 普通 macOS 宿主原 ZIP 的 HTML/CSS；显式使用 16px、normal 和无资产 resolver。 */
class ScrollTextTrimConsumptionTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val effect = Fixture("<p>decorated</p>", "p { margin:0; opacity:.8; line-height:30px }")

    @Test
    fun `原effect末片保留十九像素行底而不取回尾裁边`() = withPages(effect) { _, pages ->
        val page = pages.single()
        assertEffectGeometry(page)
        val segment = ScrollChapterLayout.fromPages(0, pages).segments.single()
        assertEquals(19f, segment.extent, .001f)
        assertEquals(page.lines, segment.content.lines)
    }

    @Test
    fun `原fixed正文回退消费尾裁边且Raw仍保留保守整页`() = withPages(effect.copy(fixed = true)) { contract, pages ->
        val page = pages.single()
        assertEffectGeometry(page)
        val segment = ScrollChapterLayout.fromPages(0, pages).segments.single()
        val expected = if (contract == ChapterLayoutContract.FrozenPublication) 19f else 180f
        assertEquals(expected, segment.extent, .001f)
        assertEquals(page.lines, segment.content.lines)
    }

    @Test
    fun `原硬换行normal三十六像素流高不产生裁边残差`() = withPages(
        Fixture("<p>before<br/>after</p>", "p { margin:0; white-space:pre-wrap }"),
    ) { _, pages ->
        val page = pages.single()
        assertEquals(listOf(18f, 18f), page.lines.map { it.rect.height })
        assertEquals(0f, page.tailTextTrim)
        assertEquals(36f, page.flowExtent)
        assertEquals(36f, ScrollChapterLayout.fromPages(0, pages).extent)
    }

    @Test
    fun `两种分页合同的四十像素接缝只恢复一次且章尾不恢复`() = withPages(
        Fixture("<p>${(0..7).joinToString("<br/>") { "Alpha$it" }}</p>", "p { margin:0; line-height:40px }"),
        size = IntSize(300, 100),
    ) { _, pages ->
        assertTrue(pages.size > 2)
        assertTrue(pages.all { it.tailTextTrim > 0f })
        val original = pages.map { it.lines.map { line -> line.rect to line.baseline } }
        val scroll = ScrollChapterLayout.fromPages(0, pages)
        val baselines = scroll.segments.flatMap { segment ->
            segment.content.lines.map { scroll.offsetOfPage(segment.pageIndex) + it.baseline }
        }
        assertEquals(8, baselines.size)
        baselines.zipWithNext().forEach { (before, after) -> assertEquals(40f, after - before, .001f) }
        val last = scroll.segments.last()
        assertEquals(last.content.lines.last().rect.bottom, last.extent, .001f)
        assertEquals(pages.joinToString("") { it.sourceText }, scroll.segments.joinToString("") { it.content.sourceText })
        assertEquals(original, pages.map { it.lines.map { line -> line.rect to line.baseline } })
    }

    @Test
    fun `关闭裁边保留三十像素完整作者行高`() = withPages(effect, trim = false) { _, pages ->
        val page = pages.single()
        assertEquals(0f, page.tailTextTrim)
        assertEquals(30f, page.lines.single().rect.height)
        assertEquals(30f, page.flowExtent)
        assertEquals(30f, ScrollChapterLayout.fromPages(0, pages).extent)
    }

    @Test
    fun `真实尾padding盒高和后继留白清零裁边后不再扣减`() {
        val fixtures = listOf(
            effect.copy(css = effect.css + "p { padding-bottom:7px }") to 37f,
            effect.copy(css = effect.css + "p { height:40px }") to 40f,
            effect.copy(body = effect.body + "<div style='height:7px'></div>") to 31.421875f,
        )
        for ((fixture, expected) in fixtures) withPages(fixture) { _, pages ->
            val page = pages.single()
            assertEquals(0f, page.tailTextTrim)
            assertEquals(expected, page.flowExtent, .001f)
            assertEquals(expected, ScrollChapterLayout.fromPages(0, pages).extent, .001f)
        }
    }

    private fun assertEffectGeometry(page: ReaderPage) {
        assertTrue(page.paintGroups.isNotEmpty())
        assertEquals(19f, page.lines.single().rect.bottom, .001f)
        assertEquals(5.578125f, page.lines.single().textTopTrim, .001f)
        assertEquals(5.421875f, page.tailTextTrim, .001f)
        assertEquals(24.421875f, page.flowExtent, .001f)
    }

    private data class Fixture(val body: String, val css: String, val fixed: Boolean = false)

    private fun withPages(fixture: Fixture, size: IntSize = IntSize(300, 180), trim: Boolean = true,
        test: (ChapterLayoutContract, List<ReaderPage>) -> Unit) {
        val entries = progressBookEntries(listOf(fixture.body), fixture.css).toMutableMap()
        if (fixture.fixed) entries["META-INF/duokan-extension.xml"] =
            "<duokan-extension><display-options><layout>fixed-page</layout></display-options></duokan-extension>".encodeToByteArray()
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseFontSize = 16f, baseLineHeight = null, loadResource = book::readResource)
            for (contract in ChapterLayoutContract.entries) {
                val pages = paginateChapterWithImageMetadata(chapter, styled.root, size.width, size.height, measurer,
                    trimTextEdges = trim, checkCancellation = {}, layoutContract = contract)
                test(contract, pages)
            }
        }
    }
}
