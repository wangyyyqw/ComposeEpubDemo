package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.math.abs

/** 从正式 CSS 与构流进入分页，覆盖标题归属、页尾裁切及原生绘制基线。 */
class HeadingKeepWithNextTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val css = "html,body,p,h2,div { margin:0; padding:0 } body { font-size:16px; line-height:40px } " +
        "p,h2 { font-size:16px; line-height:40px; white-space:pre } "
    private val lead = "<p>A\nB\nC</p>"

    @Test
    fun `默认标题与后继首行同页且前页末行回收真实行距`() =
        render(lead + "<h2>标题</h2><p>正文</p>") { pages ->
            assertEquals(listOf("A\nB\nC", "标题正文"), pages.map { it.sourceText })
            val tail = pages.first().lines.last()
            assertTrue(tail.textBottomTrim > 0f)
            assertEquals(40f - tail.textBottomTrim, tail.rect.height, .001f)
            assertEquals(pages.first().tailTextTrim, tail.textBottomTrim, .001f)
            assertDrawingAndSource(pages, "A\nB\nC标题正文")
        }

    @Test
    fun `只预留后继首行而不搬移其整个多行段落`() =
        render("<p>A\nB</p><h2>标题</h2><p>D\nE\nF</p>") { pages ->
            assertEquals(listOf("A\nB标题D\n", "E\nF"), pages.map { it.sourceText })
            assertDrawingAndSource(pages, "A\nB标题D\nE\nF")
        }

    @Test
    fun `新旧分页属性同槽竞争且作者auto可撤销UA标题规则`() {
        for (declaration in listOf("break-after:auto", "page-break-after:auto",
            "break-after:avoid;page-break-after:auto", "page-break-after:avoid;break-after:auto")) {
            render(lead + "<h2>标题</h2><p>正文</p>", "h2 { $declaration }") { pages ->
                assertEquals("A\nB\nC标题", pages.first().sourceText, declaration)
            }
        }
    }

    @Test
    fun `作者avoid及avoidpage作用于普通文本块且不继承给后代`() {
        for (declaration in listOf("break-after:avoid", "break-after:avoid-page", "page-break-after:avoid")) {
            render(lead + "<p id='keep'>标题</p><p>正文</p>", "#keep { $declaration }") { pages ->
                assertEquals(listOf("A\nB\nC", "标题正文"), pages.map { it.sourceText }, declaration)
            }
        }
        render("<div style='break-after:avoid'>$lead<p>标题</p><p>正文</p></div>") { pages ->
            assertEquals("A\nB\nC标题", pages.first().sourceText)
        }
    }

    @Test
    fun `后继强制分页优先而章末标题不等待不存在的后继`() {
        render(lead + "<h2>标题</h2><p style='break-before:page'>正文</p>") { pages ->
            assertEquals(listOf("A\nB\nC标题", "正文"), pages.map { it.sourceText })
        }
        render(lead + "<h2>章末标题</h2>") { pages ->
            assertEquals(listOf("A\nB\nC章末标题"), pages.map { it.sourceText })
        }
    }

    @Test
    fun `recto与verso不强制分页而page left right仍强制分页`() {
        for (value in listOf("recto", "verso")) {
            render("<p>甲</p><p style='break-before:$value'>乙</p>") { pages ->
                assertEquals(listOf("甲乙"), pages.map { it.sourceText }, value)
                assertDrawingAndSource(pages, "甲乙")
            }
        }
        for (value in listOf("page", "left", "right")) {
            render("<p>甲</p><p style='break-before:$value'>乙</p>") { pages ->
                assertEquals(listOf("甲", "乙"), pages.map { it.sourceText }, value)
                assertDrawingAndSource(pages, "甲乙")
            }
        }
    }

    @Test
    fun `标题和首行整组超过新页容量时不额外推页`() =
        render("<p>A</p><h2>B\nC\nD\nE</h2><p>F</p>") { pages ->
            assertEquals(listOf("AB\nC\nD\n", "EF"), pages.map { it.sourceText })
            assertTrue(pages.all { it.sourceText.isNotEmpty() })
        }

    @Test
    fun `首行判定计入相邻段距折叠和真实后继padding`() =
        render("<p>A\nB</p><h2>标题</h2><p id='next'>正文</p>",
            "h2 { margin-bottom:15px } #next { margin-top:10px; padding-top:10px }") { pages ->
            assertEquals(listOf("A\nB", "标题正文"), pages.map { it.sourceText })
            val lines = pages.last().lines
            assertEquals(25f, lines[1].rect.top - lines[0].rect.bottom, .001f)
        }

    @Test
    fun `延迟标题在取消或稳定页回调异常时仍释放准备引用`() {
        var cancelled = false
        var usage: PreparedFlowUsage? = null
        withEpubBook(progressBookEntries(listOf(lead + "<h2>标题</h2><p>正文</p>"), css)) { book ->
            val chapter = book.loadChapter(0)
            val error = runCatching {
                paginateChapterWithCancellation(chapter, styleChapter(chapter), 200, 160, measurer,
                    checkCancellation = { if (cancelled) error("定向取消") },
                    onStablePages = { _, _ -> cancelled = true },
                    onPreparedFlowUsage = { usage = it })
            }.exceptionOrNull()
            assertEquals("定向取消", error?.message)
            assertEquals(0, usage?.queuedEvents)
            assertEquals(0L, usage?.estimatedBytes)
        }
    }

    @Test
    fun `嵌套avoid中的标题与渐进稳定前缀和同步分页一致`() {
        val body = lead + "<div style='break-inside:avoid'><h2>标题</h2><p>D\nE\nF\nG\nH</p></div>"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter)
            val delivered = mutableListOf<ReaderPage>()
            val snapshots = mutableListOf<List<List<Any?>>>()
            val pages = paginateChapterWithCancellation(chapter, styled, 200, 160, measurer,
                checkCancellation = {}, onStablePages = { added, _ ->
                    delivered.addAll(added)
                    snapshots += delivered.map(::value)
                })
            val eager = paginateChapter(chapter, styled, 200, 160, measurer)
            assertEquals(eager.map(::value), pages.map(::value))
            for (prefix in snapshots) assertEquals(pages.take(prefix.size).map(::value), prefix)
            pages.indices.forEach { assertSame(pages[it], delivered[it]) }
            assertEquals("A\nB\nC", pages.first().sourceText)
            assertDrawingAndSource(pages, "A\nB\nC标题D\nE\nF\nG\nH")
        }
    }

    private fun render(body: String, extraCss: String = "", check: (List<ReaderPage>) -> Unit) =
        withEpubBook(progressBookEntries(listOf(body), css + extraCss)) { book ->
            val chapter = book.loadChapter(0)
            check(paginateChapter(chapter, styleChapter(chapter), 200, 160, measurer))
        }

    private fun assertDrawingAndSource(pages: List<ReaderPage>, source: String) {
        assertEquals(source, pages.joinToString("") { it.sourceText })
        pages.forEach { page ->
            assertNotNull(page.firstCfi)
            assertNotNull(page.endCfi)
            page.lines.forEach { line ->
                val row = line.textLayout.getLineForOffset(line.layoutStart)
                assertEquals(line.baseline, line.textLayout.getLineBaseline(row) + line.layoutOrigin.y, .001f)
                assertTrue(page.textSlices.any { it.layout === line.textLayout &&
                    abs(it.origin.x - line.layoutOrigin.x) < .001f && abs(it.origin.y - line.layoutOrigin.y) < .001f })
            }
        }
        pages.zipWithNext().forEach { (a, b) -> assertEquals(a.endOffset, b.firstOffset) }
        assertEquals(source.length, pages.last().endOffset)
    }

    private fun value(page: ReaderPage): List<Any?> = listOf(page.sourceText, page.firstCfi, page.endCfi,
        page.lines.map { listOf(it.rect, it.baseline, it.layoutOrigin) },
        page.textSlices.map { listOf(it.top, it.bottom, it.origin) })
}
