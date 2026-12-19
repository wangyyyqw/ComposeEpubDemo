package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.ui.ApplicationFontAsset
import dev.composeepub.demo.ui.ApplicationFontSupply
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.Path.Companion.toPath
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

/** 固定普通宿主公开整串、strut和外部盒证实的下沿合同；同一binary新旧对跑。 */
class InlineBaselineExtentC23Test {
    @Test
    fun `图片两种合同都以最终文字行高减ascent合成真实小数盒`() = withBook(image("baseline")) { book, page ->
        assertLine(page, 50.25f + (18f * 1.6f - 22.185016632f), 50.25f)
        assertEquals(50.25f, page.images.single().rect.height, .001f)
        assertEquals(page.lines.single().rect.top, page.images.single().rect.top, .001f)
        assertConsumers(book, page)
    }

    @Test
    fun `原子盒两种合同共用最终文字下沿且消费者几何一致`() = withBook(atom("baseline")) { book, page ->
        assertLine(page, 50.25f + (18f * 1.6f - 22.185016632f), 50.25f)
        assertEquals(50.25f, page.inlineBoxes.single().rect.height, .001f)
        assertEquals(page.lines.single().rect.top, page.inlineBoxes.single().rect.top, .001f)
        assertConsumers(book, page)
    }

    @Test
    fun `normal缺省与显式值保留文字逐侧取整后真实盒的小数精度`() {
        for (height in listOf<String?>(null, "normal")) for (box in listOf(image("baseline"), atom("baseline"))) {
            withBook(box, height) { book, page ->
                assertLine(page, 55.53195762634277f, 50.25f)
                assertConsumers(book, page)
            }
        }
    }

    @Test fun `snapshot上标脚注图按父字号和基线排版`() = assertFootnote("snapshot")
    @Test fun `default上标脚注图按父字号和基线排版`() = assertFootnote("default")
    @Test fun `portrait上标脚注图按父字号和基线排版`() = assertFootnote("portrait")
    @Test fun `landscape上标脚注图按父字号和基线排版`() = assertFootnote("landscape")

    @Test
    fun `顶对齐保留文字上沿且底对齐保留文字下沿`() {
        for ((align, ascent) in listOf("top" to 22.185016632f, "middle" to 29.625f, "bottom" to 50.25f - (18f * 1.6f - 22.185016632f))) {
            for (box in listOf(image(align), atom(align))) withBook(box) { book, page ->
                assertLine(page, 50.25f, ascent)
                assertConsumers(book, page)
            }
        }
    }

    @Test
    fun 高盒与基线图片只扩展不足的那一侧() {
        val small = image("baseline", 35f)
        for ((align, baseline) in listOf("top" to 35f, "bottom" to 50.25f - (18f * 1.6f - 22.185016632f))) {
            withBook(atom(align) + small) { _, page ->
                assertLine(page, 50.25f, baseline)
                assertEquals(page.lines.single().rect.top, page.inlineBoxes.single().rect.top, .001f)
                assertEquals(page.lines.single().baseline, page.images.single().rect.bottom, .001f)
            }
        }
    }

    @Test
    fun 同高顶底盒以原文中第一个盒确定额外行距方向() {
        val top = atom("top")
        val bottom = image("bottom")
        withBook(top + bottom) { _, page -> assertLine(page, 50.25f, 22.185016632f) }
        withBook(bottom + top) { _, page -> assertLine(page, 50.25f, 50.25f - (18f * 1.6f - 22.185016632f)) }
    }

    @Test
    fun `完整占位测量仍传递非图片字号跨度和调用者字体`() {
        withBook("<span style='font-size:22.5px;line-height:1.6'>大</span>" + image("middle", 12f)) { _, page ->
            val line = page.lines.single()
            assertEquals(36f, line.rect.height, .001f)
            assertNotNull(line.textLayout.layoutInput.style.fontFamily)
            assertEquals("A大\uFFFCB", page.sourceText)
            assertEquals(12f, page.images.single().rect.height, .001f)
        }
    }

    private fun assertFootnote(preset: String) {
        val contract = checkNotNull(javaClass.getResourceAsStream("/inline-image-metrics/ordinary-font-contract.tsv"))
            .bufferedReader().use { it.readLines() }.filterNot { it.startsWith('#') }.map { it.split('\t') }
            .single { it[0] == preset }
        val box = "<sup><a epub:type='noteref' href='#note'>${image("middle", 18f)}</a></sup>"
        withBook(box, fontSize = contract[3].toFloat(), viewport = contract[1].toInt() to contract[2].toInt()) { book, page ->
            // 固定字体的原始基线上沿随字号缩放；上标只替换上沿，正文下沿保持不变。
            val size = contract[3].toFloat()
            val base = contract[5].toFloat()
            val shift = size / 3f + 1f
            val ascent = base * .83f + shift
            assertLine(page, ascent + size * 1.6f - base, ascent)
            val distance = 9f + size * .83f / 4f + shift
            assertEquals(distance, page.lines.single().baseline - page.images.single().rect.top, .001f)
            assertEquals(18f, page.images.single().rect.height, .001f)
            assertConsumers(book, page)
        }
    }

    private fun assertConsumers(book: EpubBook, page: ReaderPage) {
        val line = page.lines.single()
        val index = ChapterCfiIndex(book.loadChapter(0))
        val picture = page.images.singleOrNull()
        val atom = page.inlineBoxes.singleOrNull()
        val rect = picture?.rect ?: assertNotNull(atom).rect
        val cfi = picture?.cfi ?: assertNotNull(atom).cfi
        assertNotNull(index.resolve(assertNotNull(cfi)))
        assertEquals(cfi, assertNotNull(page.hitTest(rect.center, index)).cfi)
        val selected = page.boundsForRange(0, 1).single()
        assertEquals(0, assertNotNull(page.hitTest(selected.center, index)).offset)
        assertNotNull(index.resolve(assertNotNull(line.firstCfi)))
        assertNotNull(index.resolve(assertNotNull(line.endCfi)))
        val pixels = render(page)
        val cyan = (0 until pixels.height).flatMap { y -> (0 until pixels.width).mapNotNull { x ->
            if (pixels.getRGB(x, y) and 0xffffff == 0x00ffff) y + .5f else null
        } }
        assertTrue(cyan.isNotEmpty(), "真实PNG或原子盒背景必须经过drawReaderPage")
        assertEquals(rect.center.y, cyan.average().toFloat(), .5f)
        val nativeLine = line.textLayout.getLineForOffset(line.layoutStart)
        assertEquals(line.baseline, line.textLayout.getLineBaseline(nativeLine) + line.layoutOrigin.y, .001f)
        val expectedSource = if (picture != null) "A\uFFFCB" else "AB"
        assertEquals(expectedSource, page.sourceText)
        assertEquals(0, page.firstOffset)
        assertEquals(expectedSource.length, page.endOffset)
    }

    private fun assertLine(page: ReaderPage, height: Float, ascent: Float) {
        val line = page.lines.single()
        assertEquals(height, line.rect.height, .001f)
        assertEquals(ascent, line.baseline - line.rect.top, .001f)
    }

    private fun image(align: String, height: Float = 50.25f) =
        "<img id='object' src='one.png' style='width:18px;height:${height}px;vertical-align:$align'/>"

    private fun atom(align: String) = "<span id='object' style='display:inline-block;width:18px;height:50.25px;" +
        "vertical-align:$align;background:#00ffff'></span>"

    private fun withBook(box: String, height: String? = "1.6", fontSize: Float = 18f,
        viewport: Pair<Int, Int> = 358 to 812, test: (EpubBook, ReaderPage) -> Unit) {
        assertTrue(System.getProperty("os.name").contains("Mac"))
        val bytes = File(checkNotNull(System.getenv("COMPOSE_EPUB_CAPTURE_FONTS")), "SourceHanSerifSC-Regular.otf").readBytes()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("76b935340fec14c95acd4ceada6e9cb21573984ca47f8410be979b6d7792da52", digest)
        val platform = desktopReaderFontPlatform(ApplicationFontSupply(listOf(
            ApplicationFontAsset("font.otf", "builtin_song", 400, FontStyle.Normal, bytes.size.toLong(), digest),
        )) { bytes })
        val resolver = platform.createResolver()
        val fonts = platform.bookFonts(lazyOf(resolver))
        val file = fixture("A${box}B", height, bytes, fontSize)
        val book = EpubBook.open(file.absolutePath.toPath())
        try {
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseLineHeight = null, loadResource = book::readResource)
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                for (contract in ChapterLayoutContract.entries) {
                    val pages = paginateChapterWithImageMetadata(chapter, styled.root, viewport.first, viewport.second,
                        TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve,
                        trimTextEdges = false, checkCancellation = {}, layoutContract = contract,
                        imageFor = { Image.makeFromEncoded(assertNotNull(book.readResource(it))).toComposeImageBitmap() })
                    test(book, pages.single())
                }
            } finally { lease.close() }
        } finally { book.close(); fonts.close(); file.delete() }
    }

    private fun fixture(body: String, height: String?, font: ByteArray, fontSize: Float): File {
        val file = File.createTempFile("inline-baseline-c23-", ".epub")
        val entries = mapOf("mimetype" to "application/epub+zip", "META-INF/container.xml" to
            "<container xmlns='urn:oasis:names:tc:opendocument:xmlns:container' version='1.0'><rootfiles>" +
                "<rootfile full-path='EPUB/book.opf' media-type='application/oebps-package+xml'/></rootfiles></container>",
            "EPUB/book.opf" to "<package xmlns='http://www.idpf.org/2007/opf' version='3.0' unique-identifier='id'>" +
                "<metadata xmlns:dc='http://purl.org/dc/elements/1.1/'><dc:identifier id='id'>c22</dc:identifier>" +
                "<dc:title>C22基线盒</dc:title><dc:language>zh</dc:language></metadata><manifest>" +
                "<item id='chapter' href='chapter.xhtml' media-type='application/xhtml+xml'/>" +
                "<item id='image' href='one.png' media-type='image/png'/><item id='font' href='font.otf' media-type='font/otf'/>" +
                "</manifest><spine><itemref idref='chapter'/></spine></package>",
            "EPUB/chapter.xhtml" to "<html xmlns='http://www.w3.org/1999/xhtml' xmlns:epub='http://www.idpf.org/2007/ops'><head><style>" +
                "@font-face{font-family:Probe;src:url(font.otf)}html,body,p{margin:0;padding:0}" +
                "p{font-family:Probe,serif;font-size:${fontSize}px;${height?.let { "line-height:$it" } ?: ""}}" +
                "</style></head><body><p id='c22'>$body</p></body></html>")
        ZipOutputStream(file.outputStream()).use { output ->
            for ((name, text) in entries) {
                output.putNextEntry(ZipEntry(name)); output.write(text.toByteArray()); output.closeEntry()
            }
            output.putNextEntry(ZipEntry("EPUB/font.otf")); output.write(font); output.closeEntry()
            val image = BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)
            for (y in 0..1) for (x in 0..1) image.setRGB(x, y, 0xff00ffff.toInt())
            val encoded = ByteArrayOutputStream()
            assertTrue(ImageIO.write(image, "png", encoded))
            output.putNextEntry(ZipEntry("EPUB/one.png")); output.write(encoded.toByteArray()); output.closeEntry()
        }
        return file
    }

    private fun render(page: ReaderPage) = Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
            Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
            drawRect(Color.White)
            drawReaderPage(page)
        }
        surface.makeImageSnapshot().use { image ->
            checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
        }
    }
}
