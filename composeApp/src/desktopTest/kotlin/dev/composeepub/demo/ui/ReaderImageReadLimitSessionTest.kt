package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EPUB_IMAGE_HEADER_BYTES
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.ForwardingSource
import okio.Path
import okio.Source
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 红绿使用相同夹具与旧公共入口；只转发观察真实 ZIP source，不向生产添加测试钩子。 */
class ReaderImageReadLimitSessionTest {
    @Test
    fun `普通Archive超实例限额只读限定头而不完整读入`() {
        val picture = paddedReadLimitPng(READ_LIMIT + 1)
        withReadLimitSession(readLimitSpec("普通正文超限", picture, READ_LIMIT)) { f ->
            f.reader.setViewport(IntSize(200, 250), f.measurer)
            val pages = awaitDisplayBoxChapter(f.reader)
            assertNull(displayBoxImages(pages).single().bitmap)
            assertTrue(pages.joinToString { it.sourceText }.contains("后文"))
            assertNotNull(f.reader.currentCfi)
            assertEquals(0, f.decode.calls.get())
            assertEquals(listOf(EPUB_IMAGE_HEADER_BYTES.toLong()), f.reads.byteCounts(),
                "允许256KiB头探测，但超实例policy的完整载荷不能打开读取")
        }
    }

    @Test
    fun `固定页旧路也使用实例读限且不进入新采样`() {
        val picture = paddedReadLimitPng(READ_LIMIT + 1)
        val spec = DisplayBoxBookSpec("<img src='picture.png'/>", picture, layout = "fixed-page")
        withReadLimitSession(ReadLimitSpec("固定页旧路超限", displayBoxEntries(spec), READ_LIMIT)) { f ->
            f.reader.setViewport(IntSize(200, 250), f.measurer)
            val pages = awaitDisplayBoxChapter(f.reader)
            assertEquals(1, pages.size)
            assertNull(displayBoxImages(pages).single().bitmap)
            assertEquals(0, f.decode.sampled.get(), "不能把冻结固定页引入正文采样")
            assertEquals(listOf(EPUB_IMAGE_HEADER_BYTES.toLong()), f.reads.byteCounts())
        }
    }

    @Test
    fun `恰好实例限额可解码而超限不改变正文几何CFI与页数`() {
        val picture = paddedReadLimitPng(READ_LIMIT + 1)
        var accepted: List<ReadLimitPage>? = null
        for (limit in listOf(picture.size, picture.size - 1)) {
            withReadLimitSession(readLimitSpec("限额边界-$limit", picture, limit)) { f ->
                f.reader.setViewport(IntSize(200, 250), f.measurer)
                val pages = awaitDisplayBoxChapter(f.reader)
                val facts = pages.map(::readLimitPage)
                val image = displayBoxImages(pages).single()
                if (limit == picture.size) {
                    accepted = facts
                    assertEquals(30, assertNotNull(image.bitmap).width)
                    assertEquals(listOf(EPUB_IMAGE_HEADER_BYTES.toLong(), picture.size.toLong()), f.reads.byteCounts())
                } else {
                    assertNull(image.bitmap)
                    assertEquals(accepted, facts, "拒图不能改变原文、位置或布局")
                    assertEquals(listOf(EPUB_IMAGE_HEADER_BYTES.toLong()), f.reads.byteCounts())
                }
            }
        }
    }

    @Test
    fun `大小写唯一别名仍只完整读取一次规范来源`() {
        val picture = paddedReadLimitPng(READ_LIMIT + 1)
        val spec = DisplayBoxBookSpec("<p>前文</p><img src='PICTURE.PNG' width='30'/>" +
            "<img src='picture.png' width='30'/><p>后文</p>", picture)
        withReadLimitSession(ReadLimitSpec("大小写别名恰好上限", displayBoxEntries(spec), picture.size)) { f ->
            f.reader.setViewport(IntSize(200, 250), f.measurer)
            val images = displayBoxImages(awaitDisplayBoxChapter(f.reader))
            assertEquals(2, images.size)
            assertSame(assertNotNull(images[0].bitmap), images[1].bitmap)
            assertEquals(listOf(EPUB_IMAGE_HEADER_BYTES.toLong(), EPUB_IMAGE_HEADER_BYTES.toLong(), picture.size.toLong()),
                f.reads.byteCounts())
        }
    }

    @Test
    fun `脚注超既有默认限额时不打开完整载荷`() {
        val picture = paddedReadLimitPng(ReaderImagePolicy().maxImageBytes + 1)
        withReadLimitSession(ReadLimitSpec("脚注默认上限加一", readLimitNoteEntries(picture), READ_LIMIT)) { f ->
            val images = loadReadLimitFootnote(f)
            assertNull(images.single().bitmap)
            assertEquals(0, f.decode.calls.get())
            assertEquals(emptyList(), f.reads.byteCounts(), "脚注不需头探测，超限不得打开source")
        }
    }

    @Test
    fun `脚注恰好默认限额仍显示且不误用Resources较小限额`() {
        val picture = paddedReadLimitPng(ReaderImagePolicy().maxImageBytes)
        withReadLimitSession(ReadLimitSpec("脚注恰好默认上限", readLimitNoteEntries(picture), READ_LIMIT)) { f ->
            val images = loadReadLimitFootnote(f)
            assertEquals(120, assertNotNull(images.single().bitmap).width)
            assertEquals(1, f.decode.calls.get())
            assertEquals(0, f.decode.sampled.get())
            assertEquals(listOf(picture.size.toLong()), f.reads.byteCounts())
        }
    }

    @Test
    fun `没有Resources的历史直读路径不新增实例policy拒图`() {
        val picture = paddedReadLimitPng(READ_LIMIT + 1)
        val spec = readLimitSpec("无Resources历史路径", picture, READ_LIMIT).copy(withResources = false)
        withReadLimitSession(spec) { f ->
            f.reader.setViewport(IntSize(200, 250), f.measurer)
            val image = displayBoxImages(awaitDisplayBoxChapter(f.reader)).single()
            assertEquals(120, assertNotNull(image.bitmap).width)
            assertEquals(listOf(picture.size.toLong()), f.reads.byteCounts())
        }
    }
}

private const val READ_LIMIT = 512 * 1024
private const val READ_IMAGE_PATH = "OPS/picture.png"

private data class ReadLimitSpec(
    val label: String,
    val entries: Map<String, ByteArray>,
    val limit: Int,
    val withResources: Boolean = true,
)

private fun readLimitSpec(label: String, picture: ByteArray, limit: Int) = ReadLimitSpec(label,
    displayBoxEntries(DisplayBoxBookSpec("<p>前文</p><img src='picture.png' width='30'/><p>后文</p>", picture)), limit)

private data class ReadLimitFixture(
    val book: EpubBook,
    val reader: ReaderSession,
    val measurer: TextMeasurer,
    val reads: ReadLimitReads,
    val decode: ReadLimitDecoder,
)

private fun withReadLimitSession(spec: ReadLimitSpec, test: suspend (ReadLimitFixture) -> Unit) =
    withEpubBook(spec.entries) { book ->
        runBlocking {
            val reads = ReadLimitReads(book)
            val decode = ReadLimitDecoder()
            val directory = displayBoxCacheDirectory()
            val resources = ReaderImageResources(directory, decode::original, ReaderImagePolicy(maxImageBytes = spec.limit),
                sampleImage = decode::sample)
            val resolver = createFontFamilyResolver()
            val fonts = BookFonts { null }
            val job = Job(coroutineContext[Job])
            val reader = ReaderSession(book, decode::original, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job),
                imageResources = resources.takeIf { spec.withResources })
            try { test(ReadLimitFixture(book, reader, TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), reads, decode)) }
            finally {
                job.cancelAndJoin()
                resources.close(); resources.awaitClosed()
                fonts.close()
                removeDisplayBoxCache(directory)
                val picture = spec.entries.getValue(READ_IMAGE_PATH)
                val sha = MessageDigest.getInstance("SHA-256").digest(picture).joinToString("") { "%02x".format(it) }
                println("S75B_READ label=${spec.label} declared=${picture.size} policy=${spec.limit} " +
                    "header=$EPUB_IMAGE_HEADER_BYTES fixtureSha256=$sha reads=${reads.events}")
            }
        }
    }

private class ReadLimitDecoder {
    val calls = AtomicInteger()
    val sampled = AtomicInteger()
    fun original(bytes: ByteArray): ImageBitmap? {
        calls.incrementAndGet()
        return decodeDisplayBoxOriginal(bytes)
    }
    fun sample(bytes: ByteArray, width: Int): ImageBitmap? {
        calls.incrementAndGet(); sampled.incrementAndGet()
        return sampleDisplayBoxBitmap(bytes, width)
    }
}

private class ReadLimitRead {
    val bytes = AtomicLong()
    val operations = AtomicInteger()
    @Volatile var closed = false
    override fun toString(): String = "{bytes=${bytes.get()},operations=${operations.get()},closed=$closed}"
}

/** 仅替换本测试书对象的FS转发层；不伪造metadata、读取数据或生产返回值。 */
private class ReadLimitReads(book: EpubBook) {
    val events = CopyOnWriteArrayList<ReadLimitRead>()
    init {
        val field = EpubBook::class.java.getDeclaredField("archive").apply { isAccessible = true }
        val archive = field.get(book) as FileSystem
        field.set(book, object : ForwardingFileSystem(archive) {
            override fun source(file: Path): Source {
                val source = super.source(file)
                if (file.toString().trimStart('/') != READ_IMAGE_PATH) return source
                val event = ReadLimitRead().also(events::add)
                return object : ForwardingSource(source) {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        event.operations.incrementAndGet()
                        return super.read(sink, byteCount).also { if (it > 0) event.bytes.addAndGet(it) }
                    }
                    override fun close() {
                        try { super.close() } finally { event.closed = true }
                    }
                }
            }
        })
    }
    fun byteCounts(): List<Long> = events.map { assertTrue(it.closed); it.bytes.get() }
}

private data class ReadLimitPage(
    val text: String,
    val offsets: Pair<Int, Int>,
    val cfis: Pair<String?, String?>,
    val lineRects: List<androidx.compose.ui.geometry.Rect>,
    val images: List<dev.composeepub.demo.layout.ReaderImage>,
)

private fun readLimitPage(page: ReaderPage) = ReadLimitPage(page.sourceText, page.firstOffset to page.endOffset,
    page.firstCfi to page.endCfi, page.lines.map { it.rect }, page.images.map { it.copy(bitmap = null) })

/** 在IEND前插入合法私有ancillary chunk；尺寸和像素不变，载荷大于256KiB头窗口。 */
private fun paddedReadLimitPng(size: Int): ByteArray {
    val png = displayBoxPng()
    val padding = ByteArray(size - png.size - 12)
    check(padding.size > EPUB_IMAGE_HEADER_BYTES)
    val kind = "raNd".encodeToByteArray()
    val crc = CRC32().apply { update(kind); update(padding) }.value.toInt()
    return Buffer().write(png, 0, png.size - 12).writeInt(padding.size).write(kind).write(padding).writeInt(crc)
        .write(png, png.size - 12, 12).readByteArray().also { check(it.size == size) }
}

private fun readLimitNoteEntries(picture: ByteArray): Map<String, ByteArray> = displayBoxEntries(DisplayBoxBookSpec(
    "<p>正文<a epub:type='noteref' href='notes.xhtml#fn'>[1]</a></p>", picture,
)).toMutableMap().apply {
    this["OPS/book.opf"] = """<package><manifest><item id="c" href="chapter.xhtml" media-type="application/xhtml+xml"/><item id="n" href="notes.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c"/></spine></package>""".encodeToByteArray()
    this["OPS/notes.xhtml"] = """<html><body><aside id="fn" epub:type="footnote"><p>注释<img src="picture.png"/></p></aside></body></html>""".encodeToByteArray()
}

private suspend fun loadReadLimitFootnote(f: ReadLimitFixture): List<ReaderFootnoteImage> {
    f.reader.setViewport(IntSize(200, 250), f.measurer)
    awaitDisplayBoxChapter(f.reader)
    val page = assertNotNull(f.reader.currentPage)
    val chapter = f.book.loadChapter(0)
    val link = chapter.links.single()
    val note = assertNotNull(f.book.resolveLink(chapter, link.sourcePath)?.footnote)
    return f.reader.loadFootnoteImages(note, page, 0, f.reader.navigationVersion)
}
