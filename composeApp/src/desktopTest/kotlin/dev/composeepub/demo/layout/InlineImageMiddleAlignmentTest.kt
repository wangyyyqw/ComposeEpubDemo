package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.capture.CaptureFonts
import dev.composeepub.demo.capture.captureProjectedChapter
import dev.composeepub.demo.capture.paginateCaptureChapter
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.displayBoxPng
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 普通 macOS 冻结原书的图片矩形；字号和基线来自同一预设，不混用 tester。 */
class InlineImageMiddleAlignmentTest {
    @Test
    fun `snapshot原书上标图片与普通Flutter的段落基线相同`() = ordinary(
        Oracle(IntSize(358, 812), 18f, 0, 780.944601287842f, 767.444601287842f))

    @Test
    fun `default原书上标图片与普通Flutter的段落基线相同`() = ordinary(
        Oracle(IntSize(320, 480), 16f, 1, 234.176036605835f, 221.176036605835f))

    @Test
    fun `portrait原书上标图片与普通Flutter的段落基线相同`() = ordinary(
        Oracle(IntSize(360, 600), 18f, 1, 170.852683212280f, 157.352683212280f))

    @Test
    fun `landscape原书上标图片与普通Flutter的段落基线相同`() = ordinary(
        Oracle(IntSize(600, 360), 22f, 2, 268.542052001953f, 254.042052001953f))

    @Test
    fun `作者16至22字号下居中图片跟随上标及小字直接父字号`() = withFonts { fonts ->
        val icon = displayBoxPng(18, 18)
        val image = "<img id='icon' src='icon.png'/>"
        for (size in listOf(16f, 18f, 22f)) {
            for ((content, offset) in listOf(
                image to size / 4f,
                "<sup><a>$image</a></sup>" to (size * .83f / 4f + size / 3f + 1f),
                "<span style='font-size:.5em'>$image</span>" to size / 8f,
            )) {
                fixture(icon, fonts, "<p>甲${content}乙</p>", size) { chapter, page ->
                    assertGeometry(chapter, page, 9f + offset)
                    assertEquals(size, page.lines.single().textLayout.layoutInput.style.fontSize.value, .001f)
                }
            }
        }
    }

    @Test
    fun `非middle图片保留自身基线和长度偏移`() = withFonts { fonts ->
        val icon = displayBoxPng(18, 18)
        for ((align, distance) in listOf("baseline" to 18f, "3px" to 21f)) {
            val image = "<img id='icon' src='icon.png' style='vertical-align:$align'/>"
            fixture(icon, fonts, "<p>甲<sup><a>$image</a></sup>乙</p>", 18f) { chapter, page ->
                assertGeometry(chapter, page, distance + 7f)
            }
        }
    }

    private data class Oracle(val size: IntSize, val fontSize: Float, val page: Int, val baseline: Float, val imageY: Float)

    private fun ordinary(oracle: Oracle) = withFormalBook { book, fonts ->
        val chapter = book.loadChapter(0)
        val styled = captureProjectedChapter(prepareChapterStyles(chapter, baseFontSize = 16f, baseLineHeight = null,
            readerStyle = CssReaderStyle(fontSize = oracle.fontSize, lineHeightMultiplier = 1.6f), loadResource = book::readResource))
        fonts.withChapter(styled, book::readFont) { resolve ->
            val pages = book.paginateCaptureChapter(chapter, styled, oracle.size,
                TextMeasurer(fonts.resolver, cssDensity, LayoutDirection.Ltr), resolve)
            val page = pages[oracle.page]
            val image = page.images.single { it.cfi == "epubcfi(/6/2!/4/34/2/2[ref-zy]/2)" }
            val line = page.lines.single { it.firstCfi == "epubcfi(/6/2!/4/34/1:0)" }
            assertEquals("OEBPS/images/note-icon.png", image.resourcePath)
            assertEquals(347, image.anchorOffset)
            assertNotNull(image.bitmap, "必须解码原书的实际图片")
            assertEquals(Size(18f, 18f), image.rect.size)
            assertEquals(oracle.baseline, line.baseline, .01f)
            assertEquals(oracle.imageY, image.rect.top, .01f)
            assertEquals(9f + oracle.fontSize / 4f, line.baseline - image.rect.top, .001f)
            val index = ChapterCfiIndex(chapter)
            assertEquals(DocumentPoint(assertNotNull(image.domPath), null), index.resolve(assertNotNull(image.cfi)))
            assertEquals(image.cfi, page.hitTest(image.rect.center, index)?.cfi)
        }
    }

    private fun fixture(icon: ByteArray, fonts: CaptureFonts, body: String, size: Float,
        check: (EpubChapter, ReaderPage) -> Unit) {
        val css = "html,body,p{margin:0;padding:0}body{font-family:serif;font-size:${size}px;line-height:1.6}" +
            "sup{font-size:.83em}img{width:18px;height:18px;vertical-align:middle}"
        val entries = progressBookEntries(listOf(body), css).toMutableMap()
        entries["OPS/icon.png"] = icon
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString()
            .replace("</manifest>", "<item id='icon' href='icon.png' media-type='image/png'/></manifest>").encodeToByteArray()
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseFontSize = 16f, baseLineHeight = null, loadResource = book::readResource)
            fonts.withChapter(styled, book::readFont) { resolve ->
                val pages = book.paginateCaptureChapter(chapter, styled, IntSize(320, 240),
                    TextMeasurer(fonts.resolver, cssDensity, LayoutDirection.Ltr), resolve)
                check(chapter, pages.single())
            }
        }
    }

    private fun assertGeometry(chapter: EpubChapter, page: ReaderPage, distance: Float) {
        val line = page.lines.single()
        val image = page.images.single()
        assertNotNull(image.bitmap)
        assertEquals(Size(18f, 18f), image.rect.size)
        assertEquals(distance, line.baseline - image.rect.top, .001f)
        val nativeLine = line.textLayout.getLineForOffset(line.layoutStart)
        assertEquals(line.baseline, line.textLayout.getLineBaseline(nativeLine) + line.layoutOrigin.y, .001f)
        val index = ChapterCfiIndex(chapter)
        assertEquals(DocumentPoint(assertNotNull(image.domPath), null), index.resolve(assertNotNull(image.cfi)))
        assertEquals(image.cfi, page.hitTest(image.rect.center, index)?.cfi)
        assertEquals("甲\uFFFC乙", page.sourceText)
    }

    private fun withFormalBook(check: (EpubBook, CaptureFonts) -> Unit) {
        assertTrue(System.getProperty("os.name").contains("Mac"))
        val path = System.getProperty("capture.footnote.epub") ?: System.getenv("COMPOSE_EPUB_FOOTNOTE_INPUT")
            ?: System.getenv("COMPOSE_EPUB_CAPTURE_INPUTS")?.lineSequence()?.firstOrNull { File(it).name == "footnote-formats.epub" }
        val input = File(checkNotNull(path) { "需指定冻结 footnote-formats.epub" })
        val digest = MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("338072f18da45298cdabd9ad00b352aab7e1afe1fe2a555f54ab98019c75ef39", digest)
        withFonts { fonts ->
            val book = EpubBook.open(input.absolutePath.toPath())
            try {
                check(book, fonts)
            } finally {
                book.close()
            }
        }
    }

    private fun withFonts(check: (CaptureFonts) -> Unit) {
        val fonts = CaptureFonts(File(checkNotNull(System.getenv("COMPOSE_EPUB_CAPTURE_FONTS"))))
        assertEquals(mapOf(
            "SourceHanSerifSC-Regular.otf" to "76b935340fec14c95acd4ceada6e9cb21573984ca47f8410be979b6d7792da52",
            "SourceHanSerifSC-Bold.otf" to "ddaaf2d67c9ad135f0d1ecf346bea8416b54b1c8c342cb7de5576a25c367a32f",
            "SourceHanSansSC-Regular.otf" to "f1d8611151880c6c336aabeac4640ef434fa13cbfbf1ffe82d0a71b2a5637256",
            "SourceHanSansSC-Bold.otf" to "df2b90f5bcc6d01dfc964cec5f6d535d6b6aebd26ed7fd79a9c1b3f2112fcb6b",
        ), fonts.records.associate { (it["file"] as String) to (it["sha256"] as String) })
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
            check(fonts)
        } finally {
            fonts.close()
            Locale.setDefault(originalLocale)
        }
    }
}
