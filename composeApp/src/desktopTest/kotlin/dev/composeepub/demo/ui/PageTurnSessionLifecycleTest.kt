package dev.composeepub.demo.ui

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PageTurnSessionLifecycleTest {
    @Test
    fun `翻页宿主仍存活时取消Session保留只读页但立即隐藏位移并拒绝交互`() =
        withEpubBook(progressBookEntries(listOf("<p style='break-after:page'>FIRST</p><p>SECOND</p>"),
            "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:24px}")) { book -> runBlocking {
            val readerJob = Job(coroutineContext[Job])
            val turnJob = Job(coroutineContext[Job])
            val fonts = BookFonts { null }
            val resolver = createFontFamilyResolver()
            val positions = mutableListOf<String>()
            val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + readerJob),
                onPositionChanged = { positions += it })
            val turn = PageTurn(reader, CoroutineScope(coroutineContext + turnJob)).apply { mode = PageTurnMode.SlideHorizontal }
            try {
                reader.setViewport(IntSize(200, 100), TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr))
                withTimeout(5_000) {
                    while (reader.currentChapterPageCount == null) { Snapshot.sendApplyNotifications(); delay(1) }
                }
                val page = assertNotNull(reader.currentPage)
                val cfi = assertNotNull(reader.currentCfi)
                val saved = positions.toList()
                turn.startDrag()
                turn.dragBy(-0.4f)
                assertEquals(-0.4f, turn.offset)
                assertNotNull(turn.target)

                readerJob.cancelAndJoin()
                assertTrue(turnJob.isActive, "真实翻页组合和Session可以持有不同的scope")
                assertSame(page, reader.currentPage)
                assertEquals(cfi, reader.currentCfi)
                assertEquals(2, reader.currentChapterPageCount)
                assertEquals(0f, turn.offset)
                assertNull(turn.target)
                assertFalse(turn.waiting)
                assertFalse(turn.navigate(1))
                turn.dragBy(-0.2f)
                turn.endDrag(commit = true)
                assertSame(page, reader.currentPage)
                assertEquals(saved, positions, "旧交互不能提交新页或发出迟到位置事件")
            } finally { readerJob.cancelAndJoin(); turnJob.cancelAndJoin(); fonts.close() }
        } }
}
