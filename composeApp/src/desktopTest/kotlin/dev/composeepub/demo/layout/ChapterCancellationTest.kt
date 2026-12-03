package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 取消从正式章节分页入口进入，不依赖时间或页面试排次数的私有状态。 */
class ChapterCancellationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `未取消时新旧同步入口的文本几何来源图片与盒分片完全等值`() {
        val body = """
            <p id="lead">Lead</p>
            <div id="keep"><p>A<span> </span><b>  😀B</b><ruby>𠮷山<rt style="font-size:9.2px">yoshi</rt></ruby><br/>Next</p><p>Tail</p></div>
            <div id="tall"></div><img src="mark.png" width="12" height="8"/><p>End</p>
            <p style="text-align:justify">${"山河湖海".repeat(40)}</p>
        """.trimIndent()
        withEpubBook(progressBookEntries(listOf(body), baseCss + """
            #lead { height: 65px } #keep { break-inside: avoid; border: 2px solid red; padding: 3px }
            #tall { min-height: 230px; padding-top: 105px; background: yellow; border: 1px solid blue }
            img { display: block; break-after: page }
        """.trimIndent())) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter)
            val bitmap = ImageBitmap(12, 8)
            val legacy = paginateChapter(chapter, styled, 180, 100, measurer, imageFor = { bitmap })
            var checks = 0
            val checked = paginateChapterWithCancellation(chapter, styled, 180, 100, measurer,
                checkCancellation = { checks++ }, imageFor = { bitmap })
            assertTrue(checks > checked.sumOf { it.lines.size })
            assertEquals(1, checked.sumOf { it.rubies.size })
            assertEquals(legacy.map(::snapshot), checked.map(::snapshot))
            // 兼容原有最后一个 imageFor 位置参数与尾 lambda，不将它误当取消回调。
            val positional = paginateChapter(chapter, styled, 180, 100, measurer, { null }, true, { bitmap })
            val trailing = paginateChapter(chapter, styled, 180, 100, measurer) { bitmap }
            assertEquals(legacy.map(::snapshot), positional.map(::snapshot))
            assertEquals(legacy.map(::snapshot), trailing.map(::snapshot))
        }
    }

    @Test
    fun `纯文字长章已处理部分段落后取消不会继续遍历剩余正文`() {
        val body = (0 until 120).joinToString("") { "<p style=\"font-family: family$it\">第${it}段正文</p>" }
        withEpubBook(progressBookEntries(listOf(body), baseCss)) { book ->
            val chapter = book.loadChapter(0)
            val job = Job()
            var paragraphs = 0
            assertFailsWith<CancellationException> {
                paginateChapterWithCancellation(chapter, styleChapter(chapter), 180, 80, measurer,
                    fontFamilyFor = { paragraphs++; null }, checkCancellation = {
                        if (paragraphs == 4) job.cancel()
                        job.ensureActive()
                    })
            }
            assertEquals(4, paragraphs)
        }
    }

    @Test
    fun `整段测量后的逐行组页可以在长段落中取消`() {
        val body = "<p style=\"white-space:pre\">${(0 until 200).joinToString("\n") { "行$it" }}</p>"
        withEpubBook(progressBookEntries(listOf(body), baseCss)) { book ->
            val chapter = book.loadChapter(0)
            var armed = false
            var checks = 0
            val job = Job()
            assertFailsWith<CancellationException> {
                paginateChapterWithCancellation(chapter, styleChapter(chapter), 180, 80, measurer,
                    fontFamilyFor = { armed = true; null }, checkCancellation = {
                        if (armed && ++checks == 50) job.cancel()
                        job.ensureActive()
                    })
            }
            assertEquals(50, checks)
        }
    }

    @Test
    fun `无文字的超高盒与上内边距分片也响应取消`() {
        for (css in listOf("min-height: 20000px", "padding-top: 20000px")) {
            withEpubBook(progressBookEntries(listOf("<div></div>"), baseCss + "div { $css; border: 1px solid red }")) { book ->
                val chapter = book.loadChapter(0)
                var checks = 0
                val job = Job()
                assertFailsWith<CancellationException> {
                    paginateChapterWithCancellation(chapter, styleChapter(chapter), 180, 80, measurer, checkCancellation = {
                        if (++checks == 80) job.cancel()
                        job.ensureActive()
                    })
                }
                assertEquals(80, checks)
            }
        }
    }

    private fun snapshot(page: ReaderPage): List<Any?> = listOf(
        page.spineIndex, page.chapterPath, page.viewportWidth, page.viewportHeight, page.firstOffset, page.endOffset,
        page.sourceText, page.firstCfi, page.endCfi, page.images, page.backgrounds, page.borders, page.authorPageBackground,
        page.lines.map { line -> listOf(
            line.firstOffset, line.endOffset, line.rect, line.baseline, line.sourceRuns, line.sourceMarkers,
            line.hardBreak, line.firstCfi, line.endCfi, line.layoutStart, line.layoutEnd, line.layoutOrigin,
            line.textLayout.layoutInput, line.textLayout.size,
            (line.layoutStart until line.layoutEnd).map(line.textLayout::getBoundingBox),
        ) },
        page.textSlices.map { listOf(it.origin, it.top, it.bottom, it.layout.layoutInput, it.layout.size) },
        page.rubies.map { ruby -> listOf(
            ruby.origin, ruby.baseStart, ruby.baseEnd, ruby.lineIndex, ruby.layout.layoutInput, ruby.layout.size,
            ruby.layout.firstBaseline, ruby.layout.lastBaseline,
            ruby.layout.layoutInput.text.indices.map(ruby.layout::getBoundingBox),
        ) },
    )

    private val baseCss = "html,body,p { margin:0; padding:0 } body { font-size:16px; line-height:20px } "
}
