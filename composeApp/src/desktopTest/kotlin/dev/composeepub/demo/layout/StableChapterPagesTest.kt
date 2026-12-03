package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 观察正式同步算法的稳定批次，逐次保存值与实例，捕获试排后缀被提前发布的回归。 */
class StableChapterPagesTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val baseCss = "html,body,p,div { margin:0; padding:0 } body { font-size:16px; line-height:20px } "

    @Test
    fun `嵌套avoid搬移与超长恢复的每个已发布前缀恒等于最终页`() {
        for (count in listOf(2, 12)) {
            val body = "<p style='height:55px'>Lead</p><div id='outer'><div id='inner'>" +
                (0 until count).joinToString("") { "<p>Item$it</p>" } + "</div></div><p>Tail</p>"
            checkPrefixes(body, "#outer,#inner { break-inside:avoid; border:1px solid red; padding:3px }") { pages ->
                assertTrue(pages.size > 1)
                if (count == 2) assertEquals("Lead", pages.first().sourceText)
                assertEquals("Lead" + (0 until count).joinToString("") { "Item$it" } + "Tail", pages.joinToString("") { it.sourceText })
            }
        }
    }

    @Test
    fun `活跃背景边框和超长padding封页后不再被结束盒修改`() {
        checkPrefixes("<div id='box'><p>A</p><p>B</p></div><img src='x.png'/><p>End</p>", """
            #box { background:yellow; border:2px solid blue; padding-top:230px; padding-bottom:150px; min-height:420px }
            img { display:block; width:15px; height:20px }
        """.trimIndent()) { pages ->
            assertTrue(pages.size > 4)
            assertTrue(pages.first().lines.isEmpty())
            assertTrue(pages.any { it.backgrounds.isNotEmpty() && it.borders.isNotEmpty() })
            assertEquals(1, pages.sumOf { it.images.size })
        }
    }

    @Test
    fun `最后封页已交付时仍发送无新增页的完成事件且首批早于后段测量`() =
        withEpubBook(progressBookEntries(listOf("<p style='break-after:page'>First</p><p style='font-family:tail;break-after:page'>Last</p>"), baseCss)) { book ->
            val chapter = book.loadChapter(0)
            val delivered = mutableListOf<ReaderPage>()
            val events = mutableListOf<Pair<Int, Boolean>>()
            val pages = paginateChapterWithCancellation(chapter, styleChapter(chapter), 180, 100, measurer,
                fontFamilyFor = { families ->
                    if ("tail" in families) assertEquals("First", delivered.single().sourceText)
                    null
                }, checkCancellation = {}, onStablePages = { added, complete ->
                    delivered.addAll(added)
                    events += added.size to complete
                })
            assertEquals(0 to true, events.last())
            assertEquals(1, events.count { it.second })
            pages.indices.forEach { assertSame(pages[it], delivered[it]) }
        }

    private fun checkPrefixes(body: String, css: String, check: (List<ReaderPage>) -> Unit) =
        withEpubBook(progressBookEntries(listOf(body), baseCss + css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter)
            val snapshots = mutableListOf<List<ReaderPage>>()
            val values = mutableListOf<List<List<Any?>>>()
            val delivered = mutableListOf<ReaderPage>()
            var completions = 0
            val bitmap = ImageBitmap(15, 20)
            val result = paginateChapterWithCancellation(chapter, styled, 180, 100, measurer,
                checkCancellation = {}, onStablePages = { added, complete ->
                    delivered.addAll(added)
                    snapshots += delivered.toList()
                    values += delivered.map(::value)
                    if (complete) completions++
                }, imageFor = { bitmap })
            val legacy = paginateChapter(chapter, styled, 180, 100, measurer, imageFor = { bitmap })
            assertEquals(legacy.map(::value), result.map(::value))
            assertEquals(1, completions)
            assertEquals(result.size, delivered.size)
            for ((index, prefix) in snapshots.withIndex()) {
                assertEquals(result.take(prefix.size).map(::value), values[index])
                prefix.indices.forEach { assertSame(result[it], prefix[it]) }
            }
            check(result)
        }

    private fun value(page: ReaderPage): List<Any?> = listOf(
        page.firstOffset, page.endOffset, page.sourceText, page.firstCfi, page.endCfi,
        page.lines.map { listOf(it.rect, it.baseline, it.layoutOrigin, it.sourceRuns, it.sourceMarkers) },
        page.images, page.backgrounds, page.borders, page.authorPageBackground,
        page.textSlices.map { listOf(it.origin, it.top, it.bottom) },
    )
}
