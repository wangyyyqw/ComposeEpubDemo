package dev.composeepub.demo

import dev.composeepub.demo.library.LibraryStore
import dev.composeepub.demo.library.TxtChapter
import dev.composeepub.demo.library.createTxtEpubBytes
import dev.composeepub.demo.ui.ReaderPicker
import dev.composeepub.demo.ui.ReaderPreferencesStore
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath

class AndroidEpubImportTest {
    @Test
    fun 批量读取前释放上一本且单项失败不影响后续去重() = withImportPicker { cache, picker, library ->
        val content = createTxtEpubBytes("样书", "a".repeat(64), listOf(TxtChapter("第一章", listOf("正文"))),
            "2026-01-01T00:00:00Z")
        val cacheCounts = mutableListOf<Int>()
        picker.importBooks {
            androidBookSelections(listOf("原书", "失败", "重复"), cache, { "$it.epub" }) { name ->
                cacheCounts += cache.listFiles().orEmpty().size
                if (name == "失败") throw IOException("无法读取文件")
                content.inputStream()
            }
        }
        withTimeout(5_000) { while (picker.shelf.loading != null) delay(5) }
        // 打开流时已创建本项的空文件，上一项必须已经释放。
        assertEquals(listOf(1, 1, 1), cacheCounts)
        assertTrue(cache.listFiles().orEmpty().isEmpty())
        assertTrue(picker.shelf.importSummary.orEmpty().contains("已导入 1 本，重复 1 本，失败 1 本"))
        val book = library.books().single()
        assertContentEquals(content, File(library.bookPath(book).toString()).readBytes())
    }

    @Test
    fun 取消批次后不再打开后续文档且已导入的书仍保留() = withImportPicker { cache, picker, library ->
        val reading = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val opened = mutableListOf<Int>()
        picker.importBooks {
            androidBookSelections(listOf(1, 2, 3), cache, { "$it.txt" }) { index ->
                opened += index
                if (index == 2) {
                    reading.complete(Unit)
                    check(resume.await(5, TimeUnit.SECONDS))
                }
                "第一章\n第 $index 本正文".encodeToByteArray().inputStream()
            }
        }
        try {
            withTimeout(5_000) { reading.await() }
            picker.leave()
        } finally {
            resume.countDown()
        }
        withTimeout(5_000) { while (picker.shelf.loading != null) delay(5) }
        assertEquals(listOf(1, 2), opened)
        assertEquals("1", library.books().single().title)
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun 单本TXT取消预览后释放缓存() = withImportPicker { cache, picker, library ->
        picker.importBooks {
            androidBookSelections(listOf("样书.txt"), cache, { it }) { "第一章\n正文".encodeToByteArray().inputStream() }
        }
        withTimeout(5_000) { while (picker.shelf.txtImportPreview == null) delay(5) }
        assertEquals(1, cache.listFiles().orEmpty().size)
        picker.cancelTxtPreview()
        withTimeout(5_000) { while (picker.shelf.loading != null) delay(5) }
        assertTrue(cache.listFiles().orEmpty().isEmpty())
        assertTrue(library.books().isEmpty())
    }

    private fun withImportPicker(test: suspend (File, ReaderPicker, LibraryStore) -> Unit) = withCacheDirectory { root ->
        coroutineScope {
            val directory = root.resolve("library").absolutePath.toPath()
            val library = LibraryStore(directory)
            val picker = ReaderPicker(this, library, { null }, directory / "images", ReaderPreferencesStore(directory))
            try {
                test(root.resolve("cache").apply { mkdir() }, picker, library)
            } finally {
                picker.closeAndJoin()
            }
        }
    }

    @Test
    fun latePickerResultIsConsumedBeforeNextRequest() = runBlocking {
        val request = OpenDocumentRequest<String>()
        val abandoned = async(start = CoroutineStart.UNDISPATCHED) { request.awaitResult {} }
        abandoned.cancelAndJoin()
        assertEquals(null, request.awaitResult { error("前一次系统选择仍在等待结果") })

        request.complete("上一次选择")
        assertEquals(null, request.awaitResult { request.complete(null) })
        assertEquals("新书", request.awaitResult { request.complete("新书") })
    }

    @Test
    fun copiedBookIsAvailableUntilReleased() = withCacheDirectory { cacheDir ->
        val content = ByteArray(24_000) { it.toByte() }
        val picked = copyBookToCache(cacheDir) { content.inputStream() }
        val copy = File(picked.path.toString())
        assertEquals(cacheDir, copy.parentFile)
        assertContentEquals(content, copy.readBytes())

        picked.cleanup()
        assertTrue(cacheDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun providerDisplayNameSurvivesTheTemporaryCacheName() = withCacheDirectory { cacheDir ->
        val picked = copyBookToCache(cacheDir, displayName = "原始书名.epub") { byteArrayOf(1).inputStream() }
        assertEquals("原始书名.epub", picked.displayName)
        assertTrue(File(picked.path.toString()).exists())
        picked.cleanup()
        assertTrue(cacheDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun readFailureRemovesPartialCopy() = withCacheDirectory { cacheDir ->
        val stream = object : InputStream() {
            private var started = false

            override fun read(): Int = error("应按块读取")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (started) throw IOException("读取中断")
                started = true
                buffer[offset] = 42
                return 1
            }
        }

        assertFailsWith<IOException> { copyBookToCache(cacheDir) { stream } }
        assertTrue(cacheDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun oversizedCopyRemovesPartialCopy() = withCacheDirectory { cacheDir ->
        val content = ByteArray(1025)
        assertFailsWith<IOException> {
            copyBookToCache(cacheDir, maxBytes = 1024) { content.inputStream() }
        }
        assertTrue(cacheDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun cancellingInFlightCopyClosesStreamAndRemovesTemporaryFile() = withCacheDirectory { cacheDir ->
        val reading = CompletableDeferred<Unit>()
        val resumeRead = CountDownLatch(1)
        var closed = false
        val stream = object : InputStream() {
            override fun read(): Int = error("应按块读取")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                reading.complete(Unit)
                check(resumeRead.await(5, TimeUnit.SECONDS))
                return 1
            }
            override fun close() { closed = true }
        }

        coroutineScope {
            val copy = async { copyBookToCache(cacheDir) { stream } }
            try {
                withTimeout(5_000) { reading.await() }
                assertEquals(1, cacheDir.listFiles().orEmpty().size)
            } finally {
                copy.cancel()
                resumeRead.countDown()
                copy.join()
            }
        }
        assertTrue(closed)
        assertTrue(cacheDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun txtSelectionKeepsItsExtensionAndTemporaryFileIsReleased() = withCacheDirectory { cacheDir ->
        val picked = copyBookToCache(cacheDir, displayName = "小说.txt") { "正文".encodeToByteArray().inputStream() }
        val copy = File(picked.path.toString())
        assertEquals("txt", copy.extension)
        assertEquals("小说.txt", picked.displayName)
        assertEquals("正文", copy.readText())
        picked.cleanup()
        assertTrue(cacheDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun unsupportedSelectionDoesNotLeaveATemporaryFile() = withCacheDirectory { cacheDir ->
        assertFailsWith<IOException> {
            copyBookToCache(cacheDir, displayName = "document.pdf") { byteArrayOf(1).inputStream() }
        }
        assertTrue(cacheDir.listFiles().orEmpty().isEmpty())
    }

    private fun withCacheDirectory(test: suspend (File) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("epub-import-test").toFile()
        try {
            test(directory)
        } finally {
            directory.deleteRecursively()
        }
    }
}
