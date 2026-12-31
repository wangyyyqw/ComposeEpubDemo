package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssViewport
import dev.composeepub.demo.css.prepareStyledChapter
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.hitTest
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
    fun 竖排正文与块级译文从右向左续栏并按实际列宽绘制圆角背景() {
        val body = "<p>甲。<span><br/><span class='tr'>乙<br/>丙<br/>丁<br/>戊</span></span></p><p>己</p>"
        val css = ":root{--rgb:219,175,175;--a:12}body{-webkit-writing-mode:vertical-rl;" +
            "font-size:100%;font-family:serif-ja,serif;line-height:1.75}" +
            ".tr{display:block;margin:8px 0;padding:12px;border-radius:4px;" +
            "background:rgba(var(--rgb),calc(var(--a) * 1%))}"
        withChapter(body, css) { chapter ->
            val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f, paragraphSpacing = 10f)
            val root = prepareStyledChapter(chapter, 16f, null, reader, { null }, null, {},
                CssViewport(IntSize(164, 240))).root
            val pages = paginateChapterWithImageMetadata(chapter, root, 164, 240, measurer, trimTextEdges = true,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication, imageFor = { null })
            assertEquals(listOf("甲。\n乙\n丙\n丁\n", "戊己"), pages.map { it.sourceText })
            assertEquals(ChapterTextCoordinates(chapter, root).text, pages.joinToString("") { it.sourceText })
            // 正文用阅读行高 32px，块级译文仍按局部组件的 35px 续栏。
            assertEquals(listOf(132f, 85f, 50f, 15f), pages.first().lines.map { it.rect.left })
            assertEquals(listOf(117f, 73f), pages.last().lines.map { it.rect.left })
            assertEquals(listOf(0f, 20f, 20f, 20f), pages.first().lines.map { it.rect.top })
            assertEquals("vert", pages.first().lines.first().verticalGlyphs.last().layout.layoutInput.style.fontFeatureSettings)
            val expected = listOf(Rect(3f, 8f, 132f, 232f), Rect(105f, 8f, 164f, 232f))
            for ((index, page) in pages.withIndex()) {
                val background = page.backgrounds.single()
                assertEquals(0x1FDBAFAFu, background.color?.toArgb()?.toUInt())
                assertEquals(expected[index], background.rect)
                assertNotNull(background.backgroundBox?.radius)
                val line = page.lines.first { it.rect.top == 20f }
                val hit = page.hitTest(line.verticalGlyphs.first().rect.center, ChapterCfiIndex(chapter))
                assertEquals(line.firstOffset, hit?.offset)
            }
        }
    }

    @Test
    fun 整章竖排按阅读行高续栏并保留书内段距和首列缩进() {
        val body = "<h1>题</h1><p>甲</p><p><ruby>山<rt>音</rt></ruby>${"川".repeat(41)}距。</p>"
        val css = "html,body{writing-mode:vertical-rl;text-orientation:upright;line-height:1.9;margin:1em 1.5em}" +
            "h1{font-size:1.5em;margin:0 0 1em 0}p{margin:0 .6em;text-indent:2em}rt{font-size:.55em}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null,
                readerStyle = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f))
            val page = paginateChapterWithImageMetadata(chapter, styled, 358, 812, measurer,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication, imageFor = { null }).single()
            assertEquals(listOf(1, 2, 44, 46), page.lines.map { it.endOffset })
            assertEquals(1, page.lines[2].verticalRubies.size)
            val left = listOf(290.8f, 204.4f, 108.4f, 79.6f)
            page.lines.forEachIndexed { index, line ->
                assertEquals(left[index], line.rect.left, .01f)
                assertEquals(if (index == 0) 43.2f else 28.8f, line.rect.width, .01f)
            }
        }
    }

    @Test
    fun 整章竖排列长使用页高且保留注音和原文字形() {
        val text = "春夏秋冬春夏秋冬"
        withChapter("<p><ruby>山<rt>音</rt></ruby>$text</p><p>月</p>",
            "body{writing-mode:vertical-rl}rt{font-size:8px}") { chapter ->
            val root = styleChapter(chapter)
            val page = paginateChapterWithImageMetadata(chapter, root, 80, 180, measurer, trimTextEdges = false,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication, imageFor = { null }).single()
            assertEquals(2, page.lines.size)
            assertEquals(1, page.lines.first().verticalRubies.size)
            assertEquals(144f, page.lines.first().rect.height)
            assertEquals(0f, page.lines.last().rect.top)
            assertTrue(page.lines.first().rect.left >= page.lines.last().rect.right)
            assertTrue(page.verticalFlow)
        }
    }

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
    fun `阅读模式竖排书按内容净宽分片并保留全部注音`() {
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
            assertEquals(listOf(5, 19, 35, 51, 64, 78, 94, 108, 110, 113, 115, 119, 122, 125, 128, 131, 134, 137),
                pages[0].lines.map { it.endOffset })
            assertEquals(listOf(141, 145, 149, 153, 155, 158, 172, 188, 204, 221), pages[1].lines.map { it.endOffset })
            // 文档和段落保留书内字号的相对边距。拆列片也必须留在内容盒内。
            val right = 358f - 16f * (1.5f + .6f)
            val lines = pages.flatMap { it.lines }
            fun columns(start: Int, top: Float, edge: Float, vararg heights: Int) {
                heights.forEachIndexed { index, height ->
                    val rect = lines[start + index].rect
                    assertEquals(edge - index * 28.8f, rect.right, .5f)
                    assertEquals(top, rect.top, .5f)
                    assertEquals(28.8f, rect.width, .5f)
                    assertEquals(height.toFloat(), rect.height, .5f)
                    assertTrue(rect.bottom <= 812f)
                }
            }
            val title = lines.first().rect
            assertEquals(290.8f, title.left, .5f)
            assertEquals(0f, title.top, .5f)
            assertEquals(43.2f, title.width, .5f)
            assertEquals(135f, title.height, .5f)
            columns(1, 162f, right, 252, 288, 288, 234)
            columns(5, 450f, right, 252, 288, 252)
            columns(8, 738f, right, 36, 54, 36, 72, 54, 54, 54, 54, 54, 54)
            columns(18, 0f, right, 72, 72, 72, 72, 36, 54)
            columns(24, 72f, right, 252, 288, 288, 306)
            assertTrue(lines.drop(1).all { it.rect.left >= 358f - right && it.rect.right <= right + .01f })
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

    @Test
    fun 正式竖排长卷按净宽分页且续页克隆边框内缩() {
        val text = "山路松风".repeat(5)
        for ((mode, direction) in modes) withChapter("<p>前</p><div>$text</div><p>后</p>",
            "div{writing-mode:$mode;text-orientation:upright;height:64px;line-height:24px;" +
                "border:2px solid red;padding:10px;box-decoration-break:clone}") { chapter ->
            val pages = paginateChapterWithImageMetadata(chapter, styleChapter(chapter), 80, 160, measurer,
                trimTextEdges = false, checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication,
                imageFor = { null })
            assertSource(chapter, pages, "前${text}后")
            assertEquals(listOf(2, 2, 1), pages.map { page -> page.lines.count { it.writingMode == direction } })
            for (page in pages) {
                val frame = page.borders.single()
                assertTrue(frame.starts && frame.ends)
                assertEquals(88f, frame.rect.height, .01f)
                val columns = page.lines.filter { it.writingMode == direction }
                assertTrue(columns.all { it.rect.left >= 12f && it.rect.right <= 68f })
                assertEquals(frame.rect.top + 12f, columns.first().rect.top, .01f)
            }
            assertTrue(pages.first().borders.single().rect.top >= pages.first().lines.first().rect.bottom)
            assertEquals(pages.last().borders.single().rect.bottom, pages.last().lines.last().rect.top, .01f)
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
