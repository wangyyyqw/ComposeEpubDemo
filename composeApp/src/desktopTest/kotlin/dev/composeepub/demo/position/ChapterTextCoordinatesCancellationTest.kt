package dev.composeepub.demo.position

import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubBook
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 从正式 EPUB 和作者样式准备坐标；取消阈值由输入规模或同输入完整工作量推导。 */
class ChapterTextCoordinatesCancellationTest {
    @Test
    fun `多来源空白与隐藏生成脚注表格重试后原文CFI和估值完全相同`() = withCoordinates(
        "<p id='p'>A" + (0 until 512).joinToString("") { "<span id='space$it'> &#9; </span>" } +
            "<em id='last'>  B</em><b style='display:none'>DROP</b>" +
            "<i id='hidden' style='visibility:hidden'>H<b style='visibility:visible'>C</b></i>" +
            "<a epub:type='noteref' href='#n1'>1</a></p>" +
            "<div><span id='n1'>注释</span><a epub:type='backlink' href='#p'>返回</a></div>" +
            "<aside epub:type='footnote'>定义</aside><p style='white-space:pre-wrap'> D&#10;&#10;😀E </p>" +
            "<table id='table'><tr><td><p> A </p><p style='white-space:pre'> B &#10;C </p></td><td>D</td></tr></table>",
        "p::before { content:'生成' }",
    ) { f ->
        assertEquals("A BC1 D\n\n😀E A\nB \nCD", f.expected.text)
        f.cancelAndRetry { complete -> listOf(complete / 4, complete / 2, complete * 3 / 4, complete - 1) }
    }

    @Test
    fun `长正文在UTF16字符处理中取消且代理对与换行映射不变`() = withCoordinates(
        "<p style='white-space:pre-wrap'>${"A😀\r\nB ".repeat(1024)}</p>",
    ) { f ->
        assertEquals("A😀\nB ".repeat(1024), f.expected.text)
        // 输入的半章字符规模远大于外围节点数，不依赖内部固定检查次数。
        f.cancelAndRetry { listOf(f.expected.text.length / 2) }
    }

    @Test
    fun `整章不可见时注释链接与DOM预扫描仍可取消`() = withCoordinates(
        (0 until 512).joinToString("") {
            "<a epub:type='noteref' href='chapter1.xhtml#n$it'>$it</a>" +
                "<div><span id='target$it'>不可见正文</span></div><aside epub:type='footnote'>定义$it</aside>"
        },
        "html { display:none }",
    ) { f ->
        assertEquals(512, f.chapter.links.size)
        assertEquals("", f.expected.text)
        f.cancelAndRetry { complete -> listOf(f.chapter.links.size / 2, complete / 2) }
    }

    @Test
    fun `纯图章快照末段取消后仍保留叶顺序及相同比例估值`() = withCoordinates(
        (0 until 128).joinToString("") { index ->
            when (index % 3) {
                0 -> "<img id='image$index' src='$index.png'/>"
                1 -> "<svg><image id='image$index' href='$index.png'/></svg>"
                else -> "<object id='image$index' data='$index.svg'/>"
            }
        } + "<img style='display:none' src='hidden.png'/>",
    ) { f ->
        assertEquals("", f.expected.text)
        val cfi = ChapterCfiIndex(f.chapter)
        for (index in 0 until 128) {
            val point = checkNotNull(cfi.pointAt(f.chapter.resolveFragment("image$index")))
            assertEquals(index / 127.0, f.expected.ratioForCfi(point))
        }
        // 用真实叶数量从本次末尾回退，覆盖快照/负载估算末段，不写死完整检查次数。
        f.cancelAndRetry { complete -> listOf(complete / 2, complete - 128 / 2) }
    }

    private fun withCoordinates(body: String, css: String = "", test: (CoordinateFixture) -> Unit) =
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            test(CoordinateFixture(chapter, styleChapter(chapter)))
        }
}

private class CoordinateFixture(val chapter: EpubChapter, private val styled: StyledElement) {
    val expected = ChapterTextCoordinates(chapter, styled)
    private val cfi = ChapterCfiIndex(chapter)
    private val sourceCfis = mutableListOf<String>()
    private val fragments = mutableListOf<String?>(null, "missing")

    init { collectSources(chapter.root, emptyList()) }

    fun cancelAndRetry(limits: (Int) -> List<Int>) {
        val before = snapshot(expected)
        var completeWork = 0
        var completed = false
        val full = ChapterTextCoordinates.prepareWithCancellation(chapter, styled) {
            check(!completed) { "完成后的坐标查询不能保留准备回调" }
            completeWork++
        }
        completed = true
        val preparedWork = completeWork
        assertEquals(before, snapshot(full), "空操作回调与公开二参构造必须完全等值")
        assertEquals(preparedWork, completeWork, "完成后查询不应重新检查准备任务")
        for (limit in limits(completeWork).distinct()) {
            assertTrue(limit in 1 until completeWork)
            var work = 0
            var result: ChapterTextCoordinates? = null
            val cancellation = CancellationException("停止坐标准备：$limit")
            val actual = assertFailsWith<CancellationException> {
                result = ChapterTextCoordinates.prepareWithCancellation(chapter, styled) {
                    if (++work >= limit) throw cancellation
                }
            }
            assertSame(cancellation, actual)
            assertNull(result, "取消不能返回半个坐标对象")
            assertEquals(before, snapshot(expected), "局部取消不能改写旧坐标或共享原文")
            assertEquals(before, snapshot(ChapterTextCoordinates.prepareWithCancellation(chapter, styled) {}),
                "重试必须保留正文、比例/CFI端点和相同估值")
        }
    }

    private fun collectSources(node: EpubNode, path: List<Int>) {
        when (node) {
            is EpubText -> for (offset in listOf(0, node.text.length / 2, node.text.length).distinct()) {
                cfi.pointAt(path, offset)?.let(sourceCfis::add)
            }
            is EpubElement -> {
                cfi.pointAt(path)?.let(sourceCfis::add)
                node.attributes["id"]?.let(fragments::add)
                node.children.forEachIndexed { index, child -> collectSources(child, path + index) }
            }
        }
    }

    private fun snapshot(coordinates: ChapterTextCoordinates): List<Any?> = listOf(
        coordinates.text,
        coordinates.estimatedBytes,
        sourceCfis.map { coordinates.ratioForCfi(it) },
        (listOf(Double.NaN, -1.0) + (0..100).map { it / 100.0 } + 2.0).map { ratio ->
            coordinates.cfiForRatio(ratio)?.let { it to coordinates.ratioForCfi(it) }
        },
        fragments.map(coordinates::cfiForFragment),
    )
}
