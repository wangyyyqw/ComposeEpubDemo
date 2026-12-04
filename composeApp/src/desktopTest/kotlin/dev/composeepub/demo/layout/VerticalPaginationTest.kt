package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 真实 EPUB 的作者样式、构流和稳定封页共同验证列组；不手造分页器输入。 */
class VerticalPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val baseCss = "html,body,p,div { margin:0;padding:0 } body { font-size:16px;line-height:20px } "

    @Test
    fun `两种列向贴内容盒边且横竖横只推进一次声明高度`() {
        for ((mode, writingMode) in modes) {
            withChapter("<p>前</p><p class='v'>甲<br/>乙<br/>丙</p><p>后</p>",
                ".v { writing-mode:$mode;height:48px;width:80px;margin-left:7px;padding-left:3px;padding-right:5px }") { chapter, styled ->
                val pages = paginateChapter(chapter, styled, 140, 140, measurer, trimTextEdges = false)
                val page = pages.single()
                val columns = page.lines.filter { it.writingMode == writingMode }
                assertEquals(3, columns.size)
                val beforeBottom = page.lines.first().rect.bottom
                // 横排 fallback 的上下基线合并可能超过作者行高，转换应跟随真实前行底边。
                columns.forEach { assertEquals(beforeBottom, it.rect.top) }
                assertEquals(if (writingMode == CssWritingMode.VerticalRl) 90f else 10f,
                    if (writingMode == CssWritingMode.VerticalRl) columns.first().rect.right else columns.first().rect.left)
                for ((before, after) in columns.zipWithNext()) {
                    if (writingMode == CssWritingMode.VerticalRl) assertEquals(before.rect.left, after.rect.right, .001f)
                    else assertEquals(before.rect.right, after.rect.left, .001f)
                }
                assertEquals(beforeBottom + 48f, page.lines.last().rect.top)
                assertFlow(chapter, styled, pages)
            }
        }
    }

    @Test
    fun `声明高度放得进余高时仍按作者列长且长列带跨页保留该列长`() {
        val text = "甲乙丙丁戊己庚辛".repeat(12)
        withChapter("<p style='height:70px'>前</p><p class='v'>$text</p><p>后</p>",
            ".v { writing-mode:vertical-rl;height:40px }") { chapter, styled ->
            val pages = paginateChapter(chapter, styled, 64, 140, measurer, trimTextEdges = false)
            assertTrue(pages.size > 2)
            val first = pages.first().lines.filter { it.writingMode == CssWritingMode.VerticalRl }
            assertTrue(first.isNotEmpty())
            assertTrue(first.all { it.rect.top == 70f && it.rect.height <= 40f })
            assertTrue(pages.drop(1).flatMap { it.lines }.filter { it.writingMode == CssWritingMode.VerticalRl }
                .all { it.rect.top == 0f && it.rect.height <= 40f })
            assertFlow(chapter, styled, pages)
        }
    }

    @Test
    fun `超页声明高度重排列后不补旧列长或生成空白页`() {
        withChapter("<p class='v'>甲<br/>乙<br/>丙</p><p>后</p>",
            ".v { writing-mode:vertical-lr;height:240px }") { chapter, styled ->
            val pages = paginateChapter(chapter, styled, 35, 100, measurer, trimTextEdges = false)
            assertEquals(3, pages.size)
            assertTrue(pages.all { it.lines.isNotEmpty() })
            val last = pages.last()
            val column = last.lines.single { it.writingMode == CssWritingMode.VerticalLr }
            assertEquals(column.rect.bottom, last.lines.last().rect.top)
            assertFlow(chapter, styled, pages)
        }
    }

    @Test
    fun `前文余高决定首列长且续页保持选定列序与列长`() {
        val text = "天地玄黄宇宙洪荒".repeat(14)
        withChapter("<p style='height:76px'>前</p><p class='v'>$text</p><p>后</p>",
            ".v { writing-mode:vertical-rl }") { chapter, styled ->
            val pages = paginateChapter(chapter, styled, 64, 140, measurer, trimTextEdges = false)
            val first = pages.first().lines.filter { it.writingMode == CssWritingMode.VerticalRl }
            assertTrue(first.isNotEmpty())
            assertTrue(first.all { it.rect.top == 76f && it.rect.height <= 64f })
            val longest = first.maxOf { it.rect.height }
            for (page in pages.drop(1)) {
                val columns = page.lines.filter { it.writingMode == CssWritingMode.VerticalRl }
                assertTrue(columns.all { it.rect.top == 0f && it.rect.height <= longest })
                for ((before, after) in columns.zipWithNext()) {
                    assertEquals(before.rect.left, after.rect.right, .001f, "相邻列边应贴合，仅容许浮点累计误差")
                }
            }
            assertFlow(chapter, styled, pages)
        }
    }

    @Test
    fun `拆列正文沿固定切片原点绘制且非拆列保留内缩`() {
        for ((mode, writingMode) in modes) for (split in listOf(false, true)) {
            val text = "<ruby>甲<rt>jia</rt></ruby><img src='x.png' style='width:10px;height:12px'/>" +
                "乙丙丁".repeat(if (split) 20 else 0)
            val body = "<p style='height:30px'>前</p><div class='frame'><p class='v'>$text</p></div><p>后</p>"
            val variants = listOf("", ".frame { border:1px solid red;padding:3px }").map { frame ->
                var result = emptyList<ReaderPage>()
                withChapter(body, ".v { writing-mode:$mode;height:48px } $frame") { chapter, styled ->
                    result = paginateChapter(chapter, styled, 100, 140, measurer, trimTextEdges = false,
                        imageFor = { ImageBitmap(10, 12) })
                    assertFlow(chapter, styled, result)
                }
                result
            }
            val plain = variants.first()
            val framed = variants.last()
            val before = plain.first().lines.first { it.writingMode == writingMode }
            val after = framed.first().lines.first { it.writingMode == writingMode }
            val shift = if (split) 0f else 4f
            assertEquals(before.rect.top + shift, after.rect.top)
            assertEquals(before.verticalGlyphs.first().rect.top + shift, after.verticalGlyphs.first().rect.top)
            assertEquals(before.verticalGlyphs.first().origin.y + shift, after.verticalGlyphs.first().origin.y)
            assertEquals(before.verticalRubies.first().glyphs.first().rect.top + shift,
                after.verticalRubies.first().glyphs.first().rect.top)
            assertEquals(before.verticalRubies.first().glyphs.first().origin.y + shift,
                after.verticalRubies.first().glyphs.first().origin.y)
            assertEquals(plain.first().images.single().rect.top + shift, framed.first().images.single().rect.top)
            if (split) {
                assertTrue(framed.size > 2)
                assertTrue(framed.drop(1).flatMap { it.lines }.filter { it.writingMode == writingMode }.all { it.rect.top == 0f })
                val extent = framed.flatMap { it.lines }.filter { it.writingMode == writingMode }.maxOf { it.rect.height }
                assertEquals(extent + 8f, framed.last().lines.last().rect.top)
            } else assertEquals(plain.last().lines.last().rect.top + 8f, framed.last().lines.last().rect.top)
            assertTrue(framed.flatMap { it.borders }.isNotEmpty())
        }
    }

    @Test
    fun `拆列省略折入本片的正负段距但保留前片已消费的内缩与尾距`() {
        val vertical = "<p class='v'>${"甲乙丙丁".repeat(6)}</p>"
        val cases = listOf(
            "<p style='height:30px;margin-bottom:7px'>前</p><div class='frame'>$vertical</div>" to 30f,
            "<p style='height:30px;margin-bottom:7px'>前</p>$vertical" to 30f,
            "<p style='height:30px;margin-bottom:-7px'>前</p><div class='frame'>$vertical</div>" to 30f,
            "<div class='frame'><p style='height:30px;margin-bottom:7px'>前</p>$vertical</div>" to 34f,
            "<div class='frame'><p style='height:30px;margin-bottom:7px'>前</p></div>$vertical" to 45f,
        )
        for ((mode, writingMode) in modes) for ((body, expectedTop) in cases) {
            withChapter(body, ".v { writing-mode:$mode;height:48px } .frame { border:1px solid red;padding:3px }") { chapter, styled ->
                val pages = paginateChapter(chapter, styled, 100, 140, measurer, trimTextEdges = false)
                assertTrue(pages.size > 1)
                val first = pages.first().lines.filter { it.writingMode == writingMode }
                assertTrue(first.isNotEmpty())
                first.forEach { assertEquals(expectedTop, it.rect.top) }
                val continued = pages.drop(1).flatMap { it.lines }.filter { it.writingMode == writingMode }
                assertTrue(continued.isNotEmpty())
                continued.forEach { assertEquals(0f, it.rect.top) }
                assertFlow(chapter, styled, pages)
            }
        }
    }

    @Test
    fun `单竖排事件仍保留min max约束且真实子块容器继续补作者高度`() {
        for ((constraint, expected) in listOf("min-height:80px" to 80f, "height:60px;max-height:40px" to 40f)) {
            withChapter("<p class='v'>甲</p><p>后</p>", ".v { writing-mode:vertical-lr;$constraint }") { chapter, styled ->
                val pages = paginateChapter(chapter, styled, 140, 150, measurer, trimTextEdges = false)
                assertEquals(expected, pages.single().lines.last().rect.top)
                assertFlow(chapter, styled, pages)
            }
        }
        withChapter("<div class='v'><p>甲</p></div><p>后</p>",
            ".v { writing-mode:vertical-lr;height:80px }") { chapter, styled ->
            val pages = paginateChapter(chapter, styled, 140, 150, measurer, trimTextEdges = false)
            assertEquals(80f, pages.single().lines.last().rect.top)
            assertFlow(chapter, styled, pages)
        }
        withChapter("<div class='v'>甲<div></div>乙</div><p>后</p>",
            ".v { writing-mode:vertical-lr;height:80px }") { chapter, styled ->
            val pages = paginateChapter(chapter, styled, 140, 150, measurer, trimTextEdges = false)
            assertEquals(80f, pages.single().lines.last().rect.top)
            assertFlow(chapter, styled, pages)
        }
    }

    @Test
    fun `嵌套avoid clone的搬移或超长恢复不回写已交付页且重排不重复读图`() {
        for (count in listOf(1, 14)) {
            val text = "甲乙丙丁戊己".repeat(count)
            val body = "<p style='height:70px'>前</p><div class='outer'><div class='inner'>" +
                "<p class='v'>$text<img src='x.png' style='width:10px;height:12px'/></p>" +
                "</div></div><p>后</p>"
            withChapter(body, ".outer,.inner { border:1px solid red;padding:2px;break-inside:avoid } " +
                ".v { writing-mode:vertical-rl }") { chapter, styled ->
                val delivered = mutableListOf<ReaderPage>()
                val prefixes = mutableListOf<Pair<List<ReaderPage>, List<List<Any?>>>>()
                val usage = mutableListOf<PreparedFlowUsage>()
                var reads = 0
                var completions = 0
                val bitmap = ImageBitmap(10, 12)
                val pages = paginateChapterWithCancellation(chapter, styled, 100, 100, measurer,
                    trimTextEdges = false, checkCancellation = {}, onStablePages = { added, complete ->
                        delivered.addAll(added)
                        prefixes += delivered.toList() to delivered.map(::value)
                        if (complete) completions++
                    }, onPreparedFlowUsage = { usage += it }, imageFor = { reads++; bitmap })
                assertEquals(1, reads)
                assertEquals(1, completions)
                assertEquals(pages.size, delivered.size)
                for ((prefix, values) in prefixes) {
                    assertEquals(pages.take(prefix.size).map(::value), values)
                    prefix.indices.forEach { assertSame(pages[it], prefix[it]) }
                }
                assertTrue(usage.last().peakQueuedEvents > 0)
                assertEquals(2, usage.last().clonedContainers)
                assertEquals(0, usage.last().queuedEvents)
                assertEquals(0L, usage.last().estimatedBytes)
                assertTrue(pages.flatMap { it.borders }.all { it.clone })
                assertTrue(pages.flatMap { it.lines }.all { it.rect.top >= 0f && it.rect.bottom <= 100f })
                if (count == 1) assertEquals("前", pages.first().sourceText)
                assertFlow(chapter, styled, pages)
            }
        }
    }

    @Test
    fun `稳定页观察者失败原样抛出且竖排准备引用全部释放`() {
        withChapter("<div class='frame'><p class='v'>${"甲乙丙丁".repeat(50)}</p></div>",
            ".frame { border:1px solid red } .v { writing-mode:vertical-rl }") { chapter, styled ->
            val original = IllegalStateException("竖排封页首次异常")
            val usage = mutableListOf<PreparedFlowUsage>()
            val thrown = assertFailsWith<IllegalStateException> {
                paginateChapterWithCancellation(chapter, styled, 64, 100, measurer,
                    checkCancellation = {}, onStablePages = { added, _ -> if (added.isNotEmpty()) throw original },
                    onPreparedFlowUsage = { usage += it })
            }
            assertSame(original, thrown)
            assertTrue(usage.last().peakEstimatedBytes > 0)
            assertEquals(0, usage.last().queuedEvents)
            assertEquals(0L, usage.last().estimatedBytes)
        }
    }

    private fun withChapter(body: String, css: String, test: (EpubChapter, StyledElement) -> Unit) =
        withEpubBook(progressBookEntries(listOf(body), baseCss + css)) { book ->
            val chapter = book.loadChapter(0)
            test(chapter, styleChapter(chapter))
        }

    private fun assertFlow(chapter: EpubChapter, styled: StyledElement, pages: List<ReaderPage>) {
        val expected = ChapterTextCoordinates(chapter, styled).text
        assertEquals(expected, pages.joinToString("") { it.sourceText })
        assertEquals(0, pages.first().firstOffset)
        assertEquals(expected.length, pages.last().endOffset)
        for ((before, after) in pages.zipWithNext()) assertEquals(before.endOffset, after.firstOffset)
        val cfi = ChapterCfiIndex(chapter)
        val index = ChapterPageIndex(chapter, pages)
        for ((number, page) in pages.withIndex()) {
            assertEquals(page.sourceText.length, page.endOffset - page.firstOffset)
            assertEquals(number, index.pageForCfi(assertNotNull(index.cfiForPage(number))))
            for (line in page.lines) {
                line.firstCfi?.let { assertNotNull(cfi.resolve(it)) }
                line.endCfi?.let { assertNotNull(cfi.resolve(it)) }
            }
        }
    }

    private fun value(page: ReaderPage): List<Any?> = listOf(
        page.firstOffset, page.endOffset, page.sourceText, page.firstCfi, page.endCfi,
        page.lines.map { line -> listOf(line.rect, line.baseline, line.layoutOrigin, line.sourceRuns, line.sourceMarkers,
            line.writingMode, line.verticalGlyphs.map { listOf(it.layoutStart, it.layoutEnd, it.rect, it.origin,
                it.rotationDegrees, it.scale, it.combined, it.layout.layoutInput.text.text) }, line.verticalRubies) },
        page.images, page.backgrounds, page.borders,
    )

    private val modes = listOf("vertical-rl" to CssWritingMode.VerticalRl, "vertical-lr" to CssWritingMode.VerticalLr)
}
