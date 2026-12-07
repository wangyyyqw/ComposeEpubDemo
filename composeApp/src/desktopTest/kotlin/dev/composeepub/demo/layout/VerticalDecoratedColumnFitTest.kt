package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.capture.encodeJson
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 装饰盒按真实列高判断余高，不能用截短的流占高掩盖列框溢出。 */
class VerticalDecoratedColumnFitTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `短嵌套avoid装饰盒的三em列不能挤入不足余高`() = checkColumns(1, 70, true)

    @Test
    fun `超长嵌套avoid装饰盒恢复分页后列仍不越页`() = checkColumns(14, 70, true)

    @Test
    fun `不带avoid的clone装饰盒也按实际列高搬页`() = checkColumns(14, 82, false)

    private fun checkColumns(count: Int, prefixHeight: Int, avoid: Boolean) {
        val text = "甲乙丙丁戊己".repeat(count)
        val body = "<p style='height:${prefixHeight}px'>前</p><div class='outer'><div class='inner'>" +
            "<p class='v'>$text<img src='x.png' style='width:10px;height:12px'/></p></div></div><p>后</p>"
        val css = "html,body,p,div {margin:0;padding:0} body {font-size:16px;line-height:20px} " +
            ".outer,.inner {border:1px solid red;padding:2px;" +
            (if (avoid) "break-inside:avoid" else "box-decoration-break:clone") +
            "} .v {writing-mode:vertical-rl}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val bitmap = ImageBitmap(10, 12)
            val pages = paginateChapter(chapter, styleChapter(chapter), 100, 100, measurer,
                trimTextEdges = false, imageFor = { bitmap })
            println("C7_BOUNDARY|" + encodeJson(mapOf("count" to count, "prefixHeight" to prefixHeight,
                "avoid" to avoid, "pageCount" to pages.size, "pages" to pages.map { page ->
                    mapOf("sourceText" to page.sourceText, "columns" to page.lines.filter {
                        it.writingMode == CssWritingMode.VerticalRl
                    }.map { line -> mapOf("range" to listOf(line.firstOffset, line.endOffset),
                        "top" to line.rect.top, "height" to line.rect.height, "bottom" to line.rect.bottom) })
                })))
            assertEquals("前", pages.first().sourceText)
            assertTrue(pages.flatMap { it.lines }.all { it.rect.top >= 0f && it.rect.bottom <= 100f })
            assertEquals("前$text\uFFFC后", pages.joinToString("") { it.sourceText })
            assertTrue(pages.flatMap { it.borders }.all { it.clone })
        }
    }
}
