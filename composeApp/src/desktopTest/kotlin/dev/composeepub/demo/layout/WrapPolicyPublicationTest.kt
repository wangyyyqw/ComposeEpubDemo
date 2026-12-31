package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 冻结正式软点只消费特定拉丁 token；公共 ZIP 入口同时保护显示与真实来源。 */
class WrapPolicyPublicationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val reset = "html,body,p,table,td{margin:0;padding:0}body{font:16px monospace;line-height:24px}" +
        "table{border-spacing:0}td{background:#ffeecc}"

    @Test
    fun 可选断点仅在需要换行时生效且跨页命中仍指向相邻文字() {
        val content = "<p>ABCD<wbr/><b>EFGHIJK</b></p>"
        val source = "ABCDEFGHIJK"
        for (contract in ChapterLayoutContract.entries) {
            val f = fixture(content, "", contract, width = 82, height = 24)
            assertEquals(listOf("ABCD", "EFGHIJK"), f.pages.map { it.sourceText })
            assertSource(f, source)
            val cfi = ChapterCfiIndex(f.chapter)
            for (offset in listOf(3, 4)) {
                val page = f.pages.first { it.boundsForRange(offset, offset + 1).isNotEmpty() }
                val rect = page.boundsForRange(offset, offset + 1).single()
                val hit = assertNotNull(page.hitTest(rect.center, cfi))
                assertEquals(offset, hit.offset)
                assertEquals(hit.point, cfi.resolve(assertNotNull(hit.cfi)))
            }
            assertEquals(1, lines(fixture(content, "", contract)).size)
            assertEquals(1, lines(fixture(content, "p{white-space:nowrap}", contract, width = 82)).size)
        }
    }

    @Test
    fun 表格与行内盒遵守可选断点且不额外占用原文() {
        val token = "ABCD<wbr/>EFGHIJK"
        val table = "<table><tr><td>$token</td></tr></table>"
        val card = "<p><span style='display:inline-block;width:82px'>$token</span></p>"
        for (html in listOf(table, card)) {
            val f = fixture(html, "table{table-layout:fixed;width:82px}")
            assertSource(f, "ABCDEFGHIJK")
            val page = f.pages.single()
            val before = page.boundsForRange(3, 4).single()
            val after = page.boundsForRange(4, 5).single()
            assertTrue(after.top > before.top, html)
        }
    }

    @Test
    fun 缩进首行保留词前断点且跨页命中仍指向原文() {
        val prefix = "012345678901 "
        val source = prefix + "A".repeat(80)
        val width = lines(fixture("<p>${"A".repeat(22)}</p>", "")).single().rect.width.toInt() + 24
        for (space in listOf("normal", "pre-wrap")) {
            val f = fixture("<p>$source</p>", "p{text-indent:24px;white-space:$space}", width = width, height = 48)
            val first = lines(f).first()
            assertEquals(prefix, first.textLayout.layoutInput.text.text.substring(first.layoutStart, first.layoutEnd))
            assertEquals(24f, first.rect.left, .01f)
            assertEquals(0f, lines(f)[1].rect.left, .01f)
            assertTrue(f.pages.size > 1)
            assertSource(f, source)
            assertEquals(source, visible(f))
            val cfi = ChapterCfiIndex(f.chapter)
            for (offset in listOf(prefix.length, f.pages[1].firstOffset, source.lastIndex)) {
                val page = f.pages.first { it.boundsForRange(offset, offset + 1).isNotEmpty() }
                val rect = page.boundsForRange(offset, offset + 1).single()
                val hit = assertNotNull(page.hitTest(rect.center, cfi))
                assertEquals(offset, hit.offset)
                assertEquals(hit.point, cfi.resolve(assertNotNull(hit.cfi)))
            }
        }
    }

    @Test
    fun 超长词在短前缀和任意断行模式下可用首行余宽且路径仍可拆行() {
        val word = "A".repeat(80)
        val prefix = "012345678901 "
        fun check(text: String, css: String) {
            val f = fixture("<p>$text</p>", "p{$css}", width = 240)
            val first = lines(f).first()
            assertTrue(first.textLayout.layoutInput.text.text.substring(first.layoutStart, first.layoutEnd).contains('A'), css)
            assertTrue(lines(f).all { it.rect.right <= 241f })
            assertSource(f, text)
        }
        check(prefix + word, "")
        check("X $word", "text-indent:24px")
        check(prefix + word, "text-indent:24px;overflow-wrap:anywhere")
        check(prefix + word + "/path", "text-indent:24px")
        val nowrap = fixture("<p>$prefix$word</p>", "p{text-indent:24px;white-space:nowrap}", width = 240)
        assertEquals(0f, lines(nowrap).single().rect.left, .01f)
        assertEquals(prefix + word, visible(nowrap))
    }

    @Test
    fun `三种anywhere仅向至少四码元拉丁token内部插点`() {
        val source = "abcd abc ab-cdef a’b2 éééé Ελληνικά 中文😀"
        val expected = "a\u200Bb\u200Bc\u200Bd abc ab-c\u200Bd\u200Be\u200Bf a\u200B’\u200Bb\u200B2 éééé Ελληνικά 中文😀"
        for (contract in ChapterLayoutContract.entries) for (policy in listOf(
            "word-break:break-all", "overflow-wrap:anywhere", "line-break:anywhere",
        )) {
            val f = fixture("<p>$source</p>", "p{white-space:pre;$policy}", contract)
            assertEquals(expected, visible(f), "$contract $policy")
            assertSource(f, source)
        }
    }

    @Test
    fun `break-word比较整内容宽且在超宽词前保留整词换行`() {
        val source = "X abcdefghij z\n  abcdefghij"
        val word = "a\u200Bb\u200Bc\u200Bd\u200Be\u200Bf\u200Bg\u200Bh\u200Bi\u200Bj"
        val f = fixture("<p>$source</p>", "p{white-space:pre-wrap;overflow-wrap:break-word}", width = 60)
        assertEquals("X \n$word z\n  $word", visible(f))
        assertSource(f, source)
        val fit = fixture("<p>X abcd</p>", "p{white-space:pre-wrap;overflow-wrap:break-word}", width = 60)
        assertEquals("X abcd", visible(fit))
        val hyphen = fixture("<p>abcd-efgh</p>", "p{overflow-wrap:break-word}", width = 60)
        assertEquals("abcd-efgh", visible(hyphen))
        val short = fixture("<p>X abc</p>", "p{overflow-wrap:break-word}", width = 10)
        assertEquals("X abc", visible(short), "没有任何有效软点时不提交短 token 的强制换行")
    }

    @Test
    fun `中日文两种连字符的放宽边界不进入原文字形和命中`() {
        for ((mark, language) in listOf("〜" to "lang='zh-Hant'", "゠" to "xml:lang='ja'")) {
            val source = "甲乙${mark}丁"
            for (mode in listOf("normal", "loose", "strict")) {
                val f = fixture("<div $language><p>$source</p></div>", "p{line-break:$mode;text-align:left}", width = 34)
                val fragments = lines(f).map { it.textLayout.layoutInput.text.text.substring(it.layoutStart, it.layoutEnd) }
                if (mode == "strict") {
                    assertTrue(fragments.size > 1 && fragments.drop(1).none { it.startsWith(mark) }, "$mode $fragments")
                } else {
                    assertEquals("甲乙", fragments.first(), "$mode $mark")
                    assertTrue(fragments[1].startsWith(mark), "$mode $fragments")
                }
                assertEquals(source, fragments.joinToString(""))
                assertSource(f, source)
                val page = f.pages.single()
                val cfi = ChapterCfiIndex(f.chapter)
                for (offset in source.indices) {
                    val rect = page.boundsForRange(offset, offset + 1).single()
                    val hit = assertNotNull(page.hitTest(rect.center, cfi))
                    assertEquals(offset, hit.offset)
                    assertEquals(hit.point, cfi.resolve(assertNotNull(hit.cfi)))
                }
            }
        }
    }

    @Test
    fun `内层非中日语言覆盖祖先且保留原生断点`() {
        fun fragments(mode: String): List<String> {
            val f = fixture("<div lang='zh'><p xml:lang='en'>甲乙〜丁</p></div>",
                "p{line-break:$mode;text-align:left}", width = 34)
            return lines(f).map { it.textLayout.layoutInput.text.text.substring(it.layoutStart, it.layoutEnd) }
        }
        assertEquals(fragments("strict"), fragments("normal"))
    }

    @Test
    fun `四种常态line-break同底层且pre与nowrap仍保硬换行`() {
        val source = "abcd 中文（天地），😀\nZ"
        val normal = fixture("<p>$source</p>", "p{white-space:pre-wrap}", width = 55)
        for (mode in listOf("auto", "loose", "normal", "strict")) {
            val f = fixture("<p>$source</p>", "p{white-space:pre-wrap;line-break:$mode}", width = 55)
            assertEquals(lines(normal).map { it.rect }, lines(f).map { it.rect }, mode)
            assertEquals(visible(normal), visible(f), mode)
        }
        val keep = fixture("<p>$source</p>", "p{white-space:pre-wrap;word-break:keep-all}", width = 55)
        assertEquals(lines(normal).map { it.rect }, lines(keep).map { it.rect }, "正式 keep-all 不另禁原生 CJK 断行")
        for (space in listOf("pre", "nowrap")) {
            val f = fixture("<p>X abcdefghij</p>", "p{white-space:$space;overflow-wrap:break-word}", width = 60)
            assertEquals(2, lines(f).size, space)
            assertEquals("X \na\u200Bb\u200Bc\u200Bd\u200Be\u200Bf\u200Bg\u200Bh\u200Bi\u200Bj", visible(f))
            assertSource(f, "X abcdefghij")
        }
    }

    @Test
    fun `CSS继承非法赢家旧名兜底与标准键优先均实际消费`() {
        val broken = "a\u200Bb\u200Bc\u200Bd"
        for (css in listOf(
            "div{word-break:break-all}", "div{overflow-wrap:anywhere}", "div{line-break:anywhere}",
            "p{word-wrap:anywhere}", "p{-webkit-line-break:anywhere}", "p{duokan-line-break:anywhere}",
            "p{word-break:break-all}p{word-break:inherit}div{word-break:break-all}",
            "p{word-break:break-all}p{word-break:unset}div{word-break:break-all}",
        )) assertEquals(broken, visible(fixture("<div><p>abcd</p></div>", css)), css)
        for (css in listOf(
            "p{word-break:break-all}p{word-break:invalid}",
            "p{overflow-wrap:anywhere}p{overflow-wrap:invalid}",
            "p{line-break:anywhere}p{line-break:invalid}",
            "p{word-wrap:anywhere!important;overflow-wrap:normal}",
            "p{overflow-wrap:normal;word-wrap:anywhere!important}",
            "p{word-wrap:anywhere;overflow-wrap:invalid}",
            "div{word-break:break-all}p{word-break:initial}",
        )) assertEquals("abcd", visible(fixture("<div><p>abcd</p></div>", css)), css)
    }

    @Test
    fun `tab变长与插点组合后跨页来源命中选区及双索引仍指向原文`() {
        val source = "a\tabcdefghij😀\nABCD\u00ADefgh"
        for (contract in ChapterLayoutContract.entries) {
            val f = fixture("<p>a\t<span style='color:red'>abcdefghij</span>😀<br/>ABCD\u00ADefgh</p>",
                "p{white-space:pre-wrap;tab-size:4;word-break:break-all}", contract, width = 40, height = 48)
            // 作者 run 禁用 tab 展开；冻结 _result.text 保原串，测量软点不进入真实行显示。
            assertTrue('\t' in visible(f))
            assertEquals(source, visible(f))
            assertTrue('\u200B' !in visible(f))
            assertTrue('\u00AD' in visible(f))
            assertSource(f, source)
            val cfi = ChapterCfiIndex(f.chapter)
            val index = ChapterPageIndex(f.chapter, f.pages)
            val scroll = ChapterScrollIndex(f.chapter, ScrollChapterLayout.fromPages(0, f.pages))
            for (page in f.pages) for (line in lines(page)) for (run in line.sourceRuns) {
                val point = assertNotNull(cfi.pointAt(run.domPath, run.domStart))
                assertNotNull(cfi.resolve(point))
                assertNotNull(scroll.positionForCfi(point))
                val first = f.pages.indexOfFirst { p -> lines(p).any { l -> l.sourceRuns.any { r ->
                    r.domPath == run.domPath && run.domStart in r.domStart until r.domEnd
                } } }
                assertEquals(first, index.pageForCfi(point))
            }
            for (offset in source.indices.filter { source[it].isLetter() || source[it].isHighSurrogate() }) {
                val page = f.pages.first { it.boundsForRange(offset, offset + 1).isNotEmpty() }
                val bounds = page.boundsForRange(offset, offset + 1)
                for (rect in bounds) assertEquals(offset, assertNotNull(page.hitTest(rect.center, cfi)).offset)
                if (source[offset].isHighSurrogate()) assertEquals(bounds, page.boundsForRange(offset + 1, offset + 2))
            }
        }
        val pure = fixture("<p>a\tabcdefghij</p>", "p{white-space:pre-wrap;tab-size:4;word-break:break-all}")
        assertEquals("a   a\u200Bb\u200Bc\u200Bd\u200Be\u200Bf\u200Bg\u200Bh\u200Bi\u200Bj", visible(pure))
        assertSource(pure, "a\tabcdefghij")
        val page = pure.pages.single()
        val index = ChapterCfiIndex(pure.chapter)
        for (offset in 0..11) for (rect in page.boundsForRange(offset, offset + 1)) {
            assertEquals(offset, assertNotNull(page.hitTest(rect.center, index)).offset)
        }
    }

    @Test
    fun `行内盒存在时整段软点直通但普通样式run仍可插点`() {
        val boxed = fixture("<p>abcd<span style='display:inline-block'>efgh</span>ijkl</p>", "p{word-break:break-all}")
        val parent = lines(boxed).first { '\uFFFC' in it.textLayout.layoutInput.text.text }
        assertTrue('\u200B' !in parent.textLayout.layoutInput.text.text)
        assertSource(boxed, "abcdefghijkl")
        val styled = fixture("<p>ab<span style='color:red'>cd</span></p>", "p{word-break:break-all}")
        assertEquals("a\u200Bb\u200Bc\u200Bd", visible(styled))
        assertSource(styled, "abcd")
    }

    @Test
    fun `通用min-content消费keep-all与anywhere且break-word不降低整词宽`() {
        val normal = intrinsic("天地玄黄", "")
        val keep = intrinsic("天地玄黄", "word-break:keep-all")
        assertTrue(keep.minimum > normal.minimum + 1f)
        assertEquals(keep.maximum, keep.minimum, 1f)
        val latin = intrinsic("abcdefghij", "")
        assertEquals(latin.minimum, intrinsic("abcdefghij", "overflow-wrap:break-word").minimum)
        for (policy in listOf("word-break:break-all", "overflow-wrap:anywhere", "line-break:anywhere")) {
            assertTrue(intrinsic("abcdefghij", policy).minimum < latin.minimum / 2, policy)
        }
    }

    @Test
    fun `表格近似仅消费break-all与overflow-anywhere且nowrap优先`() {
        val body = "<table><tr><td class='first'>abcdefghij</td><td>a a a a a a a a a a a a</td></tr></table>"
        fun width(policy: String): Float = fixture(body, "table{width:90px}.first{$policy}").pages.single().backgrounds.first().rect.width
        val normal = width("")
        for (policy in listOf("word-break:break-all", "overflow-wrap:anywhere")) assertTrue(width(policy) < normal - 1f, policy)
        for (policy in listOf("line-break:anywhere", "word-break:keep-all", "overflow-wrap:break-word")) assertEquals(normal, width(policy), .01f, policy)
        assertEquals(normal, width("word-break:break-all;white-space:nowrap"), .01f)
    }

    @Test
    fun `强制词前换行跨页时不增加来源或CFI且取消首行空白不吞原文`() {
        val source = "X abcdefghij\nY abcdefghij"
        for (contract in ChapterLayoutContract.entries) {
            val f = fixture("<p>$source</p>", "p{white-space:pre-wrap;overflow-wrap:break-word}", contract,
                width = 50, height = 24)
            assertSource(f, source)
            val cfi = ChapterCfiIndex(f.chapter)
            for (offset in source.indices.filter { source[it].isLetter() }) {
                val page = f.pages.first { it.boundsForRange(offset, offset + 1).isNotEmpty() }
                val rect = page.boundsForRange(offset, offset + 1).single()
                val hit = assertNotNull(page.hitTest(rect.center, cfi))
                assertEquals(offset, hit.offset)
                assertEquals(offset, hit.point.offset)
            }
        }
    }

    @Test
    fun `浮动续片按新宽准备断点且首字下沉不重复消费映射来源`() {
        val source = "Abcdefghij klmnopqrst uvwxyz"
        for (body in listOf("<span style='float:left;width:25px;height:50px'></span><p>$source</p>", "<p>$source</p>")) {
            val drop = if (body.startsWith("<p>")) ";initial-letter:2" else ""
            val f = fixture(body, "p{word-break:break-all$drop}", width = 100, height = 80)
            assertSource(f, source)
            val cfi = ChapterCfiIndex(f.chapter)
            for (offset in source.indices.filter { source[it].isLetter() }) {
                val page = f.pages.first { it.boundsForRange(offset, offset + 1).isNotEmpty() }
                for (rect in page.boundsForRange(offset, offset + 1)) {
                    assertEquals(offset, assertNotNull(page.hitTest(rect.center, cfi)).offset)
                }
            }
        }
    }

    @Test
    fun `竖排复用真实列长准备且插入软点没有竖向advance`() {
        val f = fixture("<p>abcdefghij</p>", "p{writing-mode:vertical-rl;line-break:anywhere}", width = 70, height = 60)
        assertSource(f, "abcdefghij")
        assertTrue(lines(f).all { '\u200B' in it.textLayout.layoutInput.text.text })
        assertEquals(10, lines(f).sumOf { it.verticalGlyphs.size })
        for (line in lines(f)) assertEquals(line.rect.height, line.verticalGlyphs.sumOf { it.rect.height.toDouble() }.toFloat(), .01f)
        val cfi = ChapterCfiIndex(f.chapter)
        for (offset in 0..9) {
            val page = f.pages.first { it.boundsForRange(offset, offset + 1).isNotEmpty() }
            val rect = page.boundsForRange(offset, offset + 1).single()
            assertEquals(offset, assertNotNull(page.hitTest(rect.center, cfi)).offset)
        }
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

    private fun intrinsic(text: String, css: String): IntrinsicWidths {
        var result: IntrinsicWidths? = null
        withEpubBook(progressBookEntries(listOf("<p>$text</p>"), reset + "p{$css}")) { book ->
            val chapter = book.loadChapter(0)
            fun find(element: StyledElement): StyledElement? = if (element.tag == "p") element
                else element.children.filterIsInstance<StyledElement>().firstNotNullOfOrNull(::find)
            val p = assertNotNull(find(styleChapter(chapter, baseLineHeight = null)))
            val layout = ParagraphLayout(measurer, ChapterCfiIndex(chapter), { null })
            val content = InlineContent(0)
            content.addText(text, layout.span(p.style, null), p.style.whiteSpace, listOf(0))
            result = layout.intrinsicWidths(assertNotNull(content.finish()), p.style)
        }
        return assertNotNull(result)
    }

    private fun lines(page: ReaderPage): List<ReaderLine> = page.lines + page.tableLines
    private fun lines(f: Fixture): List<ReaderLine> = f.pages.flatMap(::lines)
    private fun visible(f: Fixture): String = lines(f).joinToString("") {
        it.textLayout.layoutInput.text.text.substring(it.layoutStart, it.layoutEnd)
    }

    private fun assertSource(f: Fixture, expected: String) {
        assertEquals(expected, f.pages.joinToString("") { it.sourceText })
        assertEquals(expected.length, f.pages.last().endOffset)
        for (index in 1 until f.pages.size) assertEquals(f.pages[index - 1].endOffset, f.pages[index].firstOffset)
    }
}
