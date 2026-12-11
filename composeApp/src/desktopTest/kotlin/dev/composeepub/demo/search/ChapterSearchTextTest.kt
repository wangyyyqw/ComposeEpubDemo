package dev.composeepub.demo.search

import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChapterSearchTextTest {
    @Test
    fun `冻结轻扫块换行实体空白与隐藏文字均保留且排除脚本头注释`() = projection(
        "<div>  A&nbsp; \t<b>B</b><!--忽略--><br/>C</div><p style=\"display:none\">隐藏&amp;&#x1F600;</p>" +
            "<script>不要搜索</script><table><tr><td>D</td><td>E</td></tr></table>",
    ) { text, _ ->
        assertEquals("A B\nC\n隐藏&😀\nD\nE", text.text)
        assertNotNull(text.find("隐藏&😀", 0, "").single().sources)
        assertEquals(emptyList(), text.find("不要搜索", 0, ""))
    }

    @Test
    fun `跨DOM匹配与尾部重复词保持真实文本节点UTF16身份`() = projection(
        "<p>lead<b>A</b><i>B</i>tail tail</p>",
    ) { text, _ ->
        val across = assertNotNull(text.find("ABtail", 0, "").single().sources)
        assertEquals(listOf(1, 0, 1, 0), across.first().start.sourcePath)
        assertEquals(3, across.size)
        val repeated = text.find("tail", 0, "")
        assertEquals(listOf(6, 11), repeated.map { it.charOffset })
        assertEquals(listOf(DocumentPoint(listOf(1, 0, 3), 0), DocumentPoint(listOf(1, 0, 3), 5)),
            repeated.map { assertNotNull(it.sources).first().start })
        assertNull(text.verifiedSources(repeated.first().copy(charOffset = 1)))
    }

    @Test
    fun `表格块间换行不伪造偏移折叠空格保留多个原文来源`() = projection(
        "<table><tr><td>one <b> two</b></td><td>three</td></tr></table>",
    ) { text, _ ->
        assertEquals("one two\nthree", text.text)
        val hit = text.find("two\nthree", 0, "").single()
        val source = assertNotNull(hit.sources)
        assertEquals(DocumentPoint(listOf(1, 0, 0, 0, 1, 0), 1), source.first().start)
        assertEquals(DocumentPoint(listOf(1, 0, 0, 1, 0), 5), source.last().end)
        val space = assertNotNull(text.find("e t", 0, "").single().sources)
        assertTrue(space.any { it.start.sourcePath == listOf(1, 0, 0, 0, 0) && it.end.offset == 4 })
        assertTrue(space.any { it.start.sourcePath == listOf(1, 0, 0, 0, 1, 0) && it.start.offset == 0 })
    }

    @Test
    fun `非重叠区分大小写超过200处不截断emoji及上下文不拆代理对`() = projection(
        "<p>aaaa AA ${"😀aa".repeat(240)}</p>",
    ) { text, _ ->
        val hits = text.find("aa", 0, "章")
        assertEquals(242, hits.size)
        assertEquals(listOf(0, 2), hits.take(2).map { it.charOffset })
        val emoji = text.find("😀aa", 0, "章")
        assertEquals(240, emoji.size)
        assertEquals(240, emoji.map { assertNotNull(it.sources).first().start.offset }.toSet().size)
        assertTrue(emoji.all { !it.context.first().isLowSurrogate() && !it.context.last().isHighSurrogate() })
        assertTrue(text.find("\uDE00", 0, "").isEmpty())
    }

    @Test
    fun `冻结未列名实体保留字面扫描但拒伪造解码后原文位置`() = projection(
        "<p>&copy; &amp; 尾部</p>",
    ) { text, _ ->
        assertEquals("&copy; & 尾部", text.text)
        assertNull(text.find("copy", 0, "").single().sources)
        assertNotNull(text.find("尾部", 0, "").single().sources)
    }

    @Test
    fun `原始CRLF孤立CR与数字实体CR保留轻扫语义并分别映射DOM`() = projection(
        "<p>A\r\nB\rC&#13;D</p>",
    ) { text, _ ->
        assertEquals("A\r\nB\rC\rD", text.text)
        val expected = mapOf("A\r\nB" to 0, "B\rC" to 2, "C\rD" to 4, "D" to 6)
        for ((query, offset) in expected) {
            val hit = text.find(query, 0, "").single()
            assertEquals(DocumentPoint(listOf(1, 0, 0), offset), assertNotNull(hit.sources).first().start, query)
            assertNotNull(text.verifiedSources(hit), query)
        }
    }

    @Test
    fun `同节点数字实体恢复后轻扫字面命中与后续文本仍有真实来源CFI`() = projection(
        "<p>A&#x110000;B|&#65;|&#xD800;|&#0;|&#x80;|&amp;#x110000;|尾部</p>",
    ) { text, book ->
        assertEquals("A&#x110000;B|A|\ud800|\u0000|\u0080|&#x110000;|尾部", text.text)
        val cfi = ChapterCfiIndex(book.loadChapter(0))
        for (query in listOf("A&#x110000;B", "&#x110000;", "\ud800", "\u0000", "\u0080", "尾部")) {
            for (hit in text.find(query, 0, "")) {
                val sources = assertNotNull(hit.sources, query)
                assertEquals(sources, text.verifiedSources(hit), query)
                for (range in sources) {
                    assertEquals(range.start, cfi.resolve(assertNotNull(cfi.pointAt(range.start.sourcePath, range.start.offset))))
                    assertEquals(range.end, cfi.resolve(assertNotNull(cfi.pointAt(range.end.sourcePath, range.end.offset))))
                }
            }
            assertTrue(text.find(query, 0, "").isNotEmpty(), query)
        }
    }

    @Test
    fun `未知实体扫描字面保持保守但后续正文可恢复来源`() = projection(
        "<p>A&#x110000;B|&fooBar;|后文</p>",
    ) { text, book ->
        assertEquals("A&#x110000;B|&fooBar;|后文", text.text)
        assertNull(text.find("fooBar", 0, "").single().sources)
        val hit = text.find("后文", 0, "").single()
        val sources = assertNotNull(hit.sources)
        assertEquals(sources, text.verifiedSources(hit))
        val cfi = ChapterCfiIndex(book.loadChapter(0))
        assertEquals(sources.first().start, cfi.resolve(assertNotNull(cfi.pointAt(sources.first().start.sourcePath, sources.first().start.offset))))
    }

    @Test
    fun `缺分号实体按字面扫描并保留混排文本的真实来源CFI`() = projection(
        "<p id='p'>A&copy B|N&nbsp O|C&fooBar;D|E&#x110000;F|G&amp;copy;H|I&copy;J|K&nbsp;L|尾😀</p>",
    ) { text, book ->
        assertEquals("A&copy B|N&nbsp O|C&fooBar;D|E&#x110000;F|G&copy;H|I&copy;J|K L|尾😀", text.text)
        val chapter = book.loadChapter(0)
        val original = "A&copy B|N&nbsp O|C D|E&#x110000;F|G&copy;H|I©J|K\u00a0L|尾😀"
        val path = chapter.resolveFragment("p") + 0
        val cfi = ChapterCfiIndex(chapter)
        for (query in listOf("&copy B", "&nbsp O", "&#x110000;", "G&copy;H", "尾😀")) {
            val hit = text.find(query, 0, "").single()
            val sources = assertNotNull(hit.sources, query)
            assertEquals(sources, text.verifiedSources(hit), query)
            val start = original.indexOf(query)
            assertEquals(DocumentPoint(path, start), sources.first().start, query)
            assertEquals(DocumentPoint(path, start + query.length), sources.last().end, query)
            for (range in sources) {
                assertEquals(range.start, cfi.resolve(assertNotNull(cfi.pointAt(path, range.start.offset))))
                assertEquals(range.end, cfi.resolve(assertNotNull(cfi.pointAt(path, range.end.offset))))
            }
        }
        assertNull(text.find("fooBar", 0, "").single().sources)
        assertNull(text.find("I&copy;J", 0, "").single().sources)
        assertNotNull(text.find("K L", 0, "").single().sources)
    }

    private fun projection(body: String, test: (ChapterSearchText, EpubBook) -> Unit) {
        val entries = progressBookEntries(listOf(body))
        withEpubBook(entries) { book ->
            test(ChapterSearchText(book.loadChapter(0), entries.getValue("OPS/chapter0.xhtml").decodeToString()), book)
        }
    }
}
