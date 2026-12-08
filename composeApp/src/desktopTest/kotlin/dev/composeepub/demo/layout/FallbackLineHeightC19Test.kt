package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.ui.ApplicationFontAsset
import dev.composeepub.demo.ui.ApplicationFontSupply
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import androidx.compose.ui.text.font.FontStyle
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.Path.Companion.toPath

/** 源码构造真实EPUB，COMPOSE_EPUB_CAPTURE_FONTS指定固定仓外字体；保留macOS系统回退。 */
class FallbackLineHeightC19Test {
    @Test
    fun `真实EPUB阿文ASCII混排保留原生逐字体CSS上下沿和来源`() = withPages(
        "مرحبا بالعالم، هذا سطر للقراءة. Log 09 وصل القارب إلى الميناء ١٢٣.", "1.6",
    ) { book, pages, measurer ->
        assertEquals(2, pages.single().lines.size)
        for (line in pages.single().lines) assertPublicMetrics(line, measurer, 28.8f)
        val cfi = ChapterCfiIndex(book.loadChapter(0))
        pages.flatMap { it.lines }.forEach {
            assertNotNull(cfi.resolve(assertNotNull(it.firstCfi)))
            assertNotNull(cfi.resolve(assertNotNull(it.endCfi)))
            assertEquals(it.baseline, it.textLayout.getLineBaseline(it.textLayout.getLineForOffset(it.layoutStart)) + it.layoutOrigin.y, .001f)
        }
        assertEquals(0, pages.first().firstOffset)
        assertEquals(pages.single().sourceText.length, pages.last().endOffset)
    }

    @Test
    fun `普通正文小数行高及normal逐侧取整保持不变`() {
        for (height in listOf("1.6", "40.75px", "normal")) withPages("中文 Alpha", height) { _, pages, measurer ->
            val expected = when (height) { "normal" -> null; "1.6" -> 28.8f; else -> 40.75f }
            assertPublicMetrics(pages.single().lines.single(), measurer, expected)
            if (expected != null) assertEquals(expected, pages.single().lines.single().rect.height, .001f)
        }
    }

    @Test
    fun `既有em跨度的字号只应用一次并保留局部作者行高`() = withPages(
        "Log <span style='font-size:22.5px;line-height:1.6'>North Pier</span>。𠮷", "1.6",
    ) { _, pages, _ ->
        assertEquals("Log North Pier。𠮷", pages.single().sourceText)
        assertEquals(36f, pages.single().lines.single().rect.height, .001f)
    }

    @Test
    fun `完整阿文连字组合音标emoji代理对按公开整串度量合并strut`() {
        val texts = listOf("مرحبا بالعالم", "لا مَ", "中👩🏽‍🚀文", "a\u0301 𠮷 \uDBFF\uDFFF")
        for (text in texts) for (factor in listOf(.8f, 1.6f, 2.1f)) {
            withPages(text, factor.toString()) { _, pages, measurer ->
                assertEquals(text, pages.single().sourceText)
                assertPublicMetrics(pages.single().lines.single(), measurer, 18f * factor)
            }
        }
    }

    @Test
    fun `fallback文字裁边仍只裁自然内容外的leading`() {
        val text = "مرحبا بالعالم Log 09"
        withPages(text, "1.6", true) { _, pages, measurer ->
            val line = pages.single().lines.single()
            val raw = measure(line, measurer, true, false)
            val bounds = raw.getCursorRect(0)
            assertEquals(raw.firstBaseline - bounds.top, line.baseline - line.rect.top, .001f)
            assertEquals(text, pages.single().sourceText)
        }
    }

    @Test
    fun `文字原生取整不吞掉基线图片的小数尺寸`() = withPages(
        "A<img src='one.png' style='width:7px;height:50.25px;vertical-align:baseline'/>B", "1.6", image = true,
    ) { _, pages, _ ->
        val page = pages.single()
        val line = page.lines.single()
        assertEquals(50.25f, page.images.single().rect.height, .001f)
        // 冻结 Flutter 9da4dc2、固定 SHA 字体的普通公开行：50.25 + 30 - 22.185016632080078。
        // 完整 A\uFFFCB 行的 height - ascent 包含原生底线，不能用 x 光标下沿替代。
        assertEquals(58.064983f, line.rect.height, .001f)
        assertEquals(line.baseline - 50.25f, page.images.single().rect.top, .001f)
        assertEquals("A\uFFFCB", page.sourceText)
    }

    private fun assertPublicMetrics(line: ReaderLine, measurer: TextMeasurer, height: Float?) {
        val native = measure(line, measurer, height == null, false)
        val strut = measure(line, measurer, height == null, true)
        val bounds = native.getCursorRect(0)
        val base = strut.getCursorRect(0)
        val ascent = maxOf(native.firstBaseline - bounds.top, strut.firstBaseline - base.top)
        val descent = maxOf(bounds.bottom - native.firstBaseline, base.bottom - strut.firstBaseline)
        val rounded = (ascent + descent).roundToInt().toFloat()
        val expected = if (height == null) (ascent.roundToInt() + descent.roundToInt()).toFloat()
            else if (abs(rounded - height) <= .6f) height else rounded
        println("C19_PUBLIC|${line.firstOffset}..${line.endOffset}|$ascent|$descent|$expected|${line.rect.height}")
        assertEquals(expected, line.rect.height, .001f)
        assertEquals(ascent, line.baseline - line.rect.top, .001f)
    }

    private fun measure(line: ReaderLine, measurer: TextMeasurer, natural: Boolean, strut: Boolean): androidx.compose.ui.text.TextLayoutResult {
        val input = line.textLayout.layoutInput
        val style = input.style.copy(lineHeight = if (natural) TextUnit.Unspecified else input.style.lineHeight,
            textIndent = TextIndent.None, textAlign = TextAlign.Start)
        val text = if (strut) AnnotatedString("x") else input.text.subSequence(line.layoutStart, line.layoutEnd)
        return measurer.measure(text, style, overflow = TextOverflow.Visible, softWrap = false,
            layoutDirection = input.layoutDirection, density = cssDensity)
    }

    private fun withPages(text: String, height: String, trim: Boolean = false, image: Boolean = false, test: (EpubBook, List<ReaderPage>, TextMeasurer) -> Unit) {
        assertTrue(System.getProperty("os.name").contains("Mac"), "此回归要求macOS系统阿文及emoji字体；不能跳过后声称通过")
        val directory = checkNotNull(System.getenv("COMPOSE_EPUB_CAPTURE_FONTS")) {
            "请通过COMPOSE_EPUB_CAPTURE_FONTS指定固定离线字体目录"
        }
        val bytes = File(directory, "SourceHanSerifSC-Regular.otf").readBytes()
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
                val pages = paginateChapter(chapter, styled.root, 358, 812, measurer,
                    fontFamilyFor = lease.resolve, trimTextEdges = trim,
                    imageFor = { if (image) ImageBitmap(1, 1) else null })
                test(book, pages, measurer)
            } finally { lease.close() }
        } finally { book.close(); fonts.close(); file.delete() }
    }

    private fun fixture(text: String, height: String, font: ByteArray): File {
        val file = File.createTempFile("fallback-line-metrics-", ".epub")
        val container = "<container version='1.0' xmlns='urn:oasis:names:tc:opendocument:xmlns:container'>" +
            "<rootfiles><rootfile full-path='EPUB/book.opf' media-type='application/oebps-package+xml'/></rootfiles></container>"
        val opf = "<package version='3.0' unique-identifier='id' xmlns='http://www.idpf.org/2007/opf'>" +
            "<metadata xmlns:dc='http://purl.org/dc/elements/1.1/'><dc:identifier id='id'>fallback-line-metrics</dc:identifier>" +
            "<dc:title>fallback</dc:title><dc:language>ar</dc:language></metadata><manifest>" +
            "<item id='c' href='chapter.xhtml' media-type='application/xhtml+xml'/>" +
            "<item id='font' href='font.otf' media-type='font/otf'/></manifest><spine><itemref idref='c'/></spine></package>"
        val chapter = "<html xmlns='http://www.w3.org/1999/xhtml'><head><style>" +
            "@font-face{font-family:Probe;src:url(font.otf)}html,body,p{margin:0;padding:0}" +
            "p{font-family:Probe,serif;font-size:18px;line-height:$height}</style></head>" +
            "<body><p dir='rtl' id='rtl'>$text</p></body></html>"
        ZipOutputStream(file.outputStream()).use { output ->
            for ((name, bytes) in listOf("mimetype" to "application/epub+zip".toByteArray(),
                "META-INF/container.xml" to container.toByteArray(), "EPUB/book.opf" to opf.toByteArray(),
                "EPUB/chapter.xhtml" to chapter.toByteArray(), "EPUB/font.otf" to font)) {
                output.putNextEntry(ZipEntry(name)); output.write(bytes); output.closeEntry()
            }
        }
        return file
    }
}
