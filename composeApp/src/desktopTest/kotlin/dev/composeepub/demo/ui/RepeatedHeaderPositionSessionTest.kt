package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.library.BookEntry
import dev.composeepub.demo.library.LibraryStore
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ReaderPageHint
import dev.composeepub.demo.position.ReaderPosition
import dev.composeepub.demo.position.progressBookEntries
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import org.jetbrains.skia.Image
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 正式书库与 Picker 保存、关闭及重开；页首逻辑与可见来源经真实 EPUB 分页取得。 */
class RepeatedHeaderPositionSessionTest {
    @Test
    fun `纯字和图片表头完整位置落盘重开保留重复页且直接CFI仍回首次`() {
        for (image in listOf(false, true)) withHeaderLibrary { fixture ->
            val book = fixture.import(headerEntries(image = image))
            val reader = fixture.open(book)
            val header = fixture.headerCfi(book, image)
            reader.commit(PageTarget(0, 1))
            fixture.awaitSaved(book.id, header, 1)
            reader.commit(PageTarget(0, 2))
            fixture.awaitSaved(book.id, header, 2)
            val saved = assertNotNull(reader.currentPosition)
            assertEquals(header, reader.currentCfi)
            assertEquals(header, reader.readingCfi)
            assertEquals(header, reader.visibleCfi)
            assertTrue(reader.isCfiOnCurrentPage(header))
            assertTrue(reader.currentPage?.firstCfi != header, "正文载荷仍只有首次消费的来源")
            assertNull(saved.pageHint?.layoutFingerprint, "冻结分页进度没有滚动指纹")
            if (image) assertEquals(1, fixture.pages(reader).sumOf { it.sourceText.count { c -> c == '\uFFFC' } })

            fixture.closeReader()
            assertEquals(saved, reader.currentPosition, "取消会话后仍保留已确认快照")
            val reloaded = LibraryStore(fixture.directory).books().single()
            assertEquals(saved.cfi, reloaded.cfi)
            assertEquals(saved.pageHint, reloaded.pageHint)
            val reopened = fixture.open(reloaded)
            assertEquals(3, reopened.currentChapterPageNumber)
            assertEquals(header, reopened.currentCfi)
            assertEquals(header, reopened.visibleCfi)

            reopened.navigate(ReaderNavigationTarget.Cfi(header))
            awaitHeader { reopened.navigationState == ReaderNavigationState.Idle }
            assertEquals(1, reopened.currentChapterPageNumber)
            assertEquals(header, reopened.readingCfi)
            assertEquals(header, reopened.currentCfi, "本段保留 currentCfi 的旧逻辑锚语义")
            assertTrue(reopened.visibleCfi != header, "首次页仍先显示表格之前的段落")
        }
    }

    @Test
    fun `同会话实变重排回CFI首次而同版本改尺寸重开仍可用优选页`() = withHeaderLibrary { fixture ->
        val book = fixture.import(headerEntries())
        val reader = fixture.open(book)
        val header = fixture.headerCfi(book)
        reader.commit(PageTarget(0, 2))
        fixture.awaitSaved(book.id, header, 2)
        val saved = assertNotNull(reader.currentPosition)
        val measurer = headerMeasurer(reader)
        val page = reader.currentPage
        reader.setViewport(IntSize(180, 100), measurer)
        awaitHeader { reader.currentChapterPageCount != null }
        // 新测量器属于真实分页输入变化，不能继续借原页号恢复。
        assertEquals(1, reader.currentChapterPageNumber)
        assertEquals(header, reader.readingCfi)
        assertTrue(page !== reader.currentPage)
        reader.commit(PageTarget(0, 2))
        val unchanged = reader.currentPage
        val version = reader.navigationVersion
        reader.setViewport(IntSize(180, 100), measurer)
        assertSame(unchanged, reader.currentPage)
        assertEquals(version, reader.navigationVersion)
        reader.setViewport(IntSize(200, 110), measurer, CssReaderStyle(fontSize = 22f))
        assertEquals(saved, reader.currentPosition, "新分页尚未确认时关书仍应保存旧快照")
        awaitHeader { reader.currentChapterPageCount != null }
        assertEquals(1, reader.currentChapterPageNumber)

        fixture.closeReader()
        fixture.library.saveProgress(book.id, saved.cfi, pageHint = saved.pageHint)
        val reopened = fixture.open(fixture.library.books().single(), IntSize(200, 110))
        assertEquals(3, reopened.currentChapterPageNumber, "分页 fingerprint 为 null，重开只核验真实包含")
        assertEquals(header, reopened.readingCfi)
    }

    @Test
    fun `旧CFI记录和坏页提示不损伤来源且换书不复用页号`() = withHeaderLibrary { fixture ->
        val book = fixture.import(headerEntries())
        val header = fixture.headerCfi(book)
        val hints = listOf(null, ReaderPageHint(-1, book.id), ReaderPageHint(Int.MAX_VALUE, book.id),
            ReaderPageHint(2, "0".repeat(64)), ReaderPageHint(2, book.id, "过期滚动指纹"))
        for (hint in hints) {
            val reader = fixture.open(book.copy(cfi = header, pageHint = hint))
            assertEquals(1, reader.currentChapterPageNumber, "无效提示 $hint 应回首次来源")
            assertEquals(header, reader.readingCfi)
            fixture.closeReader()
        }
        val first = fixture.open(book.copy(cfi = header, pageHint = ReaderPageHint(2, book.id)))
        assertEquals(3, first.currentChapterPageNumber)
        fixture.closeReader()
        val other = fixture.import(headerEntries().toMutableMap().apply {
            this["OPS/chapter0.xhtml"] = getValue("OPS/chapter0.xhtml").decodeToString()
                .replace("row0", "other0").encodeToByteArray()
        }, "other.epub")
        assertTrue(book.id != other.id)
        val next = fixture.open(other.copy(cfi = header, pageHint = ReaderPageHint(2, book.id)))
        assertEquals(1, next.currentChapterPageNumber)
        assertEquals(header, next.readingCfi)
    }

    @Test
    fun `多行表头首行可见锚和无重复表头正文仍分别保存真实来源`() {
        for ((head, repeat) in listOf(2 to true, 1 to false)) withHeaderLibrary { fixture ->
            val book = fixture.import(headerEntries(headerRows = head, repeatHeader = repeat))
            val reader = fixture.open(book)
            reader.commit(PageTarget(0, 2))
            val header = fixture.headerCfi(book)
            if (repeat) assertEquals(header, reader.visibleCfi)
            else assertEquals(reader.currentPage?.firstCfi, reader.visibleCfi)
            assertEquals(reader.visibleCfi, reader.currentPosition?.cfi)
            fixture.awaitSaved(book.id, assertNotNull(reader.visibleCfi), 2)
            if (!repeat) {
                val cfi = assertNotNull(reader.readingCfi)
                fixture.closeReader()
                val reopened = fixture.open(book.copy(cfi = cfi, pageHint = ReaderPageHint(0, book.id)))
                assertEquals(3, reopened.currentChapterPageNumber, "有效页号不覆盖目标来源时也不能采纳")
                assertEquals(cfi, reopened.readingCfi)
            }
        }
    }

    @Test
    fun `优选重复页尚未交付时等待并在后续批次保留已确认页`() {
        val entries = headerEntries(tailGate = true)
        withEpubBook(entries) { book -> runBlocking {
            val job = Job(coroutineContext[Job])
            val before = HeaderFontGate()
            val after = HeaderFontGate()
            val fonts = BookFonts { request ->
                if (request.style == FontStyle.Italic) before.awaitRelease()
                if (request.weight == FontWeight.Bold) after.awaitRelease()
                LoadedBookFont(Font("serif", request.weight, request.style)) {}
            }
            val chapter = book.loadChapter(0)
            val header = assertNotNull(ChapterCfiIndex(chapter).pointAt(chapter.resolveFragment("header") + 0, 0))
            val positions = mutableListOf<ReaderPosition>()
            val resolver = createFontFamilyResolver()
            val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job),
                initialCfi = header, initialPageHint = ReaderPageHint(2, "revision"),
                contentRevision = "revision", onReadingPositionChanged = positions::add)
            try {
                reader.setViewport(IntSize(180, 100), TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr))
                withTimeout(5_000) { before.started.await() }
                awaitHeader { reader.pageAt(PageTarget(0, 0)) != null }
                assertNull(reader.pageAt(PageTarget(0, 2)))
                assertNull(reader.currentPage, "优选页未交付不能先提交邻文")
                assertTrue(positions.isEmpty())
                before.release.countDown()
                withTimeout(5_000) { after.started.await() }
                awaitHeader { reader.currentChapterPageNumber == 3 }
                assertTrue(reader.currentChapterPending)
                assertEquals(3, reader.currentChapterPageNumber)
                assertEquals(listOf(ReaderPosition(header, ReaderPageHint(2, "revision"))), positions)
                reader.commit(PageTarget(0, 3))
                assertEquals(4, reader.currentChapterPageNumber)
                assertEquals(header, reader.readingCfi)
                assertEquals(3, positions.last().pageHint?.pageIndex)
                after.release.countDown()
                awaitHeader { reader.currentChapterPageCount != null }
                assertEquals(4, reader.currentChapterPageNumber, "后续批次不能把重复表头吸回首次页")
                assertEquals(listOf(2, 3), positions.map { it.pageHint?.pageIndex })
            } finally {
                before.release.countDown()
                after.release.countDown()
                job.cancelAndJoin()
                fonts.close()
            }
        } }
    }
}

private class HeaderFontGate {
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    private val blocked = AtomicBoolean()
    fun awaitRelease() {
        if (!blocked.compareAndSet(false, true)) return
        started.complete(Unit)
        check(release.await(5, TimeUnit.SECONDS)) { "测试未释放表格后文字体闸门" }
    }
}

private class HeaderLibraryFixture(val directory: Path, scope: CoroutineScope) {
    val library = LibraryStore(directory)
    val picker = ReaderPicker(scope, library, { bytes -> Image.makeFromEncoded(bytes).toComposeImageBitmap() },
        directory / "images", ReaderPreferencesStore(directory))
    private val platform = ReaderFontPlatform({ createFontFamilyResolver() }) { error("没有书内字体") }

    suspend fun import(entries: Map<String, ByteArray>, name: String = "input.epub"): BookEntry {
        val path = directory.parent!! / name
        ZipOutputStream(Files.newOutputStream(java.nio.file.Path.of(path.toString()))).use { zip ->
            for ((entry, bytes) in entries) {
                zip.putNextEntry(ZipEntry(entry)); zip.write(bytes); zip.closeEntry()
            }
        }
        return library.importBook(path)
    }

    suspend fun open(book: BookEntry, viewport: IntSize = IntSize(180, 100)): ReaderSession {
        picker.open(book, platform)
        awaitHeader { picker.session != null }
        val reader = assertNotNull(picker.session)
        reader.setViewport(viewport, headerMeasurer(reader))
        awaitHeader { reader.currentChapterPageCount != null }
        assertFalse(reader.currentChapterFailed)
        assertNotNull(reader.currentPage)
        return reader
    }

    suspend fun closeReader() {
        picker.leave()
        awaitHeader { picker.shelf.loading == null }
        assertNull(picker.session)
    }

    fun headerCfi(book: BookEntry, image: Boolean = false): String = EpubBook.open(library.bookPath(book)).let { epub ->
        try {
            val chapter = epub.loadChapter(0)
            val index = ChapterCfiIndex(chapter)
            val path = chapter.resolveFragment(if (image) "picture" else "header")
            assertNotNull(if (image) index.pointAt(path) else index.pointAt(path + 0, 0))
        } finally { epub.close() }
    }

    fun pages(reader: ReaderSession) = generateSequence(0) { it + 1 }
        .map { reader.pageAt(PageTarget(0, it)) }.takeWhile { it != null }.filterNotNull().toList()

    suspend fun awaitSaved(id: String, cfi: String, page: Int) = awaitHeader {
        library.books().first { it.id == id }.let { it.cfi == cfi && it.pageHint?.pageIndex == page }
    }
}

private fun withHeaderLibrary(test: suspend (HeaderLibraryFixture) -> Unit) = runBlocking {
    val root = Files.createTempDirectory("repeated-header-position-").toString().toPath()
    val job = Job(coroutineContext[Job])
    val fixture = HeaderLibraryFixture(root / "library", CoroutineScope(coroutineContext + job))
    try {
        fixture.picker.loadLibrary()
        awaitHeader { fixture.picker.shelf.ready && fixture.picker.shelf.loading == null }
        test(fixture)
    } finally {
        fixture.picker.close()
        job.cancelAndJoin()
        FileSystem.SYSTEM.deleteRecursively(root)
    }
}

private suspend fun awaitHeader(condition: suspend () -> Boolean) = withTimeout(5_000) {
    while (!condition()) delay(1)
}

private fun headerMeasurer(reader: ReaderSession) = TextMeasurer(reader.fontResolver, Density(1f), LayoutDirection.Ltr)

private fun headerEntries(image: Boolean = false, headerRows: Int = 1, repeatHeader: Boolean = true, tailGate: Boolean = false): Map<String, ByteArray> {
    val head = (0 until headerRows).joinToString("") { row ->
        val content = if (image && row == 0) "<img id='picture' src='picture.png' width='14' height='10'/>H😀" else "H${row}😀"
        "<tr><th id='${if (row == 0) "header" else "header$row"}'>$content</th></tr>"
    }
    val rows = (0..39).joinToString("") { "<tr><td>row${it}😀</td></tr>" }
    val tail = if (tailGate) "<p id='after'>后文闸门</p><p>${"后续原文 ".repeat(100)}</p>" else ""
    val style = "html,body,p,table,th,td {margin:0;padding:0} body {font-family:monospace;font-size:16px;line-height:24px} " +
        "table {border-spacing:0} " + if (tailGate) "@font-face {font-family:before;src:url(before.otf);font-style:italic} " +
            "@font-face {font-family:after;src:url(after.otf);font-weight:700} " +
            "#before {font-family:before;font-style:italic} #after {font-family:after;font-weight:700}" else ""
    val intro = if (tailGate) "<p style='break-after:page'>intro</p><p id='before'>前文闸门</p>" else "<p>intro</p>"
    val body = "$intro<table>${if (repeatHeader) "<thead>$head</thead><tbody>$rows</tbody>" else "<tbody>$head$rows</tbody>"}</table>$tail"
    return progressBookEntries(listOf(body), style).toMutableMap().apply {
        if (image) {
            val png = ByteArrayOutputStream().also { output ->
                val bitmap = BufferedImage(14, 10, BufferedImage.TYPE_INT_RGB)
                check(ImageIO.write(bitmap, "png", output))
            }.toByteArray()
            this["OPS/picture.png"] = png
            this["OPS/book.opf"] = getValue("OPS/book.opf").decodeToString().replace("</manifest>",
                "<item id='picture' href='picture.png' media-type='image/png'/></manifest>").encodeToByteArray()
        }
        if (tailGate) {
            this["OPS/before.otf"] = ByteArray(28).also { it[1] = 1; it[5] = 1; it[23] = 28 }
            this["OPS/after.otf"] = getValue("OPS/before.otf")
            this["OPS/book.opf"] = getValue("OPS/book.opf").decodeToString().replace("</manifest>",
                "<item id='before' href='before.otf' media-type='font/otf'/>" +
                    "<item id='after' href='after.otf' media-type='font/otf'/></manifest>").encodeToByteArray()
        }
    }
}
