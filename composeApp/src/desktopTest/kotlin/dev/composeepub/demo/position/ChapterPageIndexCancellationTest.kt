package dev.composeepub.demo.position

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.paginateChapter
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 使用真实分页来源；取消阈值由同输入的完整工作量推导，不固定内部检查次数。 */
class ChapterPageIndexCancellationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)

    @Test
    fun `长单行多空白来源取消不泄漏半批索引且重试保持完整语义`() = withPages(
        "<p>Old</p><p>${"A".repeat(1024)}${"<span> </span>".repeat(1024)}B</p>" +
            "<p><br id='break'/><img id='pic' src='none.png' width='10' height='10'/></p><p>Tail</p>",
    ) { f ->
        val line = f.pages.flatMap { it.lines }.maxBy { it.layoutEnd - it.layoutStart }
        assertTrue(line.layoutEnd - line.layoutStart > 1000)
        assertTrue(line.sourceRuns.sumOf { it.aliases.size } > 1000)
        assertTrue(f.pages.any { it.images.isNotEmpty() })
        assertTrue(f.pages.flatMap { it.lines }.any { it.sourceMarkers.isNotEmpty() })
        val beforePages = f.pages.take(1)
        val batch = f.pages.drop(1)
        val expected = f.snapshot(ChapterPageIndex(f.chapter, f.pages))
        var completeWork = 0
        val complete = ChapterPageIndex(f.chapter, beforePages)
        complete.append(batch) { completeWork++ }
        assertEquals(expected, f.snapshot(complete), "无操作回调不能改变来源、范围或命中")

        val limits = listOf(0.25, 0.5, 0.75).map { (completeWork * it).toInt() } + completeWork
        for (limit in limits) {
            val index = ChapterPageIndex(f.chapter, beforePages)
            val before = f.snapshot(index)
            var work = 0
            val cancellation = CancellationException("停止来源批次：$limit")
            val actual = assertFailsWith<CancellationException> {
                index.append(batch) { if (++work >= limit) throw cancellation }
            }
            assertSame(cancellation, actual)
            assertEquals(before, f.snapshot(index), "取消后旧页、CFI、半开范围和命中必须一致")
            index.append(batch) {}
            assertEquals(expected, f.snapshot(index), "重试不能遗留重复来源或错移页号")
        }
    }

    @Test
    fun `乱序批的全局来源合并可取消且相同锚点保留既有排序`() = withPages(
        (0 until 12).joinToString("") { "<p>第${it}页正文</p>" },
    ) { f ->
        val beforePages = f.pages.takeLast(2)
        // 使用原页实例乱序交付，并重复一个真实来源，核对比较相等时的稳定顺序。
        val batch = f.pages.dropLast(2).asReversed() + f.pages.last()
        val order = beforePages + batch
        var batchWork = 0
        ChapterPageIndex(f.chapter, emptyList()).append(batch) { batchWork++ }
        var completeWork = 0
        val complete = ChapterPageIndex(f.chapter, beforePages)
        complete.append(batch) { completeWork++ }
        assertTrue(completeWork > batchWork + 2, "已有来源与新来源交错时必须检查全局合并工作")
        val expected = f.snapshot(ChapterPageIndex(f.chapter, order), order)
        assertEquals(expected, f.snapshot(complete, order))

        val index = ChapterPageIndex(f.chapter, beforePages)
        val before = f.snapshot(index, order)
        val limit = batchWork + (completeWork - batchWork) / 2
        var work = 0
        val cancellation = CancellationException("停止全局来源合并")
        val actual = assertFailsWith<CancellationException> {
            index.append(batch) { if (++work >= limit) throw cancellation }
        }
        assertSame(cancellation, actual)
        assertTrue(work > batchWork, "取消应发生在新批次独立收集排序之后")
        assertEquals(before, f.snapshot(index, order))
        index.append(batch)
        assertEquals(expected, f.snapshot(index, order))
    }

    private fun withPages(body: String, test: (PageIndexFixture) -> Unit) =
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter), 240, 40, measurer)
            assertTrue(pages.size >= 3)
            test(PageIndexFixture(chapter, pages))
        }

    private val css = "html,body,p { margin:0;padding:0 } " +
        "p { font-size:16px;line-height:20px;white-space:nowrap;break-after:page }"
}

private class PageIndexFixture(val chapter: EpubChapter, val pages: List<ReaderPage>) {
    private val cfi = ChapterCfiIndex(chapter)
    private val samples = buildList {
        for (page in pages) {
            for (line in page.lines) {
                for (run in line.sourceRuns) {
                    add(assertNotNull(cfi.pointAt(run.domPath, run.domStart)))
                    add(assertNotNull(cfi.pointAt(run.domPath, run.domEnd)))
                    for (alias in run.aliases.filterIndexed { index, _ -> index == 0 || index == run.aliases.size / 2 || index == run.aliases.lastIndex }) {
                        add(assertNotNull(cfi.pointAt(alias.domPath, alias.domStart)))
                        add(assertNotNull(cfi.pointAt(alias.domPath, alias.domEnd)))
                    }
                }
                for (marker in line.sourceMarkers) {
                    marker.domPath?.let { add(assertNotNull(cfi.pointAt(it, marker.domStart))) }
                }
            }
            for (image in page.images) image.cfi?.let(::add)
        }
    }.distinct()
    private val range = DocumentRange(
        assertNotNull(cfi.resolve(assertNotNull(pages.first().firstCfi))),
        assertNotNull(cfi.resolve(assertNotNull(pages.last().endCfi), preferPrevious = true)),
    )

    fun snapshot(index: ChapterPageIndex, order: List<ReaderPage> = pages): List<Any?> = listOf(
        order.indices.map(index::cfiForPage),
        samples.map(index::pageForCfi),
        samples.map(index::exactPageForCfi),
        index.boundsForRange(range),
        order.mapIndexed { pageIndex, page ->
            val position = page.images.firstOrNull()?.rect?.center ?: page.lines.firstOrNull()?.let { line ->
                line.textLayout.getBoundingBox(line.layoutStart).translate(line.layoutOrigin).center
            }
            position?.let { index.hitTest(pageIndex, it) }
        },
    )
}
