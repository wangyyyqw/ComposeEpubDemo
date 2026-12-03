package dev.composeepub.demo.search

import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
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

    private fun projection(body: String, test: (ChapterSearchText, EpubBook) -> Unit) {
        val entries = progressBookEntries(listOf(body))
        withEpubBook(entries) { book ->
            test(ChapterSearchText(book.loadChapter(0), entries.getValue("OPS/chapter0.xhtml").decodeToString()), book)
        }
    }
}
