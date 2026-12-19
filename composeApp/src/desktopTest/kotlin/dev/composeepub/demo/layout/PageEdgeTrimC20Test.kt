package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.ui.ApplicationFontAsset
import dev.composeepub.demo.ui.ApplicationFontSupply
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.Path.Companion.toPath

/** ZIP 由源码构造；真实字体通过显式仓外路径供应，不在回归中提交二进制资源。 */
class PageEdgeTrimC20Test {
    private val mixed = "مرحبا بالعالم، هذا سطر للقراءة. Log 09 وصل القارب إلى الميناء ١٢٣."

    @Test
    fun `混排阿文页首及页尾只裁去显式行高内的空白`() = withBook(mixed) { book, layout ->
        val page = layout(true, 812).single()
        assertEquals(listOf(0 to 50, 50 to 66), page.lines.map { it.firstOffset to it.endOffset })
        // 首行从 18 × 1.6 的行高扣除首选字体基线上方超出内容的空白。
        assertEquals(18f * 1.6f - (22.185016632080078f - 20.718042373657227f), page.lines.first().rect.height, .001f)
        assertEquals(28.46697425842285f, page.lines.last().rect.height, .001f)
        assertEquals(20.718042373657227f, page.lines.first().baseline, .001f)
        assertEquals(22.185016632080078f, page.lines.last().baseline - page.lines.last().rect.top, .001f)
        assertSource(book, listOf(page), mixed)
        assertDrawingBaseline(page.lines)
    }

    @Test
    fun `自然换页每页只裁首尾并保留所有原文及CFI`() = withBook("$mixed<br/>$mixed<br/>$mixed") { book, layout ->
        val pages = layout(true, 64)
        assertEquals(listOf(2, 2, 2), pages.map { it.lines.size })
        for (page in pages) {
            assertEquals(18f * 1.6f - (22.185016632080078f - 20.718042373657227f), page.lines.first().rect.height, .001f)
            assertEquals(28.46697425842285f, page.lines.last().rect.height, .001f)
            assertDrawingBaseline(page.lines)
        }
        assertSource(book, pages, "$mixed\n$mixed\n$mixed")
    }

    @Test
    fun `小数作者行高只在页边回收扩展且内部行高不取整`() = withBook(
        "Alpha<br/>Alpha<br/>Alpha", "40.75px",
    ) { book, layout ->
        val full = layout(false, 812).single().lines
        val trimmed = layout(true, 812).single().lines
        assertEquals(listOf(40.75f, 40.75f, 40.75f), full.map { it.rect.height })
        assertEquals(40.75f, trimmed[1].rect.height, .001f)
        assertEquals(full[1].baseline - full[1].rect.top, trimmed[1].baseline - trimmed[1].rect.top, .001f)
        assertTrue(trimmed.first().rect.height < 40.75f)
        assertTrue(trimmed.last().rect.height < 40.75f)
        assertSource(book, layout(true, 812), "Alpha\nAlpha\nAlpha")
        assertDrawingBaseline(trimmed)
    }

    @Test
    fun `不裁边时混排与普通正文均使用显式小数行高`() {
        withBook(mixed) { book, layout ->
            val pages = layout(false, 812)
            assertEquals(List(2) { 18f * 1.6f }, pages.single().lines.map { it.rect.height })
            assertSource(book, pages, mixed)
            assertDrawingBaseline(pages.single().lines)
        }
        withBook("Alpha 中文", "1.6") { _, layout ->
            assertEquals(28.8f, layout(false, 812).single().lines.single().rect.height, .001f)
        }
    }

    @Test
    fun `图片和原子盒的小数尺寸与不可裁边资格保持`() {
        for (objectHtml in listOf(
            "<img src='one.png' style='width:7.5px;height:50.25px;vertical-align:top'/>",
            "<span style='display:inline-block;width:7.5px;height:50.25px;vertical-align:baseline'></span>",
        )) withBook("A${objectHtml}B") { _, layout ->
            val full = layout(false, 812).single()
            val trimmed = layout(true, 812).single()
            assertEquals(full.lines.map { it.rect to it.baseline }, trimmed.lines.map { it.rect to it.baseline })
            assertEquals(full.images.map { it.rect }, trimmed.images.map { it.rect })
            assertEquals(full.inlineBoxes.map { it.rect }, trimmed.inlineBoxes.map { it.rect })
            val rect = trimmed.images.singleOrNull()?.rect ?: trimmed.inlineBoxes.single().rect
            assertEquals(50.25f, rect.height, .001f)
            assertEquals(7.5f, rect.width, .001f)
        }
    }

    @Test
    fun `局部背景上下标与ruby保持既有不可裁边几何`() {
        for (text in listOf("<span style='background:#ffeeaa'>$mixed</span>",
            "A<span style='vertical-align:super'>2</span>B", "<ruby>漢<rt>かん</rt></ruby>")) {
            withBook(text) { _, layout ->
                val full = layout(false, 812)
                val trimmed = layout(true, 812)
                assertEquals(full.map { it.lines.map { line -> line.rect to line.baseline } },
                    trimmed.map { it.lines.map { line -> line.rect to line.baseline } })
            }
        }
    }

    private fun assertDrawingBaseline(lines: List<ReaderLine>) = lines.forEach { line ->
        val index = line.textLayout.getLineForOffset(line.layoutStart)
        assertEquals(line.baseline, line.textLayout.getLineBaseline(index) + line.layoutOrigin.y, .001f)
    }

    private fun assertSource(book: EpubBook, pages: List<ReaderPage>, text: String) {
        assertEquals(text, pages.joinToString("") { it.sourceText })
        assertEquals(0, pages.first().firstOffset)
        assertEquals(text.length, pages.last().endOffset)
        pages.zipWithNext().forEach { (before, after) -> assertEquals(before.endOffset, after.firstOffset) }
        val cfi = ChapterCfiIndex(book.loadChapter(0))
        pages.forEach { page ->
            assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
            page.lines.forEach { line ->
                assertNotNull(cfi.resolve(assertNotNull(line.firstCfi)))
                assertNotNull(cfi.resolve(assertNotNull(line.endCfi)))
            }
        }
    }

    private fun withBook(text: String, height: String = "1.6", test: (EpubBook, (Boolean, Int) -> List<ReaderPage>) -> Unit) {
        assertTrue(System.getProperty("os.name").contains("Mac"), "此回归需要普通macOS系统阿文fallback")
        val fontFile = File(checkNotNull(System.getenv("COMPOSE_EPUB_C20_FONT")) { "须显式设置仓外正式字体路径" })
        val bytes = fontFile.readBytes()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("76b935340fec14c95acd4ceada6e9cb21573984ca47f8410be979b6d7792da52", digest)
        val platform = desktopReaderFontPlatform(ApplicationFontSupply(listOf(
            ApplicationFontAsset("font.otf", "builtin_song", 400, FontStyle.Normal, bytes.size.toLong(), digest),
        )) { bytes })
        val resolver = platform.createResolver()
        val fonts = platform.bookFonts(lazyOf(resolver))
        val file = fixture(text, height, bytes)
        val book = EpubBook.open(file.absolutePath.toPath())
        try {
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseLineHeight = null, loadResource = book::readResource)
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
                test(book) { trim, pageHeight -> paginateChapter(chapter, styled.root, 358, pageHeight, measurer,
                    fontFamilyFor = lease.resolve, trimTextEdges = trim, imageFor = { ImageBitmap(1, 1) }) }
            } finally { lease.close() }
        } finally { book.close(); fonts.close(); file.delete() }
    }

    private fun fixture(text: String, height: String, font: ByteArray): File {
        val file = File.createTempFile("page-edge-trim-c20-", ".epub")
        val entries = mapOf("mimetype" to "application/epub+zip", "META-INF/container.xml" to
            "<container xmlns='urn:oasis:names:tc:opendocument:xmlns:container' version='1.0'><rootfiles>" +
                "<rootfile full-path='EPUB/book.opf' media-type='application/oebps-package+xml'/></rootfiles></container>",
            "EPUB/book.opf" to "<package xmlns='http://www.idpf.org/2007/opf' version='3.0' unique-identifier='id'>" +
                "<metadata xmlns:dc='http://purl.org/dc/elements/1.1/'><dc:identifier id='id'>c20</dc:identifier>" +
                "<dc:title>C20裁边</dc:title><dc:language>ar</dc:language></metadata><manifest>" +
                "<item id='chapter' href='chapter.xhtml' media-type='application/xhtml+xml'/>" +
                "<item id='font' href='font.otf' media-type='font/otf'/></manifest><spine><itemref idref='chapter'/></spine></package>",
            "EPUB/chapter.xhtml" to "<html xmlns='http://www.w3.org/1999/xhtml'><head><style>" +
                "@font-face{font-family:Probe;src:url(font.otf)}html,body,p{margin:0;padding:0}" +
                "p{font-family:Probe,serif;font-size:18px;line-height:$height}</style></head>" +
                "<body><p dir='rtl' id='rtl'>$text</p></body></html>")
        ZipOutputStream(file.outputStream()).use { output ->
            for ((name, value) in entries) {
                output.putNextEntry(ZipEntry(name)); output.write(value.toByteArray()); output.closeEntry()
            }
            output.putNextEntry(ZipEntry("EPUB/font.otf")); output.write(font); output.closeEntry()
        }
        return file
    }
}
