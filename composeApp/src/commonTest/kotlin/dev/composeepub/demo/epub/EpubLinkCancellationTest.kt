package dev.composeepub.demo.epub

import dev.composeepub.demo.position.ChapterCfiIndex
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class EpubLinkCancellationTest {
    @Test
    fun `跨章注释的解析工作量不随回链正文增长`() {
        fun checks(extra: String): Int {
            var count = 0
            withBook(
                "<a id='ref' href='notes.xhtml#note_1'>[1]</a>$extra",
                "<p class='kindle-cn-note'><a id='note_1' href='main.xhtml#ref'>[1]</a>原版注</p>",
            ) { book ->
                val chapter = book.loadChapter(0)
                val link = chapter.links.single()
                val result = book.resolveLinkWithCancellation(chapter, link) { count++ }
                assertEquals("原版注", result.footnote?.text)
            }
            return count
        }
        assertEquals(checks(""), checks("<p>正文</p>".repeat(256)))
    }

    @Test
    fun `已命中链接的取消入口与公开入口载荷等值且完成后不保留回调`() = withBook(
        "<p><a role='doc-noteref' href='notes.xhtml#n'>注</a></p>" +
            "<span data-wr-footernote='&lt;p&gt;直接注文&lt;/p&gt;'>直</span>" +
            "<a href='https://example.org'>外链</a>",
        "<aside id='n' role='doc-footnote'><p>正文😀<img src='note.png'/></p>" +
            "<a role='doc-backlink' href='main.xhtml'>回链</a></aside>",
    ) { book ->
        val chapter = book.loadChapter(0)
        val root = chapter.root
        for (reference in chapter.links) {
            val expected = book.resolveLink(chapter, reference.sourcePath)
            var checks = 0
            val actual = book.resolveLinkWithCancellation(chapter, reference) { checks++ }
            assertEquals(expected, actual)
            val completed = checks
            actual.footnote?.let { note ->
                assertTrue(note.root.children.isNotEmpty())
                assertTrue(!note.text.contains("回链"))
                note.imagePaths.forEach { assertEquals("OPS/note.png", it) }
            }
            assertEquals(root, chapter.root)
            assertEquals(completed, checks)
        }
    }

    @Test
    fun `非spine目标文档在DOM准备中取消并保留异常与重试结果`() = withBook(
        "<a role='doc-noteref' href='notes.xhtml#n'>注</a>",
        "<aside id='n' role='doc-footnote'>" + (0 until 512).joinToString("") { "<p>第${it}段😀</p>" } + "</aside>",
    ) { book ->
        val chapter = book.loadChapter(0)
        val expected = assertNotNull(book.linkedDocument(chapter, "notes.xhtml#n"))
        var work = 0
        assertEquals(expected, book.linkedDocument(chapter, "notes.xhtml#n") { work++ })
        assertTrue(work > 512)
        val limit = work / 2
        var checks = 0
        val cancelled = CancellationException("目标文档取消")
        assertSame(cancelled, assertFailsWith<CancellationException> {
            book.linkedDocument(chapter, "notes.xhtml#n") { if (++checks == limit) throw cancelled }
        })
        assertEquals(limit, checks)
        assertEquals(expected, book.linkedDocument(chapter, "notes.xhtml#n"))
    }

    @Test
    fun `同章长脚注在过滤与文本图片提取期间可取消并重试`() = withBook(
        "<a role='doc-noteref' href='#n'>注</a><aside id='n' role='doc-footnote'>" +
            (0 until 512).joinToString("") { "<p>注文${it}<img src='note.png'/></p>" } +
            "<a role='doc-backlink' href='#back'>回链</a></aside>",
    ) { book ->
        val chapter = book.loadChapter(0)
        val reference = chapter.links.first()
        var work = 0
        val expected = book.resolveLinkWithCancellation(chapter, reference) { work++ }
        assertTrue(work > 3_000)
        for (limit in listOf(work / 4, work / 2, work * 3 / 4)) {
            var checks = 0
            val cancelled = CancellationException("脚注载荷取消")
            assertSame(cancelled, assertFailsWith<CancellationException> {
                book.resolveLinkWithCancellation(chapter, reference) { if (++checks == limit) throw cancelled }
            })
            assertEquals(limit, checks)
        }
        assertEquals(expected, book.resolveLinkWithCancellation(chapter, reference) {})
        assertEquals(listOf("OPS/note.png"), expected.footnote?.imagePaths)
        assertEquals(512, assertNotNull(expected.footnote).text.lines().size)
        assertNotNull(ChapterCfiIndex(chapter).resolve(assertNotNull(expected.destination?.cfi)))
    }

    @Test
    fun `属性HTML脚注在解析期间可取消且不污染原始属性`() {
        val markup = (0 until 512).joinToString("") { "<p>正文${it}<img src='note.png'/></p>" }
        val escaped = markup.replace("<", "&lt;").replace(">", "&gt;")
        withBook("<span data-wr-footernote=\"$escaped\">注</span>") { book ->
            val chapter = book.loadChapter(0)
            val reference = chapter.links.single()
            val original = chapter.root
            var work = 0
            val expected = book.resolveLinkWithCancellation(chapter, reference) { work++ }
            val limit = work / 2
            var checks = 0
            val cancelled = CancellationException("属性HTML取消")
            assertSame(cancelled, assertFailsWith<CancellationException> {
                book.resolveLinkWithCancellation(chapter, reference) { if (++checks == limit) throw cancelled }
            })
            assertEquals(limit, checks)
            assertEquals(original, chapter.root)
            assertEquals(expected, book.resolveLinkWithCancellation(chapter, reference) {})
            assertNull(expected.destination)
        }
    }

    @Test
    fun `目标片段遍历支持取消且保留ID优先与命名锚点回退`() = withBook(
        "<a name='target'>命名锚点</a>" + "<span>普通</span>".repeat(512) + "<p id='target'>目标</p>",
    ) { book ->
        val chapter = book.loadChapter(0)
        val expected = chapter.resolveFragment("target")
        val cfi = ChapterCfiIndex(chapter)
        var checks = 0
        val cancelled = CancellationException("片段扫描取消")
        assertSame(cancelled, assertFailsWith<CancellationException> {
            cfi.cfiForFragmentWithCancellation("target") { if (++checks == 256) throw cancelled }
        })
        assertEquals(256, checks)
        val actual = cfi.cfiForFragmentWithCancellation("target") {}
        assertEquals(expected, cfi.resolve(assertNotNull(actual))?.sourcePath)
    }

    private fun withBook(body: String, notes: String = "", test: (EpubBook) -> Unit) {
        val entries = mapOf(
            "OPS/book.opf" to "<package><manifest>" +
                "<item id='main' href='main.xhtml' media-type='application/xhtml+xml'/>" +
                "<item id='notes' href='notes.xhtml' media-type='application/xhtml+xml'/>" +
                "</manifest><spine><itemref idref='main'/></spine></package>",
            "OPS/main.xhtml" to "<html><body>$body</body></html>",
            "OPS/notes.xhtml" to "<html><body>$notes</body></html>",
        )
        withEpubBook(entries.mapValues { it.value.encodeToByteArray() }, test = test)
    }
}
