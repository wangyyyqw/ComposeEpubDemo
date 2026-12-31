package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class NarrowFloatPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val baseCss = "html,body,p,div {margin:0;padding:0} " +
        "body {font-family:monospace;font-size:16px;line-height:24px;text-align:left} " +
        ".left {float:left;background:red} .right {float:right;background:blue}"

    @Test
    fun 负右边距标题与十二个单字宽浮动并排且清除后恢复正文() {
        val columns = List(12) { if (it == 4) "春江水暖。" else "花开。" }
        val body = "<div class='title'>山水</div><div>" +
            columns.joinToString("") { "<p>$it</p>" } + "<div style='clear:both'></div></div><div>末</div>"
        val css = ".title {float:right;width:20px;padding:0 15px;margin:0 -20px 0 10px;font-size:20px} " +
            "p {float:right;width:1em;font-size:12px;line-height:14px;margin:48px 4px 0 0}"
        withChapter(body, css) { chapter ->
            val pages = paginate(chapter, 300, 150)
            val lines = pages.single().lines
            assertEquals(285f, lines.first().rect.left, .5f)
            var offset = 2
            columns.forEachIndexed { index, text ->
                val line = lines.first { it.firstOffset == offset }
                assertEquals(244f - index * 16f, line.rect.left, .5f)
                assertEquals(48f, line.rect.top, .5f)
                offset += text.length
            }
            assertEquals(0f, lines.last().rect.left, .5f)
            assertEquals(118f, lines.last().rect.top, .5f)
            assertSource(chapter, pages, "山水" + columns.joinToString("") + "末")
        }
    }

    @Test
    fun `正式calc双浮动结构在盒底恢复首行宽度和原文区间`() {
        val text = "这段正文绕过左右两个装饰浮动，核对背景、边框与透明度。".repeat(6)
        val body = "<h1>长度与浮动验收</h1><div class='frame'><div class='left'>左侧浮动😀</div>" +
            "<div class='right'>右侧浮动</div><p>$text</p></div>"
        val css = "html,body,p,h1 {margin:0;padding:0} body {font-size:18px;line-height:1.6} h1 {margin-bottom:1em} " +
            ".frame {width:calc(100% - 8px);margin-left:4px} .left,.right {width:calc(50% - 24px);" +
            "height:calc(2em + 24px);padding:4px;border:2px solid #333;opacity:.65} " +
            ".left {float:left;background:#ef6a55} .right {float:right;background:#4c89d8} " +
            "p {text-indent:2ex}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null,
                readerStyle = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f))
            val pages = paginateChapterWithImageMetadata(chapter, styled, 358, 812, measurer,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication)
            val page = pages.first()
            val first = page.lines.first { it.firstOffset == 17 }
            // 2ex 按正文 18px 换算，4px 外距与 calc 中的固定项不跟随字号放大。
            assertEquals(35, first.endOffset)
            assertEquals(22f, first.rect.left, .5f)
            assertEquals(332f, first.rect.width, .5f)
            assertEquals(page.backgrounds.maxOf { it.rect.bottom }, first.rect.top, .5f)
            assertSource(chapter, pages, "长度与浮动验收左侧浮动😀右侧浮动$text")
        }
    }

    @Test
    fun `间隙不足正文下限时等待最近碰撞底边并继续利用另一侧空间`() {
        val text = "甲乙丙丁戊己庚辛壬癸".repeat(5)
        withChapter("<div class='left'></div><div class='right'></div><p>$text</p>",
            ".left,.right {width:130px} .left {height:60px} .right {height:100px}") { chapter ->
            val pages = paginate(chapter, 300, 240)
            val lines = pages.flatMap { it.lines }
            assertEquals(60f, lines.first().rect.top, .5f)
            assertEquals(0f, lines.first().rect.left, .5f)
            assertTrue(lines.first().rect.right <= 170f + .5f)
            assertSource(chapter, pages, text)
        }
    }

    @Test
    fun `相同间隙随正文字号决定绕排或等待而非固定像素阈值`() {
        for ((size, expectedTop) in listOf(16 to 0f, 24 to 60f)) {
            withChapter("<div class='left'></div><div class='right'></div><p>甲乙丙丁戊己</p>",
                ".left,.right {width:130px;height:60px} p {font-size:${size}px}") { chapter ->
                val pages = paginate(chapter, 320, 200)
                assertEquals(expectedTop, pages.first().lines.first().rect.top, .5f)
                assertSource(chapter, pages, "甲乙丙丁戊己")
            }
        }
    }

    @Test
    fun `作者声明段宽仍允许较窄间隙且首行缩进只消费一次`() {
        withChapter("<div class='left'></div><div class='right'></div><p>甲乙丙丁戊己庚辛</p>",
            ".left,.right {width:130px;height:60px} p {width:100%;text-indent:16px}") { chapter ->
            val pages = paginate(chapter, 300, 200)
            val lines = pages.flatMap { it.lines }
            assertEquals(0f, lines.first().rect.top, .5f)
            assertEquals(146f, lines.first().rect.left, .5f)
            assertEquals(1, lines.first().endOffset)
            assertEquals(130f, lines[1].rect.left, .5f)
            assertSource(chapter, pages, "甲乙丙丁戊己庚辛")
        }
    }

    @Test
    fun `等待期间不消费首行缩进且空浮动不制造文字CFI`() {
        withChapter("<div class='left'></div><div class='right'></div><p>甲𠮷😀乙丙丁</p>",
            ".left,.right {width:130px;height:60px} p {text-indent:16px}") { chapter ->
            val pages = paginate(chapter, 300, 200)
            val first = pages.first().lines.first()
            assertEquals(60f, first.rect.top, .5f)
            assertEquals(16f, first.rect.left, .5f)
            assertEquals(0, first.firstOffset)
            assertTrue(pages.flatMap { it.lines }.all { it.sourceRuns.isNotEmpty() })
            assertSource(chapter, pages, "甲𠮷😀乙丙丁")
        }
    }

    @Test
    fun `被窄间隙阻塞到页底后跨页原文连续且取消恢复相同几何`() {
        val text = "甲𠮷😀乙丙丁戊己庚辛".repeat(30)
        withChapter("<p style='height:40px'>前</p><div class='left'></div><div class='right'></div><p>$text</p>",
            ".left,.right {width:130px;height:50px}") { chapter ->
            val styled = styleChapter(chapter)
            val expected = paginateChapter(chapter, styled, 300, 100, measurer, trimTextEdges = false)
            var checks = 0
            assertFailsWith<CancellationException> {
                paginateChapterWithCancellation(chapter, styled, 300, 100, measurer, trimTextEdges = false,
                    checkCancellation = { if (++checks == 200) throw CancellationException("取消窄间隙绕排") })
            }
            val actual = paginateChapter(chapter, styled, 300, 100, measurer, trimTextEdges = false)
            assertEquals(expected.map { it.lines.map { line -> line.rect } }, actual.map { it.lines.map { line -> line.rect } })
            assertEquals(expected.map { it.firstCfi to it.endCfi }, actual.map { it.firstCfi to it.endCfi })
            assertSource(chapter, actual, "前$text")
        }
    }

    private fun withChapter(body: String, css: String, test: (EpubChapter) -> Unit) =
        withEpubBook(progressBookEntries(listOf(body), baseCss + css)) { test(it.loadChapter(0)) }

    private fun paginate(chapter: EpubChapter, width: Int, height: Int) =
        paginateChapter(chapter, styleChapter(chapter), width, height, measurer, trimTextEdges = false)

    private fun assertSource(chapter: EpubChapter, pages: List<ReaderPage>, text: String) {
        assertEquals(text, pages.joinToString("") { it.sourceText })
        val cfi = ChapterCfiIndex(chapter)
        var offset = 0
        for (page in pages) {
            assertEquals(offset, page.firstOffset)
            for (line in page.lines) {
                assertEquals(offset, line.firstOffset)
                offset = line.endOffset
                assertNotNull(cfi.resolve(assertNotNull(line.firstCfi)))
                assertNotNull(cfi.resolve(assertNotNull(line.endCfi)))
            }
            assertEquals(offset, page.endOffset)
        }
        assertEquals(text.length, offset)
    }
}
