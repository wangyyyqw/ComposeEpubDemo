package dev.composeepub.demo.epub

import dev.composeepub.demo.css.prepareChapterStyles
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class EpubLinksCancellationTest {
    @Test
    fun `真实冷章节链接扫描到一半即取消且公开lazy随后完整重试`() {
        val count = 4096
        val body = (0 until count).joinToString("") { "<a epub:type='noteref' href='#n$it'><span>注$it</span></a>" }
        withEpubBook(linkCancellationBookEntries(body, "html { display:none }")) { book ->
            val expected = book.loadChapter(0).links
            val cold = book.loadChapter(0)
            prepareChapterStyles(cold)
            val reads = EpubChildReads(count / 2)
            val chapter = reads.observe(cold, "observed-body")
            val cancellation = CancellationException("首次链接扫描停止")
            var result: List<EpubLink>? = null
            assertSame(cancellation, assertFailsWith<CancellationException> {
                result = readEpubLinks(chapter) { if (reads.cancelled) throw cancellation }
            })
            assertNull(result, "不得返回半个链接列表")
            assertEquals(count / 2, reads.visits)
            assertTrue(reads.visits < count)
            val atCancellation = reads.visits
            assertEquals(expected, chapter.links)
            assertEquals(atCancellation + count, reads.visits, "取消提取不能填充公开lazy缓存")
            assertSame(chapter.links, chapter.links)
            assertEquals(atCancellation + count, reads.visits)
        }
    }

    @Test
    fun `单个链接的嵌套标签文字在一半取消且Unicode换行顺序不变`() {
        val count = 512
        val label = (0 until count).joinToString("") { "<span>😀 $it<br/>值</span>" }
        withEpubBook(linkCancellationBookEntries("<a id='observed-label' href='#note'>$label</a>")) { book ->
            val expected = book.loadChapter(0).links
            assertEquals((0 until count).joinToString("") { "😀 $it\n值" }, expected.single().label)
            val cold = book.loadChapter(0)
            prepareChapterStyles(cold)
            val reads = EpubChildReads(count / 2)
            val chapter = reads.observe(cold, "observed-label")
            val cancellation = CancellationException("链接标签文字停止")
            var result: List<EpubLink>? = null
            assertSame(cancellation, assertFailsWith<CancellationException> {
                result = readEpubLinks(chapter) { if (reads.cancelled) throw cancellation }
            })
            assertNull(result)
            assertEquals(count / 2, reads.visits, "不能等全部标签文字收集后才观察取消")
            assertEquals(expected, chapter.links)
        }
    }

    @Test
    fun `空回调保留全部链接语义且完成列表和公开lazy不保留准备回调`() {
        val body = "<a epub:type='noteref' href=' #n1 '><span>注😀&#160; A</span><br/><em>下一行</em>" +
            "<span role='doc-backlink'>↩</span><script>DROP</script></a>" +
            "<a epub:type='endnote' href='#n2'>尾注</a><span data-wr-footernote='&lt;p&gt;直接注释&lt;/p&gt;'>[直]</span>" +
            "<a role='doc-backlink' href='#start'>返回</a><a href='#target'> A&#9; B </a><area href='#image'/>" +
            "<noscript><a href='#ignored'>DROP</a></noscript>"
        withEpubBook(linkCancellationBookEntries(body)) { book ->
            val expected = listOf(
                EpubLink(listOf(1, 0), "#n1", "注😀 A\n下一行↩", EpubLinkKind.Footnote),
                EpubLink(listOf(1, 1), "#n2", "尾注", EpubLinkKind.Endnote),
                EpubLink(listOf(1, 2), null, "[直]", EpubLinkKind.Footnote, "<p>直接注释</p>"),
                EpubLink(listOf(1, 3), "#start", "返回", EpubLinkKind.Backlink),
                EpubLink(listOf(1, 4), "#target", "A B", EpubLinkKind.Link),
                EpubLink(listOf(1, 5), "#image", "", EpubLinkKind.Link),
            )
            assertEquals(expected, book.loadChapter(0).links)
            val chapter = book.loadChapter(0)
            prepareChapterStyles(chapter)
            var completed = false
            var checks = 0
            val actual = readEpubLinks(chapter) { check(!completed); checks++ }
            completed = true
            val beforeQueries = checks
            assertEquals(expected, actual)
            assertEquals(expected, chapter.links)
            assertEquals(expected, readEpubLinks(chapter) {})
            assertEquals(beforeQueries, checks)
        }
    }
}

/** 只包装真实DOM的目标children列表；不改节点、路径、标签文字或生产提取算法。 */
internal class EpubChildReads(private val limit: Int) {
    var visits = 0
        private set
    val cancelled: Boolean get() = visits >= limit

    fun observe(chapter: EpubChapter, id: String): EpubChapter {
        val path = chapter.resolveFragment(id)
        check(path.isNotEmpty())
        fun wrap(element: EpubElement, depth: Int): EpubElement = if (depth == path.size) {
            element.copy(children = object : AbstractList<EpubNode>() {
                override val size: Int get() = element.children.size
                override fun get(index: Int): EpubNode = element.children[index].also { visits++ }
            })
        } else element.copy(children = element.children.mapIndexed { index, child ->
            if (index == path[depth]) wrap(child as EpubElement, depth + 1) else child
        })
        return chapter.copy(root = wrap(chapter.root, 0))
    }
}

internal fun linkCancellationBookEntries(body: String, css: String = ""): Map<String, ByteArray> = mapOf(
    "mimetype" to "application/epub+zip",
    "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
    "OPS/book.opf" to "<package><manifest><item id='main' href='chapter.xhtml' media-type='application/xhtml+xml'/>" +
        "</manifest><spine><itemref idref='main'/></spine></package>",
    "OPS/chapter.xhtml" to "<html xmlns:epub='http://www.idpf.org/2007/ops'><head><style>$css</style></head>" +
        "<body id='observed-body'>$body</body></html>",
).mapValues { it.value.encodeToByteArray() }
