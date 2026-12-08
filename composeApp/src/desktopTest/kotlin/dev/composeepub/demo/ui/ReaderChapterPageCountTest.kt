package dev.composeepub.demo.ui

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderChapterPageCountTest {
    @Test
    fun `章内总页数只在完整封页后公布且取消后保留已知总数`() = withEpubBook(pageCountEntries()) { book ->
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val job = Job(coroutineContext[Job])
            val fonts = BookFonts { request ->
                if (request.style == FontStyle.Italic) {
                    started.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS)) { "测试字体闸门未释放" }
                }
                LoadedBookFont(Font("serif", request.weight, request.style)) {}
            }
            val resolver = createFontFamilyResolver()
            val reader = ReaderSession(book, { error("纯文字不解图") }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job))
            try {
                assertNull(reader.currentChapterPageCount)
                reader.setViewport(IntSize(200, 100), TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr))
                withTimeout(5_000) { started.await() }
                awaitPageCount { reader.currentPage != null }
                assertEquals(1, reader.currentChapterPageNumber)
                assertTrue(reader.currentChapterPending)
                assertNull(reader.currentChapterPageCount, "已交付的一页不能冒充完整章页数")
                release.countDown()
                awaitPageCount { reader.pageAt(PageTarget(0, null)) != null }
                assertEquals(3, reader.currentChapterPageCount)
                assertEquals(1, reader.currentChapterPageNumber)
                job.cancelAndJoin()
                assertEquals(3, reader.currentChapterPageCount, "冻结Flutter取消后保留已交付页与已知总数")
            } finally {
                release.countDown()
                job.cancelAndJoin()
                fonts.close()
            }
        }
    }
}

private suspend fun awaitPageCount(predicate: () -> Boolean) = withTimeout(5_000) {
    while (true) {
        Snapshot.sendApplyNotifications()
        if (predicate()) break
        delay(1)
    }
}

private fun pageCountEntries(): Map<String, ByteArray> = progressBookEntries(listOf(
    "<p style='break-after:page'>首页</p><p id='gate' style='break-after:page'>中页</p><p>尾页</p>",
), """
    @font-face { font-family:one; src:url(one.otf) }
    @font-face { font-family:two; src:url(two.otf); font-style:italic }
    html,body,p { margin:0;padding:0 } p { font-family:one;font-size:16px;line-height:20px }
    #gate { font-family:two;font-style:italic }
""".trimIndent()).toMutableMap().apply {
    this["OPS/book.opf"] = getValue("OPS/book.opf").decodeToString().replace("</manifest>",
        "<item id='one' href='one.otf' media-type='font/otf'/><item id='two' href='two.otf' media-type='font/otf'/></manifest>").encodeToByteArray()
    val sfnt = ByteArray(28).also { it[1] = 1; it[5] = 1; it[23] = 28 }
    this["OPS/one.otf"] = sfnt
    this["OPS/two.otf"] = sfnt
}
