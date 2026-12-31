package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.decodeDisplayBoxOriginal
import dev.composeepub.demo.ui.displayBoxPng
import dev.composeepub.demo.ui.paintDisplayBoxPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ComplexContainerPaintTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val css = "*{font-family:monospace;font-size:12px;line-height:16px;margin:0;padding:0}" +
        "table{width:100%;border-collapse:collapse;table-layout:fixed}.cols{column-count:2;column-gap:20px}" +
        ".row{display:flex}.row>div{flex:1;min-width:0}img{width:24px;height:12px}" +
        ".left{float:left;width:40%}.left img{float:right}.right{float:right;width:20%}.clear{clear:right}"
    private val picture = "<img src='test.png'/>"
    private val rows = (1..18).joinToString("") { "<p>行$it</p>" }

    @Test
    fun 普通正文与居中段落在四十字前后各自保持分页间距() {
        val body = (39..41).joinToString("") { "<p>${"文".repeat(it)}</p>" }
        val reader = CssReaderStyle(fontSize = 24f, lineHeightMultiplier = 2f, paragraphSpacing = 10f)
        for (decoration in listOf("", "border:1px solid", "padding-left:2px")) {
            for (align in listOf("left", "center")) {
                val rules = "p{font-size:14px;line-height:20px;margin:3px;text-align:$align;$decoration}"
                withEpubBook(progressBookEntries(listOf(body), rules)) { book ->
                    val chapter = book.loadChapter(0)
                    val styled = styleChapter(chapter, reader)
                    val pages = paginateChapterWithImageMetadata(chapter, styled, 1000, 90, measurer,
                        trimTextEdges = false, checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication,
                        imageFor = { null })
                    // 居中、带框或带横向内距的短题保留 20px 行高，超过四十字再回到 48px。
                    val expected = if (align == "left" && decoration.isEmpty()) listOf(39, 40, 41) else listOf(79, 41)
                    assertEquals(expected, pages.map { page -> page.sourceText.count { it == '文' } }, rules)
                }
            }
        }
    }

    @Test
    fun 窄宽屏和放大字号下跨页容器的图片实绘与点击一致() {
        val flex = "<div class='row'><div><p>${picture}首</p>$rows<p>${picture}尾</p></div><div>短</div></div>"
        val table = "<table><thead><tr><th colspan='2'>表头</th></tr></thead><tbody>" +
            "<tr><td rowspan='2'>$flex</td><td>甲</td></tr><tr><td>乙</td></tr></tbody></table>"
        val floats = "<div class='left'>$picture<p>绕排</p><p class='clear'>图注</p>$rows</div>" +
            "<div class='right'>$rows</div><p>${"外侧正文".repeat(40)}</p>"
        val columns = "<div class='cols'><p>前</p>$table<p>后</p></div>"
        for (width in listOf(320, 420)) for (size in listOf(16f, 24f)) {
            val lead = 160 - size.toInt()
            for (prefix in listOf("", "<p style='height:${lead}px'>引</p>")) {
                for (body in listOf(flex, table, columns, floats)) {
                    verify(prefix + body, width, size)
                }
            }
        }
    }

    private fun verify(body: String, width: Int, size: Float) {
        val entries = progressBookEntries(listOf(body), css) + ("OPS/test.png" to displayBoxPng(24, 12))
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, CssReaderStyle(fontSize = size, lineHeightMultiplier = null))
            val pages = paginateChapterWithImageMetadata(chapter, styled, width, 160, measurer,
                trimTextEdges = false, checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication,
                imageFor = { book.readResource(it)?.let(::decodeDisplayBoxOriginal) })
            val context = "宽 $width 字号 $size ${body.take(64)}"
            assertEquals(ChapterTextCoordinates(chapter, styled).text, pages.joinToString("") { it.sourceText }, context)
            assertTrue(pages.size > 1 && pages.zipWithNext().all { (a, b) -> a.endOffset == b.firstOffset }, context)
            assertEquals(body.split(picture).size - 1, pages.sumOf { it.images.size }, context)
            checkGeometry(pages, body, width)
            val index = ChapterPageIndex(chapter, pages)
            for ((i, page) in pages.withIndex()) {
                assertTrue((page.lines + page.tableLines).all { it.rect.bottom <= 160.01f }, context)
                if (page.images.isEmpty()) continue
                val pixels = paintDisplayBoxPage(page)
                for (image in page.images) {
                    val rect = image.rect
                    val cfi = assertNotNull(image.cfi)
                    assertEquals(i, index.pageForCfi(cfi), context)
                    assertEquals(cfi, index.hitTest(i, rect.center)?.cfi, context)
                    val y = rect.center.y.toInt()
                    assertEquals(0xff386641.toInt(), pixels.getRGB((rect.left + rect.width / 4).toInt(), y), context)
                    assertEquals(0xff7353a5.toInt(), pixels.getRGB((rect.right - rect.width / 4).toInt(), y), context)
                }
            }
        }
    }

    private fun checkGeometry(pages: List<ReaderPage>, body: String, width: Int) {
        val images = pages.flatMap { it.images }
        if ("class='left'" in body) {
            assertEquals(width * .4f, images.single().rect.right, .1f)
            return
        }
        val short = pages.flatMap { it.tableLines }.single { it.textLayout.layoutInput.text.text == "短" }
        val distance = when {
            "class='cols'" in body -> (width - 20f) / 8f
            "<table>" in body -> width / 4f
            else -> width / 2f
        }
        assertEquals(distance, short.rect.left - images.first().rect.left, .1f)
        assertTrue(images.first().rect.center.y in short.rect.top..short.rect.bottom)
    }
}
