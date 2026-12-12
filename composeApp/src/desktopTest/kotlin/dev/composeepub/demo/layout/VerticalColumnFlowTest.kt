package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.paintDisplayBoxPage
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class VerticalColumnFlowTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val baseCss = "html,body,p,div {margin:0;padding:0} " +
        "body {font-family:monospace;font-size:16px;line-height:24px;text-align:left}"

    @Test
    fun `正式竖排仅重分列时省略注音且不污染原段落和普通排版`() {
        val body = "<p>甲乙丙丁<ruby>山<rt>音</rt></ruby>川异域</p>"
        for ((mode, _) in modes) withChapter(body,
            "p{writing-mode:$mode;text-orientation:upright;height:64px}rt{font-size:10px;color:red}",
        ) { chapter ->
            val styled = styleChapter(chapter)
            fun pages(w: Int, h: Int, contract: ChapterLayoutContract = ChapterLayoutContract.FrozenPublication) =
                paginateChapterWithImageMetadata(chapter, styled, w, h, measurer, trimTextEdges = false,
                    checkCancellation = {}, layoutContract = contract, imageFor = { null })
            val full = pages(144, 128).single()
            assertTrue(full.lines.size > 1)
            assertTrue(full.lines.all { it.verticalFragment == null })
            assertEquals(1, full.lines.drop(1).sumOf { it.verticalRubies.size })
            assertTrue(hasRubyInk(full))
            for (split in listOf(pages(144, 48), pages(40, 128))) {
                assertSource(chapter, split, "甲乙丙丁山川异域")
                assertTrue(split.flatMap { it.lines }.all { it.verticalRubies.isEmpty() && it.verticalFragment != null })
                assertTrue(split.none(::hasRubyInk))
                val scroll = ScrollChapterLayout.fromPages(0, split)
                assertTrue(scroll.segments.none { hasRubyInk(it.content) })
            }
            val raw = pages(144, 48, ChapterLayoutContract.RawViewport)
            assertEquals(1, raw.flatMap { it.lines }.sumOf { it.verticalRubies.size })
            assertTrue(hasRubyInk(pages(144, 128).single()))
        }
    }

    private fun hasRubyInk(page: ReaderPage): Boolean {
        val image = paintDisplayBoxPage(page)
        return image.getRGB(0, 0, image.width, image.height, null, 0, image.width).any {
            (it shr 16 and 255) > (it shr 8 and 255) + 64
        }
    }

    @Test
    fun `冻结竖排书的标题四段注音和页底拆列保持两页及全部列区间`() {
        val body = "<h1>竖排与注音</h1>" +
            "<p>这一段用于检查竖排方向。文字应当从上往下排列，行与行之间由右向左推进。标点符号需要随文字旋转或保持直立，不能压在字上。</p>" +
            "<p>这里有注音：<ruby>山<rt>shān</rt></ruby><ruby>川<rt>chuān</rt></ruby>" +
            "<ruby>异<rt>yì</rt></ruby><ruby>域<rt>yù</rt></ruby>，四个字各带一段拼音。注音应当出现在字的右侧上方，不挤占正文的行距。</p>" +
            "<p>标点测试：「引号」、顿号、逗号，句号。分号；冒号：问号？叹号！破折号——省略号……以及括号（如此）。</p>" +
            "<p>竖排时，英文与数字通常需要横排或整体旋转。这里放一组数字：一二三四五，六七八九十。再放一组阿拉伯数字：2026 年 10 月。</p>"
        val css = "html,body {writing-mode:vertical-rl;text-orientation:upright;line-height:1.9;margin:1em 1.5em;font-family:serif} " +
            "h1 {font-size:1.5em;margin:0 0 1em 0;text-align:start} p {margin:0 .6em;text-indent:2em} " +
            "ruby {ruby-position:over} rt {font-size:.55em}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null,
                readerStyle = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f))
            val pages = paginateChapter(chapter, styled, 358, 812, measurer)
            assertEquals(2, pages.size)
            // 取自冻结 macOS 证据的原文边界；几何继续使用 0.5 CSS px 容差。
            assertEquals(listOf(5, 19, 35, 51, 64, 78, 94, 108, 110, 113, 115, 119, 122, 125, 128, 131, 134, 137, 141, 145),
                pages[0].lines.map { it.endOffset })
            assertEquals(listOf(149, 153, 155, 158, 172, 188, 204, 221), pages[1].lines.map { it.endOffset })
            assertEquals(290.8f, pages[0].lines[0].rect.left, .5f)
            assertEquals(0f, pages[0].lines[0].rect.top, .5f)
            assertEquals(295.6f, pages[0].lines[1].rect.left, .5f)
            assertEquals(162f, pages[0].lines[1].rect.top, .5f)
            assertEquals(350.4f, pages[0].lines[8].rect.left, .5f)
            assertEquals(738f, pages[0].lines[8].rect.top, .5f)
            assertEquals(72f, pages[1].lines[4].rect.top, .5f)
            val rectangles = listOf(
                listOf(290.8f, 0f, 43.2f, 135f), listOf(295.6f, 162f, 28.8f, 252f),
                listOf(266.8f, 162f, 28.8f, 288f), listOf(238f, 162f, 28.8f, 288f),
                listOf(209.2f, 162f, 28.8f, 234f), listOf(295.6f, 450f, 28.8f, 252f),
                listOf(266.8f, 450f, 28.8f, 288f), listOf(238f, 450f, 28.8f, 252f),
                listOf(350.4f, 738f, 28.8f, 36f), listOf(321.6f, 738f, 28.8f, 54f),
                listOf(292.8f, 738f, 28.8f, 36f), listOf(264f, 738f, 28.8f, 72f),
                listOf(235.2f, 738f, 28.8f, 54f), listOf(206.4f, 738f, 28.8f, 54f),
                listOf(177.6f, 738f, 28.8f, 54f), listOf(148.8f, 738f, 28.8f, 54f),
                listOf(120f, 738f, 28.8f, 54f), listOf(91.2f, 738f, 28.8f, 54f),
                listOf(62.4f, 738f, 28.8f, 72f), listOf(33.6f, 738f, 28.8f, 72f),
                listOf(295.6f, 0f, 28.8f, 72f), listOf(266.8f, 0f, 28.8f, 72f),
                listOf(238f, 0f, 28.8f, 36f), listOf(209.2f, 0f, 28.8f, 54f),
                listOf(295.6f, 72f, 28.8f, 252f), listOf(266.8f, 72f, 28.8f, 288f),
                listOf(238f, 72f, 28.8f, 288f), listOf(209.2f, 72f, 28.8f, 306f),
            )
            for ((line, rect) in pages.flatMap { it.lines }.zip(rectangles)) {
                assertEquals(rect[0], line.rect.left, .5f)
                assertEquals(rect[1], line.rect.top, .5f)
                assertEquals(rect[2], line.rect.width, .5f)
                assertEquals(rect[3], line.rect.height, .5f)
            }
            assertEquals(4, pages.flatMap { it.lines }.sumOf { it.verticalRubies.size })
            val source = ChapterTextCoordinates(chapter, styled).text
            assertEquals(221, source.length)
            assertSource(chapter, pages, source)
        }
    }

    @Test
    fun `默认列长取内容宽且html内缩不与body重复叠加`() {
        for ((mode, direction) in modes) {
            val text = "甲乙丙丁戊己庚辛壬癸子丑寅卯辰巳"
            withChapter("<p>$text</p>", "html,body {writing-mode:$mode;margin:4px}") { chapter ->
                val pages = paginate(chapter, 200, 400)
                assertEquals(1, pages.size)
                val columns = pages.single().lines
                assertEquals(listOf(0 to 12, 12 to 16), columns.map { it.firstOffset to it.endOffset })
                assertTrue(columns.all { it.rect.top == 0f && it.writingMode == direction })
                assertEquals(if (direction == CssWritingMode.VerticalRl) 196f else 4f,
                    if (direction == CssWritingMode.VerticalRl) columns.first().rect.right else columns.first().rect.left, .01f)
                assertSource(chapter, pages, text)
            }
        }
    }

    @Test
    fun `局部余高只重排当前段而后继段恢复自己的初排列长`() {
        val narrow = "天地玄黄宇宙洪荒".repeat(14)
        val tail = "甲乙丙丁戊己庚辛壬癸子丑寅卯辰巳"
        withChapter("<p class='lead'>前</p><p class='v'>$narrow</p><p class='v'>$tail</p>",
            ".lead {height:76px} .v {writing-mode:vertical-rl}") { chapter ->
            val pages = paginate(chapter, 64, 140, trim = false)
            val first = pages.first().lines.filter { it.writingMode == CssWritingMode.VerticalRl }
            assertTrue(first.isNotEmpty())
            assertTrue(first.all { it.rect.top == 76f && it.rect.height <= 64f })
            val tailColumns = pages.flatMap { it.lines }.filter { it.firstOffset >= narrow.length + 1 }
            assertTrue(tailColumns.isNotEmpty())
            assertTrue(tailColumns.any { it.endOffset - it.firstOffset == 4 })
            assertSource(chapter, pages, "前$narrow$tail")
        }
    }

    @Test
    fun `按页宽切列后过宽列带从内容左缘展开而末片仍靠内容右缘`() {
        val text = "甲乙丙丁".repeat(30)
        withChapter("<p class='v'>$text</p>",
            ".v {writing-mode:vertical-rl;height:32px;margin-left:10px;margin-right:10px}") { chapter ->
            val pages = paginate(chapter, 100, 140, trim = false)
            assertTrue(pages.size > 1)
            assertEquals(4, pages.first().lines.size)
            assertEquals(106f, pages.first().lines.first().rect.right, .01f)
            assertEquals(10f, pages.first().lines.last().rect.left, .01f)
            assertSource(chapter, pages, text)
        }
    }

    @Test
    fun `缩进ruby混合方向和代理对跨页仍逐字连续且CFI可往返`() {
        for ((mode, direction) in modes) {
            val body = "<ruby>山𠮷<rt>shan</rt></ruby><span style='text-orientation:upright'>AB</span>" +
                "<span style='text-orientation:sideways'>水</span>😀" + "甲乙丙丁戊己庚辛".repeat(12)
            val text = "山𠮷AB水😀" + "甲乙丙丁戊己庚辛".repeat(12)
            withChapter("<p>$body</p>", "p {writing-mode:$mode;height:48px;text-indent:16px} rt {font-size:8px}") { chapter ->
                val pages = paginate(chapter, 100, 100)
                assertTrue(pages.size > 1)
                val columns = pages.flatMap { it.lines }
                assertTrue(columns.all { it.writingMode == direction })
                // 首列因缩进只容纳两个 scalar；增补字占两个 UTF-16 单元，边界应为 3。
                assertEquals(3, columns.first().endOffset)
                assertEquals(listOf("山", "𠮷"), columns.first().verticalGlyphs.map { it.layout.layoutInput.text.text })
                val glyphs = columns.flatMap { it.verticalGlyphs }
                assertEquals(text, glyphs.joinToString("") { it.layout.layoutInput.text.text })
                assertEquals(0f, glyphs.single { it.layout.layoutInput.text.text == "A" }.rotationDegrees)
                assertEquals(90f, glyphs.single { it.layout.layoutInput.text.text == "水" }.rotationDegrees)
                val ruby = columns.flatMap { it.verticalRubies }
                assertEquals(1, ruby.size)
                assertEquals("shan", ruby.single().glyphs.joinToString("") { it.layout.layoutInput.text.text })
                assertSource(chapter, pages, text)
            }
        }
    }

    @Test
    fun `竖排局部重排取消后页数来源和几何均可恢复`() {
        val text = "甲𠮷😀乙丙丁戊己庚辛".repeat(40)
        withChapter("<p style='height:76px'>前</p><p class='v'>$text</p>",
            ".v {writing-mode:vertical-rl}") { chapter ->
            val styled = styleChapter(chapter)
            val expected = paginateChapter(chapter, styled, 100, 140, measurer)
            var checks = 0
            assertFailsWith<CancellationException> {
                paginateChapterWithCancellation(chapter, styled, 100, 140, measurer, checkCancellation = {
                    if (++checks == 200) throw CancellationException("取消竖排重排")
                })
            }
            assertEquals(200, checks)
            val actual = paginateChapter(chapter, styled, 100, 140, measurer)
            assertEquals(expected.map { it.lines.map { line -> line.rect } }, actual.map { it.lines.map { line -> line.rect } })
            assertEquals(expected.map { it.firstCfi to it.endCfi }, actual.map { it.firstCfi to it.endCfi })
            assertSource(chapter, actual, "前$text")
        }
    }

    private fun withChapter(body: String, css: String, test: (EpubChapter) -> Unit) =
        withEpubBook(progressBookEntries(listOf(body), baseCss + css)) { test(it.loadChapter(0)) }

    private fun paginate(chapter: EpubChapter, width: Int, height: Int, trim: Boolean = true) =
        paginateChapter(chapter, styleChapter(chapter), width, height, measurer, trimTextEdges = trim)

    private fun assertSource(chapter: EpubChapter, pages: List<ReaderPage>, text: String) {
        assertEquals(text, pages.joinToString("") { it.sourceText })
        val cfi = ChapterCfiIndex(chapter)
        var offset = 0
        for (page in pages) {
            assertEquals(offset, page.firstOffset)
            for (line in page.lines) {
                assertEquals(offset, line.firstOffset)
                assertEquals(text.substring(line.firstOffset, line.endOffset),
                    line.sourceRuns.joinToString("") { run ->
                        line.textLayout.layoutInput.text.text.substring(run.layoutStart, run.layoutEnd)
                    })
                offset = line.endOffset
                assertNotNull(cfi.resolve(assertNotNull(line.firstCfi)))
                assertNotNull(cfi.resolve(assertNotNull(line.endCfi)))
            }
            assertEquals(offset, page.endOffset)
            assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
        }
        assertEquals(text.length, offset)
    }

    private val modes = listOf("vertical-rl" to CssWritingMode.VerticalRl, "vertical-lr" to CssWritingMode.VerticalLr)
}
