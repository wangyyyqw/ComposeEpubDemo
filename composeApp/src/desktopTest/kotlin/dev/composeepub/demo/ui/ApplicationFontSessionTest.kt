package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.engine.EpubLinkResult
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import java.nio.ByteBuffer
import java.nio.ByteOrder
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Source
import okio.ByteString.Companion.toByteString

class ApplicationFontSessionTest {
    @Test
    fun 不可变应用资产跨会话复用字体并逐次释放租约() = withEpubBook(applicationEntries(1)) { book ->
        val fixture = ApplicationSessionFonts()
        checkNotNull(fixture.platform.applicationFonts).assetsPool = AssetFontPool()
        val chapter = book.loadChapter(0)
        val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
        val pages = List(2) {
            val fonts = fixture.platform.bookFonts(lazyOf(fixture.resolver))
            val lease = fonts.chapterLease(styled) { error("内置字体不应读取 EPUB") }
            try {
                paginateChapter(chapter, styled.root, 137, 400, fixture.measurer(), fontFamilyFor = lease.resolve)
                    .map { it.firstOffset to it.endOffset }
            } finally {
                lease.close()
                fonts.close()
            }
        }
        assertEquals(pages.first(), pages.last())
        assertEquals(1, fixture.reads.get())
        assertEquals(1, fixture.loads.get())
        assertEquals(1, fixture.releases.get())
        assertEquals(0, fixture.active.get())
    }

    @Test
    fun 同一视口在日夜间切换时重新级联并保留原文位置() {
        val css = "p{margin:0} @media(prefers-color-scheme:dark){p{break-before:page}}"
        withEpubBook(progressBookEntries(listOf("<p>甲</p><p>乙</p>"), css)) { book -> runBlocking {
            val fixture = ApplicationSessionFonts()
            val job = Job(coroutineContext[Job])
            val fonts = fixture.platform.bookFonts(lazyOf(fixture.resolver))
            val reader = ReaderSession(book, { null }, fonts, lazyOf(fixture.resolver), CoroutineScope(coroutineContext + job))
            try {
                val measurer = fixture.measurer()
                val size = IntSize(340, 530)
                reader.setEpubContentSize(size, measurer)
                awaitApplicationPage { reader.currentChapterPageCount != null }
                val anchor = assertNotNull(reader.readingCfi)
                assertEquals(1, reader.currentChapterPageCount)
                reader.setEpubContentSize(size, measurer, null, 1f, null, dark = true)
                awaitApplicationPage { reader.currentChapterPageCount != null }
                assertEquals(2, reader.currentChapterPageCount)
                assertEquals(anchor, reader.readingCfi)
                reader.setEpubContentSize(size, measurer)
                awaitApplicationPage { reader.currentChapterPageCount != null }
                assertEquals(1, reader.currentChapterPageCount)
            } finally { job.cancelAndJoin(); fonts.close() }
        } }
    }

    @Test
    fun 同章字号重排复用章节与外链样式但视口变化重新解析媒体条件() {
        val entries = progressBookEntries(listOf("<p>测试正文</p>"), "@import 'media.css';") +
            ("OPS/media.css" to "p{color:blue}".encodeToByteArray())
        withEpubBook(entries) { book -> runBlocking {
            val document = countLocalUrlReads(book, "OPS/chapter0.xhtml")
            val sheet = countLocalUrlReads(book, "OPS/media.css")
            val fixture = ApplicationSessionFonts()
            val job = Job(coroutineContext[Job])
            val fonts = fixture.platform.bookFonts(lazyOf(fixture.resolver))
            val reader = ReaderSession(book, { null }, fonts, lazyOf(fixture.resolver), CoroutineScope(coroutineContext + job))
            try {
                reader.layout(340, 530, dev.composeepub.demo.css.CssReaderStyle(fontSize = 18f))
                val original = reader.readingCfi
                reader.layout(340, 530, dev.composeepub.demo.css.CssReaderStyle(fontSize = 20f))
                assertEquals(original, reader.readingCfi)
                assertEquals(1, document.get())
                assertEquals(1, sheet.get())
                reader.layout(530, 340)
                assertEquals(1, document.get())
                assertEquals(2, sheet.get())
            } finally { job.cancelAndJoin(); fonts.close() }
        } }
    }

    @Test
    fun 日夜切换和连续打开直接脚注复用正文已读取的导入规则() {
        val body = """<p id="p"><a reader_footer_note="灯塔">MiXeD</a></p>"""
        val css = """@media(prefers-color-scheme:dark){a:hover::after{content:'夜 ' attr(reader_footer_note)}}
            @media(prefers-color-scheme:light){a{text-transform:uppercase}}"""
        val entries = progressBookEntries(listOf(body), "@import 'media.css';") +
            ("OPS/media.css" to css.encodeToByteArray())
        withEpubBook(entries) { book -> runBlocking {
            val reads = countLocalUrlReads(book, "OPS/media.css")
            val fixture = ApplicationSessionFonts()
            val job = Job(coroutineContext[Job])
            val fonts = fixture.platform.bookFonts(lazyOf(fixture.resolver))
            val reader = ReaderSession(book, { null }, fonts, lazyOf(fixture.resolver), CoroutineScope(coroutineContext + job))
            try {
                for (dark in listOf(false, true, false)) {
                    val page = reader.reading.layoutForColorScheme(IntSize(340, 530), dark)
                    val point = page.boundsForRange(0, 1).first().center
                    repeat(2) {
                        assertEquals(EpubLinkResult.Footnote, page.openLinkAt(point))
                        assertEquals(if (dark) "夜 灯塔" else "MIXED", reader.reading.footnote.value?.text)
                        assertEquals("MiXeD", reader.reading.footnote.value?.label)
                        reader.reading.dismissFootnote()
                    }
                }
                assertEquals(2, reads.get())
            } finally { job.cancelAndJoin(); fonts.close() }
        } }
    }

    @Test
    fun `真实EPUB优先使用可用书内字体且缺失时宋黑别名回退应用字体`() {
        val url = localUrlFont()
        val lineEnds = listOf("宋体", "黑体", "楷体", "仿宋", "DK-XIAOBIAOSONG", "UnknownLocalFace").associateWith { alias ->
            localSessionLineEnds(alias, url)
        }
        val embedded = lineEnds.getValue("UnknownLocalFace")
        for ((alias, ends) in lineEnds) assertEquals(embedded, ends, alias)
        val song = localSessionLineEnds("宋体", null)
        val hei = localSessionLineEnds("黑体", null)
        assertTrue(song != embedded, "宋体回退后断行应随实际使用的字体改变")
        assertTrue(hei != embedded, "黑体回退后断行应随实际使用的字体改变")
    }

    @Test
    fun `无face真实EPUB的应用字节改变正式分页而非仅改变family参数`() = withEpubBook(applicationEntries(1)) { book ->
        val fixture = ApplicationSessionFonts()
        val fonts = fixture.platform.bookFonts(lazyOf(fixture.resolver))
        try {
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
            assertTrue(styled.fontFaces.isEmpty())
            val lease = fonts.chapterLease(styled) { error("无书内字体不应读取EPUB字体") }
            try {
                val measurer = fixture.measurer()
                val changed = listOf(68, 91, 137).any { width ->
                    val supplied = paginateChapter(chapter, styled.root, width, 4000, measurer, fontFamilyFor = lease.resolve)
                    val platform = paginateChapter(chapter, styled.root, width, 4000, measurer)
                    supplied.flatMap { it.lines }.map { it.firstOffset to it.endOffset } !=
                        platform.flatMap { it.lines }.map { it.firstOffset to it.endOffset }
                }
                assertTrue(changed, "同一正式EPUB的断行必须实际消费不同字体字节")
                assertEquals(1, fixture.reads.get())
                assertEquals(1, lease.sourceBytes.size)
            } finally { lease.close() }
        } finally { fonts.close() }
        assertEquals(0, fixture.active.get())
    }

    @Test
    fun `正式工厂到Session在IO准备返回后加载且跨章共享重排恢复CFI并由任务释放`() =
        withEpubBook(applicationEntries(2)) { book -> runBlocking {
            val fixture = ApplicationSessionFonts()
            val fonts = fixture.platform.bookFonts(lazyOf(fixture.resolver))
            val job = Job(coroutineContext[Job])
            val reader = ReaderSession(book, { error("纯文字不解图") }, fonts, lazyOf(fixture.resolver), CoroutineScope(coroutineContext + job))
            try {
                reader.setViewport(IntSize(140, 90), fixture.measurer())
                awaitApplicationPage { reader.currentPage != null && reader.pageAt(PageTarget(1, null)) != null }
                assertEquals(1, fixture.reads.get(), "相邻章节共享实际应用来源")
                val cfi = assertNotNull(reader.currentCfi)
                val old = reader.currentPage
                reader.setViewport(IntSize(200, 110), fixture.measurer())
                awaitApplicationPage { reader.currentPage != null && reader.currentPage !== old }
                assertEquals(cfi, reader.currentCfi)
                assertEquals(200, reader.currentPage?.viewportWidth)
                val visible = assertNotNull(reader.currentPage)
                job.cancelAndJoin()
                assertEquals(0, fixture.active.get(), "任务必须先归还lease而不是依赖fonts.close")
                assertSame(visible, reader.currentPage, "取消后仍可读取已交付页，字体lease仍由任务归还")
            } finally { job.cancelAndJoin(); fonts.close() }
            assertEquals(fixture.loads.get(), fixture.releases.get())
        } }

    @Test
    fun `应用字体同步加载中取消关书不发布旧页且不泄漏已加载来源`() =
        withEpubBook(applicationEntries(1)) { book -> runBlocking {
            val started = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val fixture = ApplicationSessionFonts {
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS)) { "字体闸门未释放" }
            }
            val fonts = fixture.platform.bookFonts(lazyOf(fixture.resolver))
            val job = Job(coroutineContext[Job])
            val reader = ReaderSession(book, { null }, fonts, lazyOf(fixture.resolver), CoroutineScope(coroutineContext + job))
            try {
                reader.setViewport(IntSize(140, 90), fixture.measurer())
                withTimeout(5_000) { started.await() }
                job.cancel()
                release.countDown()
                job.join()
                assertNull(reader.currentPage)
                assertNull(reader.currentCfi)
                assertEquals(0, fixture.active.get())
                assertEquals(fixture.loads.get(), fixture.releases.get())
            } finally { release.countDown(); job.cancelAndJoin(); fonts.close() }
        } }
}

private class ApplicationSessionFonts(private val beforeLoad: () -> Unit = {}) {
    val reads = AtomicInteger()
    val loads = AtomicInteger()
    val releases = AtomicInteger()
    val active = AtomicInteger()
    val loadedSha256 = CopyOnWriteArrayList<String>()
    val resolver = createFontFamilyResolver()
    private val bytes = syntheticTrueTypeFont()
    private val supply = ApplicationFontSupply(listOf(applicationAsset(bytes))) { reads.incrementAndGet(); bytes }
    val platform = ReaderFontPlatform({ resolver }, applicationFonts = supply) { request ->
        beforeLoad()
        val font = request.inMemory(::Font)
        loadedSha256 += request.bytes.toByteString().sha256().hex()
        loads.incrementAndGet()
        active.incrementAndGet()
        LoadedBookFont(font.font) { font.release(); active.decrementAndGet(); releases.incrementAndGet() }
    }
    fun measurer() = TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)
}

private fun localSessionLineEnds(alias: String, url: ByteArray?): List<Int> {
    var ends = emptyList<Int>()
    withEpubBook(localSessionEntries(alias, url)) { book -> runBlocking {
        val urlReads = countLocalUrlReads(book)
        val fixture = ApplicationSessionFonts()
        val fonts = fixture.platform.bookFonts(lazyOf(fixture.resolver))
        val job = Job(coroutineContext[Job])
        val reader = ReaderSession(book, { error("纯文字不解图") }, fonts, lazyOf(fixture.resolver), CoroutineScope(coroutineContext + job))
        try {
            reader.setViewport(IntSize(140, 4000), fixture.measurer())
            awaitApplicationPage { reader.currentChapterPageCount != null }
            val page = assertNotNull(reader.currentPage)
            assertEquals("A".repeat(240), page.lines.joinToString("") { it.textLayout.layoutInput.text.text.substring(it.layoutStart, it.layoutEnd) })
            assertTrue(page.lines.all { it.textLayout.size.width > 0 })
            ends = page.lines.map { it.endOffset }
            val cfi = assertNotNull(reader.currentCfi)
            assertEquals(0, book.chapterIndexForCfi(cfi))
            val styled = prepareChapterStyles(book.loadChapter(0), loadResource = book::readResource)
            val lease = fonts.chapterLease(styled, book::readFont)
            val urlSelected = url != null
            try {
                assertNotNull(lease.resolve(listOf("LocalCase", "monospace")))
                assertEquals(if (urlSelected) 1 else 0, urlReads.get(), alias)
                assertEquals(if (!urlSelected && alias == "宋体") 1 else 0, fixture.reads.get(), alias)
                if (alias == "宋体" || urlSelected) {
                    assertEquals(if (urlSelected) FontSourceDomain.Book else FontSourceDomain.Application, lease.sourceBytes.keys.single().domain)
                    assertEquals(listOf((url ?: syntheticTrueTypeFont()).toByteString().sha256().hex()), fixture.loadedSha256.toList())
                } else assertTrue(lease.sourceBytes.isEmpty())
                assertEquals(if (urlSelected) emptyList() else listOf(FrozenFontRequest.localAlias(alias)), lease.resolutions.single().locals.map { it.alias })
                println("local字体回归：输入=$alias；URL读取=${urlReads.get()}；应用读取=${fixture.reads.get()}；" +
                    "来源字节=${lease.sourceBytes}；加载SHA256=${fixture.loadedSha256}；TLR行末=$ends")
            } finally { lease.close() }
            reader.setViewport(IntSize(200, 4000), fixture.measurer())
            awaitApplicationPage { reader.currentPage != null && reader.currentPage !== page }
            assertEquals(cfi, reader.currentCfi)
            assertEquals(if (urlSelected) 2 else 0, urlReads.get(), "重排释放最后租约后允许重新读取，缺失的字体文件不应触发读取")
        } finally { job.cancelAndJoin(); fonts.close() }
        assertEquals(0, fixture.active.get())
        assertEquals(fixture.loads.get(), fixture.releases.get())
    } }
    return ends
}

/** 只转发真实归档读取并计数，沿用现有会话测试的 FS 观测方式。 */
private fun countLocalUrlReads(book: EpubBook, path: String = "OPS/good.ttf"): AtomicInteger {
    val reads = AtomicInteger()
    val field = EpubBook::class.java.getDeclaredField("archive").apply { isAccessible = true }
    val archive = field.get(book) as FileSystem
    field.set(book, object : ForwardingFileSystem(archive) {
        override fun source(file: Path): Source {
            if (file.toString().trimStart('/') == path) reads.incrementAndGet()
            return super.source(file)
        }
    })
    return reads
}

private fun localSessionEntries(alias: String, url: ByteArray?): Map<String, ByteArray> {
    val entries = progressBookEntries(listOf("<p>${"A".repeat(240)}</p>"), """
        @font-face { font-family:LocalCase;src:local('$alias') format('woff2'),url(good.ttf) }
        html,body,p {margin:0;padding:0} p {font-family:LocalCase,monospace;font-size:20px;line-height:24px;text-align:left}
    """.trimIndent()).toMutableMap()
    entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
        "<item id=\"font\" href=\"good.ttf\" media-type=\"font/ttf\"/></manifest>").encodeToByteArray()
    if (url != null) entries["OPS/good.ttf"] = url
    return entries
}

/** 在既有可加载 fixture 上缩小 advance 并重算 sfnt 校验，不引入外部字体。 */
private fun localUrlFont(): ByteArray {
    val bytes = syntheticTrueTypeFont()
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
    val tables = (0 until buffer.getShort(4).toInt()).associate { index ->
        val entry = 12 + index * 16
        bytes.copyOfRange(entry, entry + 4).decodeToString() to entry
    }
    val hmtx = tables.getValue("hmtx")
    val offset = buffer.getInt(hmtx + 8)
    for (index in offset until offset + buffer.getInt(hmtx + 12) step 4)
        buffer.putShort(index, (buffer.getShort(index).toInt() / 2).toShort())
    val head = buffer.getInt(tables.getValue("head") + 8)
    buffer.putInt(head + 8, 0)
    for (entry in tables.values) buffer.putInt(entry + 4, localFontChecksum(bytes, buffer.getInt(entry + 8), buffer.getInt(entry + 12)).toInt())
    buffer.putInt(head + 8, (0xb1b0afbaL - localFontChecksum(bytes, 0, bytes.size)).toInt())
    return bytes
}

private fun localFontChecksum(bytes: ByteArray, offset: Int, length: Int): Long =
    (0 until length step 4).sumOf { start ->
        (0..3).fold(0L) { sum, index -> (sum shl 8) or (bytes.getOrElse(offset + start + index) { 0 }.toLong() and 255) }
    } and 0xffffffffL

private suspend fun awaitApplicationPage(predicate: () -> Boolean) = withTimeout(5_000) {
    while (!predicate()) delay(1)
}

private fun applicationEntries(chapters: Int) = progressBookEntries(List(chapters) { "<p>${"A".repeat(240)}</p>" },
    "html,body,p {margin:0;padding:0} p {font-family:宋体;font-size:20px;line-height:24px;text-align:left}")
