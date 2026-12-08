package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.DocumentRange
import dev.composeepub.demo.position.boundsForDocumentRange
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.decodeDisplayBoxOriginal
import dev.composeepub.demo.ui.displayBoxPng
import dev.composeepub.demo.ui.paintDisplayBoxPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 冻结 Flutter tablePiece 保留表头完整 layout，正式绘制继续消费其中的真实图片。 */
class TableRepeatedImagePaintTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `首张与全部续页表头在真实画布绘制同一完整图片`() {
        render { _, pages ->
            assertTrue(pages.size > 2)
            for (page in pages) {
                val image = page.images.single { it.resourcePath == "OPS/header.png" }
                assertEquals(20f, image.rect.width)
                assertEquals(12f, image.rect.height)
                val pixels = paintDisplayBoxPage(page)
                val y = image.rect.center.y.toInt()
                assertEquals(0xff386641.toInt(), pixels.getRGB((image.rect.left + 4f).toInt(), y))
                assertEquals(0xff7353a5.toInt(), pixels.getRGB((image.rect.left + 16f).toInt(), y))
                val headerBand = page.textSlices.flatMap { it.tableSources }.first { line ->
                    line.sourceMarkers.any { it.domPath == image.domPath }
                }.rect
                assertEquals(image.rect, image.rect.intersect(headerBand))
            }
        }
    }

    @Test
    fun `重复图片保持元素CFI与DOM范围而不重复正文或改写页首`() {
        render { chapter, pages ->
            assertEquals("\uFFFC列" + (0..7).joinToString("") { "行$it" } + "\uFFFC尾",
                pages.joinToString("") { it.sourceText })
            pages.zipWithNext().forEach { (before, after) -> assertEquals(before.endOffset, after.firstOffset) }
            val cfi = ChapterCfiIndex(chapter)
            val path = chapter.resolveFragment("header-picture")
            val expected = assertNotNull(cfi.pointAt(path))
            val range = DocumentRange(DocumentPoint(path, null), DocumentPoint(chapter.resolveFragment("header-label") + 0, 0))
            val serialized = assertNotNull(cfi.rangeAt(range.start, range.end))
            assertEquals(range, cfi.resolveRange(serialized))
            for ((ordinal, page) in pages.withIndex()) {
                val image = page.images.single { it.resourcePath == "OPS/header.png" }
                assertEquals(expected, image.cfi)
                assertEquals(0, image.anchorOffset)
                assertEquals(DocumentPoint(path, null), cfi.resolve(assertNotNull(image.cfi)))
                val hit = assertNotNull(page.hitTest(image.rect.center, cfi))
                assertEquals(expected, hit.cfi)
                assertEquals(0, hit.offset)
                assertEquals(listOf(image.rect), page.boundsForDocumentRange(range))
                if (ordinal == 0) assertTrue(page.boundsForRange(0, 1).contains(image.rect))
                else {
                    val body = page.tableLines.first()
                    assertTrue(body.firstOffset >= page.firstOffset)
                    assertEquals(body.firstCfi, page.firstCfi)
                    assertTrue(page.firstCfi != expected)
                }
            }
        }
    }

    @Test
    fun `普通表尾图只在原文页绘制且无表头时不重复任何图片`() {
        for (header in listOf(true, false)) render(header) { chapter, pages ->
            val images = pages.flatMap { it.images }
            assertEquals(if (header) pages.size else 0, images.count { it.resourcePath == "OPS/header.png" })
            val footer = images.single { it.resourcePath == "OPS/footer.png" }
            val page = pages.single { footer in it.images }
            assertTrue(page === pages.last())
            val pixels = paintDisplayBoxPage(page)
            assertEquals(0xff386641.toInt(), pixels.getRGB((footer.rect.left + 4f).toInt(), footer.rect.center.y.toInt()))
            assertEquals(ChapterCfiIndex(chapter).pointAt(chapter.resolveFragment("footer-picture")), footer.cfi)
            assertEquals((if (header) "\uFFFC列" else "") + (0..7).joinToString("") { "行$it" } + "\uFFFC尾",
                pages.joinToString("") { it.sourceText })
        }
    }

    private fun render(header: Boolean = true, test: (EpubChapter, List<ReaderPage>) -> Unit) {
        val heading = if (header) "<thead><tr><th><img id='header-picture' src='header.png'/>" +
            "<span id='header-label'>列</span></th></tr></thead>" else ""
        val body = "<table>$heading<tbody>" + (0..7).joinToString("") { "<tr><td>行$it</td></tr>" } +
            "</tbody><tfoot><tr><td><img id='footer-picture' src='footer.png'/>尾</td></tr></tfoot></table>"
        val css = "html,body,table,thead,tbody,tfoot,tr,th,td{margin:0;padding:0}" +
            "th,td{font:16px monospace;line-height:24px}table{width:140px;border-spacing:0}" +
            "img{width:20px;height:12px;vertical-align:middle}"
        val picture = displayBoxPng(20, 12)
        val entries = progressBookEntries(listOf(body), css) +
            mapOf("OPS/header.png" to picture, "OPS/footer.png" to picture)
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 160, 100,
                measurer, trimTextEdges = false, imageFor = { path ->
                    book.readResource(path)?.let(::decodeDisplayBoxOriginal)
                })
            test(chapter, pages)
        }
    }
}
