package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReaderImageSessionCompletionTest {
    @Test
    fun `纯图首个可用页仅为前缀而封页后完整三页并保持重排锚点`() = withCompletionSession { reader, measurer, dispatcher, job, firstReadable ->
        reader.setViewport(IntSize(100, 50), measurer)
        driveCompletionSession(reader, dispatcher, job) { firstReadable.isCompleted }
        val prefix = firstReadable.await()
        printCompletionSnapshot("首个可用页", prefix)
        assertEquals(1, prefix.pages.size)
        assertSame(prefix.pages.first(), prefix.currentPage)
        assertNull(prefix.chapterPageCount)
        assertNull(prefix.lastPage)
        assertTrue(prefix.pending)
        driveCompletionSession(reader, dispatcher, job) { reader.pageAt(PageTarget(0, null)) != null }
        val pages = completionPages(reader)
        assertEquals(3, pages.size)
        assertEquals(3, reader.currentChapterPageCount)
        assertFalse(reader.currentChapterPending)
        assertTrue(pages.all { it.firstOffset == 0 && it.endOffset == 0 })
        printCompletionSnapshot("整章封页", completionSnapshot(reader, pages))
        reader.commit(PageTarget(0, 1))
        val anchor = assertNotNull(reader.currentPage?.images?.single()?.cfi)
        assertTrue(reader.isCfiOnCurrentPage(anchor))
        assertFalse(reader.isCfiOnCurrentPage(assertNotNull(pages[0].images.single().cfi)))
        for (width in listOf(140, 80, 100)) {
            reader.prepareTarget(PageTarget(0, 2))
            reader.setViewport(IntSize(width, 60), measurer)
            driveCompletionSession(reader, dispatcher, job) { reader.pageAt(PageTarget(0, null)) != null }
            assertEquals(3, completionPages(reader).size)
            assertEquals(3, reader.currentChapterPageCount)
            assertEquals(anchor, reader.currentPage?.images?.single()?.cfi)
            assertTrue(reader.isCfiOnCurrentPage(anchor))
            printCompletionSnapshot("重排宽度$width", completionSnapshot(reader))
        }
    }
}

/** 只单步驱动Session消费者，原IO生产者、分页和批次通道保持真实实现。 */
private class CompletionSessionDispatcher : CoroutineDispatcher() {
    private val continuations = Channel<Runnable>(Channel.UNLIMITED)

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        check(continuations.trySend(block).isSuccess)
    }

    suspend fun runNextOrJoin(job: Job) = select<Unit> {
        continuations.onReceive { it.run() }
        job.onJoin { }
    }

    fun close() = continuations.cancel()
}

private fun withCompletionSession(
    test: suspend (ReaderSession, TextMeasurer, CompletionSessionDispatcher, Job, Deferred<CompletionSnapshot>) -> Unit,
) = withEpubBook(completionEntries()) { book ->
    runBlocking {
        val dispatcher = CompletionSessionDispatcher()
        val job = Job(coroutineContext[Job])
        val fonts = BookFonts { null }
        val resolver = createFontFamilyResolver()
        val firstReadable = CompletableDeferred<CompletionSnapshot>()
        lateinit var reader: ReaderSession
        reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + dispatcher + job),
            onPositionChanged = {
                if (!firstReadable.isCompleted && reader.currentPage != null) {
                    firstReadable.complete(completionSnapshot(reader))
                }
            })
        try {
            test(reader, TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr), dispatcher, job, firstReadable)
        } finally {
            job.cancel()
            try {
                withTimeout(5_000) { while (!job.isCompleted) dispatcher.runNextOrJoin(job) }
            } finally {
                fonts.close()
                dispatcher.close()
            }
        }
    }
}

/** 依据公开可读状态推进续体，不使用固定sleep或提高原5秒超时。 */
private suspend fun driveCompletionSession(
    reader: ReaderSession, dispatcher: CompletionSessionDispatcher, job: Job, ready: () -> Boolean,
) = withTimeout(5_000) {
    while (!ready()) {
        check(!reader.currentChapterFailed) { "纯图章节分页失败" }
        dispatcher.runNextOrJoin(job)
    }
}

private fun completionPages(reader: ReaderSession): List<ReaderPage> = buildList {
    var index = 0
    while (true) add(reader.pageAt(PageTarget(0, index++)) ?: break)
}

private data class CompletionSnapshot(
    val pages: List<ReaderPage>,
    val currentPage: ReaderPage?,
    val chapterPageCount: Int?,
    val lastPage: ReaderPage?,
    val pending: Boolean,
    val cfi: String?,
)

private fun completionSnapshot(reader: ReaderSession, pages: List<ReaderPage> = completionPages(reader)) =
    CompletionSnapshot(pages, reader.currentPage, reader.currentChapterPageCount, reader.pageAt(PageTarget(0, null)),
        reader.currentChapterPending, reader.currentCfi)

private fun printCompletionSnapshot(stage: String, snapshot: CompletionSnapshot) {
    println("封页回归：阶段=$stage；已发布=${snapshot.pages.size}；总页数=${snapshot.chapterPageCount}；" +
        "pending=${snapshot.pending}；末页可读=${snapshot.lastPage != null}；" +
        "图片CFI=${snapshot.pages.flatMap { it.images }.map { it.cfi }}；当前CFI=${snapshot.cfi}")
}

/** 复用旧纯图用例的正文、CSS、路径及返回null的decoder参数。 */
private fun completionEntries(): Map<String, ByteArray> = buildMap {
    put("mimetype", "application/epub+zip".encodeToByteArray())
    put("META-INF/container.xml", """
        <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
            <rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles>
        </container>
    """.trimIndent().encodeToByteArray())
    put("OPS/book.opf", """
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
            <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>会话测试</dc:title></metadata>
            <manifest><item id="chapter0" href="chapter0.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="chapter0"/></spine>
        </package>
    """.trimIndent().encodeToByteArray())
    val css = "img { display: block; break-after: page; width: 24px; height: 36px; }"
    val body = (0..2).joinToString("") { "<img id=\"image$it\" src=\"marker0.png\"/>" }
    put("OPS/chapter0.xhtml", ("<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><style>" +
        "html, body, p { margin: 0; padding: 0; } p { font-size: 16px; line-height: 20px; } $css" +
        "</style></head><body>$body</body></html>").encodeToByteArray())
    put("OPS/marker0.png", byteArrayOf(0))
}
