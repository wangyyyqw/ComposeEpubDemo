package dev.composeepub.demo.position

import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.css.ChapterStyleOptions
import dev.composeepub.demo.css.prepareStyles
import dev.composeepub.demo.epub.ChapterDocumentIndex
import dev.composeepub.demo.epub.EpubChildReads
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.linkCancellationBookEntries
import dev.composeepub.demo.epub.withEpubBook
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ChapterLinkIndexTest {
    @Test
    fun `冷章节完成后首次及反复命中不读DOM且公开lazy仍独立完整`() {
        val count = 512
        val body = "<p id='body'>正文😀</p><div id='observed'>" + (0 until count).joinToString("") {
            "<a role='doc-noteref' href='#n$it'><span>注$it</span></a>"
        } + "</div><aside id='n0' role='doc-footnote'>定义</aside>"
        withEpubBook(linkCancellationBookEntries(body)) { book ->
            val expected = book.loadChapter(0).links
            val cold = book.loadChapter(0)
            val styled = prepareChapterStyles(cold).root
            val reads = EpubChildReads(Int.MAX_VALUE)
            val chapter = reads.observe(cold, "observed")
            val bodyPath = chapter.resolveFragment("body") + 0
            var completed = false
            var checks = 0
            val coordinates = ChapterTextCoordinates.prepareWithCancellation(chapter, styled) {
                check(!completed)
                checks++
            }
            completed = true
            val preparedReads = reads.visits
            val preparedChecks = checks
            repeat(2) {
                for (link in expected) {
                    assertEquals(link, coordinates.nearestLink(link.sourcePath))
                    assertEquals(link, coordinates.nearestLink(link.sourcePath + listOf(0, 0)))
                }
                assertNull(coordinates.nearestLink(bodyPath))
                assertNull(coordinates.nearestLink(emptyList()))
            }
            assertEquals(preparedReads, reads.visits, "首次及后续命中不能遍历 DOM 或触发公开 lazy")
            assertEquals(expected, chapter.links)
            assertTrue(reads.visits > preparedReads, "完成准备不应提前写入公开链接 lazy")
            assertEquals(preparedChecks, checks, "完成的链接索引不能持有准备回调")
        }
    }

    @Test
    fun `最近祖先保留嵌套属性脚注普通链接尾注回链与忽略节点语义`() = withEpubBook(
        linkCancellationBookEntries(
            "<span data-wr-footernote='外层注'><i>外层文字</i>" +
                "<a href='other.xhtml'><b>内层链接</b><span data-wr-footernote='内层注'>内注</span></a></span>" +
                "<a role='doc-endnote' href='#en'><em>尾注</em></a>" +
                "<a role='doc-backlink' href='#back'><strong>回链</strong></a>" +
                "<span data-wr-footernote='file:note.png'>图片注</span>" +
                "<noscript><a href='#ignored'>忽略</a></noscript><p>普通正文</p>",
        ),
    ) { book ->
        val chapter = book.loadChapter(0)
        val links = chapter.links.associateBy { it.sourcePath }
        assertEquals(6, links.size)
        val coordinates = ChapterTextCoordinates(chapter, prepareChapterStyles(chapter).root)
        fun visit(node: EpubNode, path: List<Int>) {
            val expected = (path.size downTo 1).firstNotNullOfOrNull { links[path.take(it)] }
            assertEquals(expected, coordinates.nearestLink(path), "原始 DOM 路径 $path")
            if (node is EpubElement) node.children.forEachIndexed { index, child -> visit(child, path + index) }
        }
        visit(chapter.root, emptyList())
    }

    @Test
    fun `链接索引在扫描完成后的映射期间取消且不发布半对象并可重试`() {
        val count = 512
        val body = "<div id='observed'>" + (0 until count).joinToString("") {
            "<a href='#n$it'>$it</a>"
        } + "</div>"
        withEpubBook(linkCancellationBookEntries(body)) { book ->
            val expectedChapter = book.loadChapter(0)
            val expected = ChapterTextCoordinates(expectedChapter, prepareChapterStyles(expectedChapter).root)
            val cold = book.loadChapter(0)
            val styled = prepareChapterStyles(cold).root
            val reads = EpubChildReads(Int.MAX_VALUE)
            val chapter = reads.observe(cold, "observed")
            val cancellation = CancellationException("链接映射取消")
            var afterScan = 0
            var result: ChapterTextCoordinates? = null
            assertSame(cancellation, assertFailsWith<CancellationException> {
                result = ChapterTextCoordinates.prepareWithCancellation(chapter, styled) {
                    if (reads.visits == count && ++afterScan == count / 2) throw cancellation
                }
            })
            assertNull(result)
            assertEquals(count, reads.visits, "取消必须发生在首次扫描完成后、注释定义再次遍历前")
            val retried = ChapterTextCoordinates.prepareWithCancellation(chapter, styled) {}
            assertEquals(expected.text, retried.text)
            assertEquals(expected.estimatedBytes, retried.estimatedBytes)
            for (link in expectedChapter.links) assertEquals(link, retried.nearestLink(link.sourcePath))
            assertEquals(expectedChapter.links, chapter.links)
        }
    }

    @Test
    fun `受管估值包含链接索引保留的字符串载荷`() {
        fun prepare(href: String): ChapterTextCoordinates {
            var result: ChapterTextCoordinates? = null
            withEpubBook(linkCancellationBookEntries("<a href='$href'>相同正文</a>")) { book ->
                val chapter = book.loadChapter(0)
                result = ChapterTextCoordinates(chapter, prepareChapterStyles(chapter).root)
            }
            return assertNotNull(result)
        }
        val short = prepare("#a")
        val long = prepare("#" + "a".repeat(1025))
        assertEquals(short.text, long.text)
        assertEquals(2048L, long.estimatedBytes - short.estimatedBytes)
    }

    @Test
    fun 正文和坐标共享链接和脚注索引时无需再次扫描原树() {
        val count = 512
        val body = "<div id='observed'>" + "<a class='duokan-footnote' href='#note'>注</a>".repeat(count) +
            "</div><aside id='note' class='duokan-footnote-content'>注文</aside>"
        withEpubBook(linkCancellationBookEntries(body)) { book ->
            val reads = EpubChildReads(Int.MAX_VALUE)
            val chapter = reads.observe(book.loadChapter(0), "observed")
            val index = ChapterDocumentIndex(chapter, {})
            val styled = index.prepareStyles(ChapterStyleOptions(), book::readResource, {})
            val before = reads.visits
            val shared = ChapterTextCoordinates.prepareWithCancellation(index, styled.root) {}
            assertEquals(before, reads.visits)
            val separate = ChapterTextCoordinates.prepareWithCancellation(chapter, styled.root) {}
            assertEquals(2 * count, reads.visits - before)
            assertEquals(separate.text, shared.text)
            assertFalse("注文" in shared.text)
            assertEquals(separate.estimatedBytes, shared.estimatedBytes)
            assertEquals(count, index.linksByPath.size)
            for (link in chapter.links) assertEquals(link, shared.nearestLink(link.sourcePath))
        }
    }
}
