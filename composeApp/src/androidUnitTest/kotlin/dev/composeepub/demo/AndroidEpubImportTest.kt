package dev.composeepub.demo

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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class AndroidEpubImportTest {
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
