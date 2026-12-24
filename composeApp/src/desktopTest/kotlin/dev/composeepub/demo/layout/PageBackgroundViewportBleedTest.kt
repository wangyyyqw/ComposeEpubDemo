package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.drawPaperPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface

/** `html` 与 `body` 同为整屏底色时，跨页后正文盒背景仍需覆盖整纸并与根背景一致合成。 */
class PageBackgroundViewportBleedTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `半透明整屏正文底跨页后在页中结束仍铺满整纸`() {
        // 两层 #FFD9D9D9 依次叠在白纸上：rgb(255, 218, 218)。
        val css = "html,body{margin:0;padding:0;width:100%;height:100%;background:#FFD9D9D9}" +
            "p{margin:0;font-size:18px;line-height:24px}"
        val body = (0 until 7).joinToString("") { "<p>甲</p>" }
        val pages = pages(css, body)
        assertTrue(pages.size >= 2, "正文应溢出到第二页，实际 ${pages.size} 页")
        for (page in pages) {
            assertEquals(allEdges, page.backgrounds.first().bleed, "整屏正文底应铺满整纸")
            pixels(page) { color ->
                // 纸面四边、正文区空白和页尾空白都应是同一合成底色。
                for (x in listOf(2, 5, 80, 114, 117)) for (y in listOf(2, 10, 25, 120, 145, 157)) {
                    assertEquals(0xFFFFDADA.toInt(), color(x, y), "($x,$y) 应保持两层合成底色")
                }
            }
        }
        // 第二页正文在视口内提前结束，页尾空白仍应是同一底色而非回退到单层根背景。
        pixels(pages[1]) { color -> assertEquals(0xFFFFDADA.toInt(), color(80, 120)) }
    }

    @Test
    fun `未铺满视口的正文背景保持内容盒范围`() {
        val css = "html,body{margin:0;padding:0;width:100%;height:100%}" +
            "html{background:#0000ff}body{background:#ff0000;height:80px}" +
            "p{margin:0;font-size:18px;line-height:24px}"
        val body = "<p>甲</p><p>乙</p>"
        val pages = pages(css, body)
        assertEquals(1, pages.size)
        pixels(pages[0]) { color ->
            assertEquals(Color.Red.toArgb(), color(50, 30), "正文盒内应保留自身的红色背景")
            assertEquals(Color.Blue.toArgb(), color(5, 30), "纸张边距只保留根背景")
            assertEquals(Color.Blue.toArgb(), color(50, 120), "超出正文盒高度后只保留根背景")
        }
    }

    private fun pages(css: String, body: String): List<ReaderPage> {
        val entries = progressBookEntries(listOf(body), css)
        lateinit var result: List<ReaderPage>
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
            result = paginateChapterWithImageMetadata(
                chapter, styled.root, 100, 120, measurer, trimTextEdges = true,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication,
                paperBounds = Rect(-10f, -20f, 110f, 140f),
            )
        }
        return result
    }

    private fun pixels(page: ReaderPage, verify: ((Int, Int) -> Int) -> Unit) {
        Surface.makeRasterN32Premul(120, 160).use { surface ->
            val paint = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(120f, 160f)) {
                drawPaperPage(page, 0f, Offset(10f, 20f), paint)
            }
            Bitmap().use { pixels ->
                check(pixels.allocPixels(surface.imageInfo))
                surface.makeImageSnapshot().use { check(it.readPixels(pixels)) }
                verify { x, y -> pixels.getColor(x, y) }
            }
        }
    }
}
