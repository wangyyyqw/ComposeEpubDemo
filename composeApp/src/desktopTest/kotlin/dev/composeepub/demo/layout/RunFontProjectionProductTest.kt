package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import java.io.File
import java.security.MessageDigest
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** EPUB 由源码构造；字体显式读取仓外文件并验证固定 SHA，预期来自普通正式 Flutter。 */
class RunFontProjectionProductTest {
    @Test
    fun `正式缺失首族不误用声明次族且绘制与单族相同`() {
        var expected: ByteArray? = null
        fixture("B23MissingFont") { expected = it.paint() }
        fixture("B23MissingFont,Menlo") {
            assertEquals(12.12890625f, it.glyphWidth(0), .0001f)
            assertContentEquals(assertNotNull(expected), it.paint())
        }
    }

    @Test
    fun `正式generic首族不误用后置书内族且绘制与单族相同`() {
        var expected: ByteArray? = null
        fixture("monospace") { expected = it.paint() }
        fixture("monospace,B23Embedded", embedded = "B23Embedded") {
            assertEquals(12.12890625f, it.glyphWidth(0), .0001f)
            assertContentEquals(assertNotNull(expected), it.paint())
        }
    }

    @Test
    fun `显式行内明名字体保留自己的族而非被段首族覆盖`() {
        fixture("B23MissingFont,Menlo", markup = "<span style='font-family:Menlo'>A山B</span>") {
            assertEquals(10.8369140625f, it.glyphWidth(0), .0001f)
        }
    }

    @Test
    fun `显式行内缺失首族遵循自身覆盖投影`() {
        fixture("Menlo", markup = "<span style='font-family:B23MissingFont,Menlo'>A山B</span>") {
            assertEquals(12.12890625f, it.glyphWidth(0), .0001f)
        }
    }

    @Test
    fun `书内首族真实缺字时仍须选中明名次族`() {
        fixture("B23Embedded,Menlo", text = "AB甲B", embedded = "B23Embedded") {
            assertEquals(16.740005f, it.glyphWidth(0), .0001f)
            assertEquals(10.8369140625f, it.glyphWidth(1), .0001f)
        }
    }

    @Test
    fun `generic名称被书内族注册时真实缺字仍须选中次族`() {
        fixture("monospace,Menlo", text = "AB甲B", embedded = "monospace") {
            assertEquals(16.740005f, it.glyphWidth(0), .0001f)
            assertEquals(10.8369140625f, it.glyphWidth(1), .0001f)
        }
    }

    @Test
    fun `RawViewport继续保留完整作者族列表`() {
        fixture("B23MissingFont,Menlo", contract = ChapterLayoutContract.RawViewport) {
            assertEquals(10.8369140625f, it.glyphWidth(0), .0001f)
            assertEquals(listOf("B23MissingFont", "Menlo"), it.pages.single().lines.single().baseFontFamilies)
        }
    }

    @Test
    fun `正式段落基础族列表不因run投影丢失`() {
        fixture("B23MissingFont,Menlo") {
            assertEquals(listOf("B23MissingFont", "Menlo"), it.pages.single().lines.single().baseFontFamilies)
        }
    }

    private fun fixture(family: String, text: String = "A山B", markup: String = text,
        embedded: String? = null, contract: ChapterLayoutContract = ChapterLayoutContract.FrozenPublication,
        body: (Context) -> Unit) {
        val face = embedded?.let { "@font-face{font-family:$it;src:url(font.ttf)}" }.orEmpty()
        val css = face + "html,body,p{margin:0;padding:0}p{font-family:$family;font-size:18px;line-height:28.8px;writing-mode:vertical-rl}"
        val entries = progressBookEntries(listOf("<p>$markup</p>"), css).toMutableMap()
        if (embedded != null) {
            val bytes = File(checkNotNull(System.getenv("B24_FIXED_FONT")) { "需显式仓外固定字体文件" }).readBytes()
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertEquals("f8e6103e4b63f228319e8d3eac55dec03972f6b190aa4f1c9012182bbeb949c2", digest)
            entries["OPS/font.ttf"] = bytes
            entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
                "<item id='font' href='font.ttf' media-type='font/ttf'/></manifest>").encodeToByteArray()
        }
        withEpubBook(entries) { book ->
            val platform = desktopReaderFontPlatform()
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseLineHeight = null, loadResource = book::readResource)
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val pages = paginateChapterWithImageMetadata(chapter, styled.root, 358, 812,
                    TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve,
                    trimTextEdges = false, checkCancellation = {}, layoutContract = contract, imageFor = { null })
                assertEquals(text, pages.joinToString("") { it.sourceText })
                val cfi = ChapterCfiIndex(chapter)
                for (page in pages) for (offset in page.firstOffset until page.endOffset) {
                    val boxes = page.boundsForRange(offset, offset + 1)
                    assertTrue(boxes.isNotEmpty())
                    boxes.forEach { assertNotNull(page.hitTest(it.center, cfi)?.cfi) }
                }
                body(Context(pages))
            } finally { lease.close(); fonts.close() }
        }
    }

    private class Context(val pages: List<ReaderPage>) {
        fun glyphWidth(index: Int): Float = pages.single().lines.single().verticalGlyphs[index].layout.getLineRight(0)

        fun paint(): ByteArray = Surface.makeRasterN32Premul(358, 812).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(358f, 812f)) {
                drawRect(Color.White)
                drawReaderPage(pages.single())
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes }
            }
        }
    }
}
