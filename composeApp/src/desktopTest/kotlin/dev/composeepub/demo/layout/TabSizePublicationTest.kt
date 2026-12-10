package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 固定 Flutter 的正式 expandTabs 合同；真实 ZIP 经既有分页入口消费。 */
class TabSizePublicationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val reset = "html,body,p,table,td{margin:0;padding:0}body{font:16px monospace;line-height:24px}table{border-spacing:0}"

    @Test
    fun `纯文本tab按制表位展开且硬换行清零原文只消费一次`() {
        for (contract in ChapterLayoutContract.entries) {
            val source = "a\tb\nc\td"
            val f = fixture("<p>$source</p>", "p{white-space:pre-wrap;tab-size:4}", contract)
            assertEquals("a   b\nc   d", visible(f.pages.flatMap { it.lines }), contract.name)
            assertEquals(source, f.pages.joinToString("") { it.sourceText })
            assertEquals(source.length, f.pages.last().endOffset)
            assertTabSource(f, 1)
            assertTabSource(f, 5)
        }
    }

    @Test
    fun `tab测量使用当前硬行实际字宽并先完成整段大小写转换`() {
        val f = fixture("<p>iii\tW\nWWW\ti</p>",
            "p{font-family:serif;white-space:pre;tab-size:4;text-transform:uppercase}")
        val display = visible(f.pages.flatMap { it.lines })
        val reference = fixture("<p>III</p>", "p{font-family:serif;white-space:pre}")
        val prefix = reference.pages.single().lines.single().rect.width
        val space = fixture("<p>x x</p>", "p{font-family:serif;white-space:pre}").pages.single().lines.single()
            .textLayout.getBoundingBox(1).width
        val spaces = kotlin.math.max(1, kotlin.math.round(((kotlin.math.floor(prefix / (4 * space) + 1e-9) + 1) * 4 * space - prefix) / space).toInt())
        assertEquals("III" + " ".repeat(spaces) + "W", display.substringBefore('\n'))
        assertEquals("iii\tW\nWWW\ti", f.pages.joinToString("") { it.sourceText })
    }

    @Test
    fun `tab整数em夹值与非法零继承由真实CSS消费`() {
        for ((value, size) in listOf("2" to 2, "3.6em" to 4, ".1em" to 1, "99" to 64, "2147483648" to 64,
            "0" to 3, "-1" to 3, "2px" to 3, "+4em" to 3, "4 em" to 3, "1e1em" to 3,
            "initial" to 8, "inherit" to 3, "unset" to 3)) {
            val f = fixture("<div><p>a\tb</p></div>", "div{tab-size:3}p{white-space:pre;tab-size:$value}", width = 1000)
            assertEquals("a" + " ".repeat((size - 1).coerceAtLeast(1)) + "b", visible(f.pages.flatMap { it.lines }), value)
        }
    }

    @Test
    fun `带原始行内标记不展开tab且折叠空白保持原合同`() {
        for (body in listOf("a<span style='color:red'>\t</span>b", "<span style='font-size:16px'>a\tb</span>", "<em>a\tb</em>")) {
            val f = fixture("<p>$body</p>", "p{white-space:pre-wrap;tab-size:4}")
            assertEquals("a\tb", visible(f.pages.flatMap { it.lines }))
            assertEquals("a\tb", f.pages.joinToString("") { it.sourceText })
        }
        for (body in listOf("a<span>\t</span>b", "<span>a\tb</span>")) {
            val f = fixture("<p>$body</p>", "p{white-space:pre-wrap;tab-size:4}")
            assertEquals("a   b", visible(f.pages.flatMap { it.lines }))
            assertEquals("a\tb", f.pages.joinToString("") { it.sourceText })
        }
        for (space in listOf("normal", "nowrap", "pre-line")) {
            val f = fixture("<p>a\tb</p>", "p{white-space:$space;tab-size:4}")
            assertEquals("a b", visible(f.pages.flatMap { it.lines }))
            assertEquals("a b", f.pages.joinToString("") { it.sourceText })
        }
    }

    @Test
    fun `pre-line换行前折叠空白与公共原文坐标一致`() {
        for ((body, endOffset) in listOf("<p>甲  \n乙</p>" to 5, "<p>甲 <span> </span>\n乙</p>" to 2)) {
            val f = fixture(body, "p{white-space:pre-line}")
            val expected = "甲 \n乙"
            assertEquals(expected, visible(f.pages.flatMap { it.lines }), body)
            assertEquals(expected, f.pages.joinToString("") { it.sourceText }, body)
            assertEquals(expected, ChapterTextCoordinates(f.chapter, styleChapter(f.chapter)).text, body)
            val cfi = ChapterCfiIndex(f.chapter)
            assertEquals(endOffset, assertNotNull(cfi.resolve(assertNotNull(f.pages.single().endCfi))).offset, body)
        }
    }

    @Test
    fun `保留空白段首换行按Flutter丢弃且来源从下一码元开始`() {
        for (mode in listOf("pre-line", "pre-wrap")) {
            val f = fixture("<p>\n甲</p>", "p{white-space:$mode}")
            assertEquals("甲", visible(f.pages.flatMap { it.lines }), mode)
            assertEquals("甲", f.pages.joinToString("") { it.sourceText }, mode)
            assertEquals("甲", ChapterTextCoordinates(f.chapter, styleChapter(f.chapter)).text, mode)
            assertEquals(1, f.pages.single().lines.size, mode)
            val cfi = ChapterCfiIndex(f.chapter)
            assertEquals(1, assertNotNull(cfi.resolve(assertNotNull(f.pages.single().firstCfi))).offset, mode)
            assertEquals(2, assertNotNull(cfi.resolve(assertNotNull(f.pages.single().endCfi))).offset, mode)
        }
    }

    @Test
    fun `多页tab代理对命中选区及页和滚动索引共享真实来源`() {
        val source = (0..7).joinToString("\n") { "a\t😀Z$it" }
        for (contract in ChapterLayoutContract.entries) {
            val f = fixture("<p>$source</p>", "p{white-space:pre-wrap;tab-size:4}", contract, height = 48)
            assertTrue(f.pages.size > 1)
            assertEquals(source, f.pages.joinToString("") { it.sourceText })
            val cfi = ChapterCfiIndex(f.chapter)
            val pageIndex = ChapterPageIndex(f.chapter, f.pages)
            val scroll = ChapterScrollIndex(f.chapter, ScrollChapterLayout.fromPages(0, f.pages))
            for (page in f.pages) for (line in page.lines) for (run in line.sourceRuns) {
                val target = assertNotNull(cfi.pointAt(run.domPath, run.domStart))
                assertEquals(f.pages.indexOfFirst { p -> p.lines.any { l -> l.sourceRuns.any { r ->
                    r.domPath == run.domPath && run.domStart in r.domStart until r.domEnd
                } } }, pageIndex.pageForCfi(target))
                assertNotNull(scroll.positionForCfi(target))
            }
            for (index in source.indices.filter { source[it] == '\t' }) assertTabSource(f, index)
            for (index in source.indices.filter { source[it].isHighSurrogate() }) {
                val page = f.pages.first { it.boundsForRange(index, index + 2).isNotEmpty() }
                val high = page.boundsForRange(index, index + 1)
                assertEquals(high, page.boundsForRange(index + 1, index + 2))
                assertEquals(index, assertNotNull(page.hitTest(high.first().center, cfi)).offset)
            }
        }
    }

    @Test
    fun `窄页扩长tab跨软行仍恰好消费一个来源且首次覆盖页可定位`() {
        val source = "A\tB\nC\tD"
        val f = fixture("<p>$source</p>", "p{white-space:pre-wrap;tab-size:16}", width = 35, height = 24)
        assertEquals(source, f.pages.joinToString("") { it.sourceText })
        assertEquals("A" + " ".repeat(15) + "B\nC" + " ".repeat(15) + "D", visible(f.pages.flatMap { it.lines }))
        val index = ChapterPageIndex(f.chapter, f.pages)
        val cfi = ChapterCfiIndex(f.chapter)
        val path = f.pages.first().lines.first().sourceRuns.first().domPath
        for (offset in source.indices.filter { source[it] != '\n' }) {
            val first = f.pages.indexOfFirst { page -> page.lines.any { line -> line.sourceRuns.any { run ->
                offset in run.firstOffset until run.endOffset
            } } }
            assertEquals(first, index.pageForCfi(assertNotNull(cfi.pointAt(path, offset))))
        }
    }

    @Test
    fun `表格与竖排复用展开文本和原文映射`() {
        for ((body, css) in listOf(
            "<table><tr><td>a\tb</td></tr></table>" to "td{white-space:pre;tab-size:4}",
            "<p>a\tb</p>" to "p{white-space:pre-wrap;tab-size:4;writing-mode:vertical-rl}",
        )) {
            val f = fixture(body, css)
            val lines = f.pages.flatMap { it.lines + it.tableLines }
            assertEquals("a   b", visible(lines))
            assertEquals("a\tb", f.pages.joinToString("") { it.sourceText })
            assertTabSource(f, 1)
            val reference = fixture(body.replace("\t", "   "), css)
            assertEquals(reference.pages.map { page -> (page.lines + page.tableLines).map { it.rect } },
                f.pages.map { page -> (page.lines + page.tableLines).map { it.rect } })
        }
    }

    @Test
    fun `首字下沉续片按原布局推进且不重复展开tab`() {
        val source = "Ab\tcd efghijklmnopqrstuvwxyz"
        val f = fixture("<p>$source</p>", "p{white-space:pre-wrap;tab-size:4;initial-letter:2}", width = 160)
        assertEquals("Ab  cd efghijklmnopqrstuvwxyz", visible(f.pages.flatMap { it.lines }))
        assertEquals(source, f.pages.joinToString("") { it.sourceText })
        assertTabSource(f, 2)
    }

    private data class Fixture(val chapter: EpubChapter, val pages: List<ReaderPage>)

    private fun fixture(body: String, css: String, contract: ChapterLayoutContract = ChapterLayoutContract.FrozenPublication,
        width: Int = 400, height: Int = 400): Fixture {
        var result: Fixture? = null
        withEpubBook(progressBookEntries(listOf(body), reset + css)) { book ->
            val chapter = book.loadChapter(0)
            result = Fixture(chapter, paginateChapterWithImageMetadata(chapter, styleChapter(chapter, baseLineHeight = null),
                width, height, measurer, trimTextEdges = false, checkCancellation = {},
                imageMetadataFor = { book.probeImageResource(it) }, layoutContract = contract))
        }
        return assertNotNull(result)
    }

    private fun visible(lines: List<ReaderLine>): String = lines.joinToString("") {
        it.textLayout.layoutInput.text.text.substring(it.layoutStart, it.layoutEnd)
    }

    private fun assertTabSource(f: Fixture, offset: Int) {
        val cfi = ChapterCfiIndex(f.chapter)
        val page = f.pages.first { it.boundsForRange(offset, offset + 1).isNotEmpty() }
        val bounds = page.boundsForRange(offset, offset + 1)
        assertTrue(bounds.size >= 1)
        for (rect in bounds) {
            val hit = assertNotNull(page.hitTest(rect.center, cfi))
            assertEquals(offset, hit.offset)
            assertEquals(hit.point, cfi.resolve(assertNotNull(hit.cfi)))
        }
    }
}
