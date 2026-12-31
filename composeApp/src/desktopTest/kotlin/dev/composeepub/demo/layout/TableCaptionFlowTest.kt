package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.ApplicationFontAsset
import dev.composeepub.demo.ui.ApplicationFontSupply
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.ByteString.Companion.toByteString

class TableCaptionFlowTest {
    private val baseCss = "html,body,p,table,caption,td {margin:0;padding:0} " +
        "body {font-size:16px;line-height:27.2px} table {width:180px;border-spacing:0} " +
        "td {background:white} caption {font-size:16px;line-height:27.2px;padding:3px;border:2px solid black;background:blue}"

    @Test
    fun `上置caption外margin推动表体但不进入背景边框矩形`() {
        render("top", "margin-top:5px;margin-bottom:8px") { _, pages ->
            val page = pages.single()
            val caption = page.backgrounds.single { it.color == Color.Blue }.rect
            val cell = page.backgrounds.single { it.color == Color.White }.rect
            val line = page.tableLines.single { it.textLayout.layoutInput.text.text == "题" }
            assertEquals(page.lines.first().rect.bottom + 5.625f, caption.top, .5f)
            assertEquals(caption.bottom + 9f, cell.top, .5f)
            assertEquals(line.rect.height + 10.75f, caption.height, .5f)
            assertEquals(caption, page.borders.single { it.rect == caption }.rect)
            assertEquals(cell.bottom, page.lines.last().rect.top, .5f)
        }
    }

    @Test
    fun `下置caption外margin推动后文且绘制盒从上外margin后开始`() {
        render("bottom", "margin-top:5px;margin-bottom:8px") { _, pages ->
            val page = pages.single()
            val caption = page.backgrounds.single { it.color == Color.Blue }.rect
            val cell = page.backgrounds.single { it.color == Color.White }.rect
            val line = page.tableLines.single { it.textLayout.layoutInput.text.text == "题" }
            assertEquals(cell.bottom + 5.625f, caption.top, .5f)
            assertEquals(caption.bottom + 9f, page.lines.last().rect.top, .5f)
            assertEquals(line.rect.height + 10.75f, caption.height, .5f)
        }
    }

    @Test
    fun `阅读字号18时表题保留书内字号行高和相对外边距`() {
        render("top", "margin-bottom:.5em") { _, pages ->
            val page = pages.single()
            val caption = page.tableLines.single { it.textLayout.layoutInput.text.text == "题" }
            val paint = page.backgrounds.single { it.color == Color.Blue }.rect
            val cell = page.backgrounds.single { it.color == Color.White }.rect
            assertEquals(16.sp, caption.textLayout.layoutInput.style.fontSize)
            assertEquals(27.2.sp, caption.textLayout.layoutInput.style.lineHeight)
            assertEquals(paint.bottom + 8f, cell.top, .5f)
        }
    }

    @Test
    fun `上下caption跨页只消费一次外margin且所有来源与CFI保持原值`() {
        for (side in listOf("top", "bottom")) {
            var before = emptyList<ReaderPage>()
            render(side, "", rows = 8, height = 110) { _, pages -> before = pages }
            render(side, "margin-top:5px;margin-bottom:8px", rows = 8, height = 110) { chapter, pages ->
                assertTrue(pages.size > 1)
                assertEquals(before.joinToString("") { it.sourceText }, pages.joinToString("") { it.sourceText })
                assertEquals(1, pages.flatMap { it.tableLines }.count { it.textLayout.layoutInput.text.text == "题" })
                val capPage = pages.single { page -> page.tableLines.any { it.textLayout.layoutInput.text.text == "题" } }
                val caption = capPage.backgrounds.single { it.color == Color.Blue }.rect
                val cells = capPage.backgrounds.filter { it.color == Color.White }.map { it.rect }
                if (side == "top") assertEquals(caption.bottom + 9f, cells.minOf { it.top }, .5f)
                else assertEquals(cells.maxOf { it.bottom } + 5.625f, caption.top, .5f)
                assertEquals(before.flatMap { it.tableLines }.sortedBy { it.firstOffset }.map { it.sourceRuns },
                    pages.flatMap { it.tableLines }.sortedBy { it.firstOffset }.map { it.sourceRuns })
                val cfi = ChapterCfiIndex(chapter)
                for (page in pages) for (line in page.lines + page.tableLines) {
                    assertNotNull(cfi.resolve(assertNotNull(line.firstCfi)))
                    assertNotNull(cfi.resolve(assertNotNull(line.endCfi)))
                }
            }
        }
    }

    private fun render(side: String, margins: String, rows: Int = 1, height: Int = 400,
        test: (EpubChapter, List<ReaderPage>) -> Unit) {
        val body = "<p>前</p><table><caption>题</caption>" +
            (0 until rows).joinToString("") { "<tr><td>格$it</td></tr>" } + "</table><p>后</p>"
        withEpubBook(progressBookEntries(listOf(body), baseCss + "caption {caption-side:$side;$margins}")) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseFontSize = 16f, baseLineHeight = null,
                readerStyle = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f), loadResource = book::readResource)
            val bytes = syntheticTrueTypeFont()
            val supply = ApplicationFontSupply(listOf(400, 700).map { weight ->
                ApplicationFontAsset("caption-$weight.ttf", "builtin_song", weight, FontStyle.Normal,
                    bytes.size.toLong(), bytes.toByteString().sha256().hex())
            }) { bytes }
            val platform = desktopReaderFontPlatform(supply)
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val pages = paginateChapter(chapter, styled.root, 220, height,
                    TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve, trimTextEdges = false)
                test(chapter, pages)
            } finally { lease.close(); fonts.close() }
        }
    }
}
