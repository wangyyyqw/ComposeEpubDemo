package dev.composeepub.demo.ui

import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.layout.ScrollChapterLayout
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 可见纸面位置与页内逻辑导航锚点通过正式会话分别对账。 */
class ReaderCfiGetterContractTest {
    @Test
    fun `同页内点导航只改变逻辑锚点且重排后可见CFI仍来自实际页首`() = withScrollSession(
        listOf("<p>${"页内位置与可见行。".repeat(50)}</p>"),
    ) { reader, book, measurer, positions ->
        reader.setViewport(IntSize(200, 100), measurer)
        awaitCfiGetter { reader.currentPage != null && !reader.currentChapterPending }
        val page = assertNotNull(reader.currentPage)
        val chapter = book.loadChapter(0)
        val visible = assertNotNull(ChapterPageIndex(chapter, listOf(page)).cfiForPage(0))
        val run = page.lines.first().sourceRuns.first { it.domEnd - it.domStart > 2 }
        val target = assertNotNull(ChapterCfiIndex(chapter).pointAt(run.domPath, run.domStart + 2))
        assertNotEquals(visible, target)

        reader.navigate(ReaderNavigationTarget.Cfi(target))
        awaitCfiGetter { reader.navigationState == ReaderNavigationState.Idle }

        assertSame(page, reader.currentPage)
        assertEquals(visible, reader.currentCfi)
        assertEquals(visible, reader.visibleCfi)
        assertEquals(target, reader.readingCfi)
        assertEquals(target, reader.currentPosition?.cfi)
        assertEquals(target, positions.last(), "原有保存回调继续携带已确认逻辑锚点")

        reader.setViewport(IntSize(120, 100), measurer)
        awaitCfiGetter { reader.currentPage != null }
        val reflowed = assertNotNull(reader.currentPage)
        assertEquals(ChapterPageIndex(chapter, listOf(reflowed)).cfiForPage(0), reader.currentCfi)
        assertEquals(target, reader.readingCfi)
        assertEquals(target, positions.last())
    }

    @Test
    fun `恢复被钳制到邻章时可见CFI采用真实视口而逻辑锚与保存快照不变`() = withScrollSession(
        List(3) { "<p>${"跨章钳制位置。".repeat(80)}</p>" },
    ) { reader, book, measurer, positions ->
        reader.setViewport(IntSize(160, 100), measurer)
        awaitCfiGetter { reader.currentPage != null && !reader.currentChapterPending }
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        val target = assertNotNull(ChapterCfiIndex(book.loadChapter(1)).pointAt(listOf(1, 0, 0), 150))
        reader.navigate(ReaderNavigationTarget.Cfi(target))
        awaitCfiGetter { reader.navigationState == ReaderNavigationState.Idle && reader.scrollRestorePosition != null }
        val expected = assertNotNull(reader.scrollRestorePosition)
        val source = reader.scrollPages.filter { it.chapterIndex == 0 }
        val first = source.first()
        val actual = ReaderScrollViewport(0, first.pageIndex, first.segment.extent / 2f, reader.navigationVersion)
        val visible = assertNotNull(ChapterScrollIndex(book.loadChapter(0),
            ScrollChapterLayout.fromPages(0, source.map { it.segment.content })).cfiAt(actual.pageIndex, actual.offset))
        val saved = reader.currentPosition
        val notifications = positions.toList()

        assertTrue(reader.acknowledgeScrollRestore(actual, expected))

        assertEquals(1, reader.currentChapterIndex, "恢复对账不改写逻辑导航所属章")
        assertNull(reader.scrollRestorePosition)
        assertEquals(visible, reader.currentCfi, "可见视口属于邻章，不能读取逻辑导航章的同号页面")
        assertEquals(visible, reader.visibleCfi)
        assertNotEquals(target, reader.currentCfi)
        assertEquals(target, reader.readingCfi)
        assertEquals(saved, reader.currentPosition)
        reader.flushScrollPosition()
        assertEquals(notifications, positions)
    }
}

private suspend fun awaitCfiGetter(condition: () -> Boolean) {
    withTimeout(5_000) { while (!condition()) delay(1) }
}
