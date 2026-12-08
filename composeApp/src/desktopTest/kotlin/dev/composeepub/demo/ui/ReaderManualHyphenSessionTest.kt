package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.library.LibraryStore
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.progressBookEntries
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 同字节书内字体经正式 Session、滚动片段与真实书签存储消费原显示文字。 */
class ReaderManualHyphenSessionTest {
    @Test
    fun `手动断词当前行及书签保留原SHY而不泄漏测量ZWSP或补尾字符`() = runBlocking {
        val directory = Files.createTempDirectory("manual-hyphen-session").toFile()
        val font = File(checkNotNull(System.getenv("EPUB_READER_FONTS_DIR")), "MoyuSerif-Regular.otf").readBytes()
        assertEquals("31769352272eb94d5544821db34c933850eb37f534fe708c1912ff2335bf5ec8",
            MessageDigest.getInstance("SHA-256").digest(font).joinToString("") { "%02x".format(it) })
        val source = "ab" + '\u00AD' + "cdefgh"
        val entries = progressBookEntries(listOf("<p>$source</p>"),
            "@font-face{font-family:FrozenManual;src:url(font.otf)}" +
                "html,body,p{margin:0;padding:0}body{font:16px FrozenManual;line-height:24px}" +
                "p{width:48px;hyphens:manual}").toMutableMap().apply {
            this["OPS/font.otf"] = font
            this["OPS/book.opf"] = getValue("OPS/book.opf").decodeToString().replace("</manifest>",
                "<item id='font' href='font.otf' media-type='font/otf'/></manifest>").encodeToByteArray()
        }
        val input = File(directory, "manual.epub")
        ZipOutputStream(input.outputStream()).use { zip -> entries.forEach { (name, bytes) ->
            zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
        } }
        val library = LibraryStore(File(directory, "library").path.toPath())
        val entry = library.importBook(input.path.toPath())
        val book = EpubBook.open(library.bookPath(entry))
        assertTrue(assertNotNull(book.readFont("OPS/font.otf")).bytes.contentEquals(font))
        val platform = desktopReaderFontPlatform()
        val resolver = platform.createResolver()
        var fontLoads = 0
        val fonts = BookFonts(platform.applicationFonts, platform.buildChain, platform.systemFont) { request ->
            assertTrue(request.bytes.contentEquals(font), "Session 章节 lease 必须实际加载固定书内字体")
            fontLoads++
            platform.load(request, resolver)
        }.also { it.fontRunClusters = platform.fontRunClusters }
        val job = Job(coroutineContext[Job])
        val scope = CoroutineScope(coroutineContext + job)
        val reader = ReaderSession(book, { _: ByteArray -> ImageBitmap(1, 1) }, fonts, lazyOf(resolver), scope)
        val controller = ReaderBookmarkController(library, entry.id, reader, scope)
        try {
            reader.setEpubContentSize(IntSize(240, 400), TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr))
            withTimeout(5_000) { while (reader.currentPage == null || reader.currentChapterPending) delay(1) }
            assertTrue(fontLoads > 0)
            val page = assertNotNull(reader.currentPage)
            val first = page.lines.first()
            assertEquals(3, first.endOffset)
            assertEquals(listOf("FrozenManual"), first.baseFontFamilies)
            assertEquals(source, page.sourceText)
            val chapter = book.loadChapter(0)
            assertEquals(source, ChapterTextCoordinates(chapter,
                prepareChapterStyles(chapter, baseLineHeight = null, loadResource = book::readResource).root).text)
            val expected = "ab\u00AD"
            assertEquals(expected, reader.currentLineText, "原显示行保留 SHY，不返回测量 ZWSP 或补画 U+2010")
            val anchor = reader.currentCfi
            assertEquals(1, reader.searchChapter(0, source).size, "搜索仍按原文匹配")
            assertTrue(reader.searchChapter(0, "ab\u200B").isEmpty())
            controller.load()
            withTimeout(5_000) { while (controller.busy) delay(1) }
            controller.toggleCurrentPage()
            withTimeout(5_000) { while (controller.busy) delay(1) }
            val saved = controller.bookmarks.single()
            assertTrue(saved.label.endsWith(" · $expected"), "真实书签标签消费当前原显示片段")
            assertEquals(anchor, saved.cfi)
            assertEquals(listOf(saved), library.bookmarks(entry.id))
            reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
            val segment = reader.scrollPages.first().segment
            reader.stageScrollPosition(0, segment.pageIndex, 0f, reader.navigationVersion)
            assertEquals(expected, reader.currentLineText)
            assertEquals(source, page.sourceText)
        } finally {
            controller.close(); job.cancelAndJoin(); fonts.close(); book.close(); directory.deleteRecursively()
        }
    }
}
