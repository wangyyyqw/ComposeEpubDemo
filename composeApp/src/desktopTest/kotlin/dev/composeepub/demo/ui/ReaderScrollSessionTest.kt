package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubLink
import dev.composeepub.demo.epub.EpubLinkKind
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ReaderPageHit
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
import kotlin.test.assertTrue

class ReaderScrollSessionTest {
    @Test
    fun `恢复对账拒绝旧目标和旧代次且只更新视口不改CFI`() = withScrollSession(
        listOf("<p id='body'>${"末页恢复与继续滚动。".repeat(120)}</p>"),
    ) { reader, book, measurer, positions ->
        reader.setViewport(IntSize(150, 90), measurer)
        awaitScrollPage { reader.currentPage != null && !reader.currentChapterPending }
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)

        val target = assertNotNull(ChapterCfiIndex(book.loadChapter(0)).pointAt(listOf(1, 0, 0), 900))
        reader.navigate(ReaderNavigationTarget.Cfi(target))
        awaitScrollPage { reader.navigationState == ReaderNavigationState.Idle && reader.scrollRestorePosition != null }
        val expected = assertNotNull(reader.scrollRestorePosition)
        assertEquals(target, reader.readingCfi)
        val previous = reader.scrollPages.last { it.chapterIndex == 0 && it.pageIndex < expected.pageIndex }
        val actual = ReaderScrollViewport(0, previous.pageIndex, previous.segment.extent / 2f, expected.navigationVersion)

        assertFalse(reader.acknowledgeScrollRestore(actual, expected.copy()), "相同坐标的旧目标不能冒充当前请求")
        assertFalse(reader.acknowledgeScrollRestore(actual.copy(navigationVersion = expected.navigationVersion - 1), expected))
        reader.navigate(ReaderNavigationTarget.Cfi(target))
        val latest = assertNotNull(reader.scrollRestorePosition)
        assertFalse(reader.acknowledgeScrollRestore(actual, expected), "旧导航代次不能清除新恢复目标")
        val notifications = positions.size
        assertTrue(reader.acknowledgeScrollRestore(actual.copy(navigationVersion = latest.navigationVersion), latest))
        assertNull(reader.scrollRestorePosition)
        assertEquals(target, reader.readingCfi, "程序恢复的钳制结果不能改写原文锚点")
        reader.flushScrollPosition()
        assertEquals(notifications, positions.size)

        val last = reader.scrollPages.last { it.chapterIndex == 0 }
        reader.stageScrollPosition(0, last.pageIndex, 0f, reader.navigationVersion)
        assertTrue(reader.currentCfi != target)
        reader.flushScrollPosition()
        assertEquals(reader.currentCfi, positions.last())
    }

    @Test
    fun `滚动暂存立即更新CFI进度且合并为一次持久通知`() = withScrollSession(
        listOf("<p>${"滚动会话验证正文。".repeat(80)}</p>"),
    ) { reader, book, measurer, positions ->
        reader.setViewport(IntSize(150, 90), measurer)
        awaitScrollPage { reader.currentPage != null }
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        val initialCfi = assertNotNull(reader.currentCfi)
        val initialPercent = assertNotNull(reader.readingPercent)
        val startCalls = positions.size
        val page = reader.scrollPages.first()
        val offset = (page.segment.extent / 2f).coerceAtLeast(1f)

        repeat(3) { reader.stageScrollPosition(page.chapterIndex, page.pageIndex, offset, reader.navigationVersion) }

        assertNotNull(reader.currentCfi)
        assertTrue(reader.currentCfi != initialCfi)
        assertNotNull(reader.readingPercent)
        assertTrue(reader.readingPercent != initialPercent)
        assertTrue(reader.isCfiVisibleInScroll(
            assertNotNull(reader.currentCfi), page.chapterIndex, page.pageIndex, offset, 90f,
        ), "部分露出的首行也应计为视口可见")
        val outsideViewport = assertNotNull(ChapterCfiIndex(book.loadChapter(0)).pointAt(listOf(1, 0, 0), 700))
        assertFalse(reader.isCfiVisibleInScroll(outsideViewport, page.chapterIndex, page.pageIndex, offset, 20f))
        assertEquals(startCalls, positions.size, "stage 不得逐帧通知宿主持久化")
        reader.flushScrollPosition()
        assertEquals(startCalls + 1, positions.size)
        assertEquals(reader.currentCfi, positions.last())
        reader.flushScrollPosition()
        assertEquals(startCalls + 1, positions.size)
    }

    @Test
    fun `CFI导航视口重排及布局来回均从稳定原文位置恢复`() = withScrollSession(
        List(4) { index -> "<p id='body$index'>${"章节$index 正文。".repeat(70)}</p>" },
    ) { reader, book, measurer, _ ->
        reader.setViewport(IntSize(170, 100), measurer)
        awaitScrollPage { reader.currentPage != null }
        val target = assertNotNull(ChapterCfiIndex(book.loadChapter(2)).pointAt(listOf(1, 0, 0), 34))
        reader.navigate(ReaderNavigationTarget.Cfi(target))
        awaitScrollPage { reader.navigationState == ReaderNavigationState.Idle && reader.currentChapterIndex == 2 }
        assertEquals(target, reader.readingCfi)

        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        assertEquals(2, reader.scrollRestorePosition?.chapterIndex)
        val firstRestore = assertNotNull(reader.scrollRestorePosition)
        assertTrue(reader.isCfiVisibleInScroll(target, firstRestore.chapterIndex, firstRestore.pageIndex,
            firstRestore.offset, 500f))

        reader.setViewport(IntSize(125, 100), measurer)
        awaitScrollPage { reader.currentPage != null && reader.scrollRestorePosition != null }
        assertEquals(target, reader.readingCfi)
        val afterReflow = assertNotNull(reader.scrollRestorePosition)
        assertEquals(2, afterReflow.chapterIndex)
        assertTrue(reader.isCfiVisibleInScroll(target, afterReflow.chapterIndex, afterReflow.pageIndex,
            afterReflow.offset, 500f))

        reader.setReadingLayoutMode(ReadingLayoutMode.Paged)
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        val roundTrip = assertNotNull(reader.scrollRestorePosition)
        assertEquals(2, roundTrip.chapterIndex)
        assertEquals(target, reader.readingCfi)
    }

    @Test
    fun `滚动跨章维持三章窗口并拒绝旧导航代次`() = withScrollSession(
        List(6) { index -> "<p>${"第${index}章 连续滚动。".repeat(50)}</p>" },
    ) { reader, _, measurer, _ ->
        reader.setViewport(IntSize(170, 100), measurer)
        awaitScrollPage { reader.currentPage != null }
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        val oldVersion = reader.navigationVersion
        reader.prepareScrollChapter(1)
        awaitScrollPage { reader.pageAt(PageTarget(1, 0)) != null }
        val next = reader.scrollPages.first { it.chapterIndex == 1 }
        reader.stageScrollPosition(1, next.pageIndex, 0f, reader.navigationVersion)
        assertEquals(1, reader.currentChapterIndex)

        reader.prepareScrollChapter(2)
        awaitScrollPage { reader.pageAt(PageTarget(2, 0)) != null }
        val chapterTwo = reader.scrollPages.first { it.chapterIndex == 2 }
        reader.stageScrollPosition(2, chapterTwo.pageIndex, 0f, reader.navigationVersion)
        assertEquals(2, reader.currentChapterIndex)
        assertTrue(reader.scrollPages.isNotEmpty())
        assertTrue(reader.scrollPages.all { it.chapterIndex in 1..3 })
        assertNull(reader.pageAt(PageTarget(0, 0)))

        val stable = reader.readingCfi
        reader.navigate(ReaderNavigationTarget.Chapter(5))
        reader.stageScrollPosition(2, chapterTwo.pageIndex, 0f, reader.navigationVersion)
        assertEquals(stable, reader.readingCfi, "导航加载中不可提交旧列表位置")
        reader.cancelNavigation()
        reader.setReadingLayoutMode(ReadingLayoutMode.Paged)
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        reader.stageScrollPosition(1, next.pageIndex, 0f, oldVersion)
        assertEquals(stable, reader.readingCfi)
        assertFalse(reader.scrollPages.any { it.chapterIndex == 0 })
    }

    @Test
    fun `滚动纸面租约超出剩余章节额度且归还后恢复`() =
        withDisplayBoxBook(DisplayBoxBookSpec("<p>${"连续滚动预算。".repeat(2000)}</p>")) { book ->
            val directory = displayBoxCacheDirectory()
            val images = ReaderImageResources(directory, ::decodeDisplayBoxOriginal)
            try {
                withDisplayBoxSession(book, images) { reader, measurer ->
                    reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
                    reader.setViewport(IntSize(640, 520), measurer, devicePixelRatio = 3.5f)
                    awaitScrollPage { reader.currentChapterPageCount != null }
                    val pages = reader.scrollPages.take(6).map { it.segment.content }
                    assertEquals(6, pages.size)
                    assertFalse(reader.scrollLayerOverBudget())
                    fun retain(from: Int, until: Int) = assertNotNull(reader.retainPresentedPages(pages.subList(from, until)))
                    val first = retain(0, 3)
                    try {
                        assertFalse(reader.scrollLayerOverBudget())
                        val next = retain(3, 6)
                        try {
                            assertTrue(reader.scrollLayerOverBudget())
                            reader.setReadingLayoutMode(ReadingLayoutMode.Paged)
                            assertFalse(reader.scrollLayerOverBudget())
                            reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
                            assertTrue(reader.scrollLayerOverBudget())
                        } finally { next.close() }
                        assertFalse(reader.scrollLayerOverBudget())
                    } finally { first.close() }
                    assertFalse(reader.scrollLayerOverBudget())
                }
            } finally { images.close(); removeDisplayBoxCache(directory) }
        }

    @Test
    fun `滚动宿主报告当前章时保留预算外的显式邻章`() = withScrollSession(
        List(2) { index -> "<p>${"第${index}章连续滚动。".repeat(60)}</p>" },
        cacheBudget = ChapterCacheBudget(0),
    ) { reader, _, measurer, _ ->
        reader.setViewport(IntSize(170, 100), measurer)
        awaitScrollPage { reader.currentChapterPageCount != null }
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        reader.prepareScrollChapter(1)
        awaitScrollPage { reader.pageAt(PageTarget(1, 0)) != null }
        assertTrue(reader.cacheUsage.overBudget)
        reader.commit(PageTarget(0, null))
        reader.prepareScrollChapter(0)
        val next = reader.scrollPages.first { it.chapterIndex == 1 }
        reader.stageScrollPosition(1, next.pageIndex, 0f, reader.navigationVersion)
        assertEquals(1, reader.currentChapterIndex)
        assertNull(reader.pageAt(PageTarget(0, 0)))
    }

    @Test
    fun `邻章切片链接解析使用显式章节上下文`() = withScrollSession(
        listOf(
            "<p>第一章普通正文。</p>",
            "<p><a href='chapter2.xhtml#target'>跨章链接</a></p><p id='target'>第二章目标。</p>",
            "<p id='target'>第三章目标。</p>",
        ),
    ) { reader, _, measurer, _ ->
        reader.setViewport(IntSize(170, 100), measurer)
        awaitScrollPage { reader.currentPage != null }
        reader.prepareScrollChapter(1)
        awaitScrollPage { reader.pageAt(PageTarget(1, 0)) != null }

        val page = reader.scrollPages.first { it.chapterIndex == 1 }
        val line = page.segment.content.lines.first()
        val hit = assertNotNull(reader.hitTestScrollPage(1, page.pageIndex, line.rect.center))

        assertEquals(2, reader.documentTargetFromHit(hit, 1)?.chapterIndex)
        assertNull(reader.documentTargetFromHit(hit, 0))
        assertFalse(reader.isFootnoteHit(hit, 1))
        assertFalse(reader.isFootnoteHit(hit, 0))
    }

    @Test
    fun `连续滚动中的邻章脚注请求不依赖当前页身份`() = withScrollSession(
        listOf(
            "<p>${"第一章可滚正文。".repeat(25)}</p>",
            "<p>正文 <a epub:type='noteref' href='#fn'>[1]</a></p><aside id='fn' epub:type='footnote'><p>邻章脚注正文。</p></aside>",
        ),
    ) { reader, book, measurer, _ ->
        reader.setViewport(IntSize(180, 100), measurer)
        awaitScrollPage { reader.currentPage != null }
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        reader.prepareScrollChapter(1)
        awaitScrollPage { reader.pageAt(PageTarget(1, 0)) != null }

        val chapter = book.loadChapter(1)
        val link = chapter.links.single { it.kind == EpubLinkKind.Footnote }
        val segment = reader.scrollPages.first { it.chapterIndex == 1 }
        val hit = scrollHit(reader, segment.chapterIndex, segment.pageIndex, segment.segment.content, link)
        assertTrue(reader.isFootnoteHit(hit, 1))
        val page = assertNotNull(reader.pageAt(PageTarget(1, segment.pageIndex)))
        val resolved = assertNotNull(reader.resolveFootnoteFromHit(hit, page, 1, reader.navigationVersion))
        assertEquals("邻章脚注正文。", resolved.footnote?.text)
    }

    @Test
    fun `视口跨章时邻章书签仍按实际行几何显示`() = withScrollSession(
        listOf(
            "<p>${"第一章跨章滚动。".repeat(30)}</p>",
            "<p id='next'>第二章可见首行。</p>",
        ),
    ) { reader, book, measurer, _ ->
        reader.setViewport(IntSize(180, 100), measurer)
        awaitScrollPage { reader.currentPage != null }
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        reader.prepareScrollChapter(1)
        awaitScrollPage { reader.pageAt(PageTarget(1, 0)) != null }

        val last = reader.scrollPages.last { it.chapterIndex == 0 }
        val offset = (last.segment.extent - 30f).coerceAtLeast(0f)
        reader.stageScrollPosition(0, last.pageIndex, offset, reader.navigationVersion)
        val nextCfi = assertNotNull(ChapterCfiIndex(book.loadChapter(1)).pointAt(listOf(1, 0, 0), 0))

        assertEquals(0, reader.currentChapterIndex)
        assertTrue(reader.isCfiOnCurrentPage(nextCfi))
    }
}

private fun scrollHit(
    reader: ReaderSession,
    chapterIndex: Int,
    pageIndex: Int,
    content: ReaderPage,
    link: EpubLink,
): ReaderPageHit {
    for (line in content.lines) for (run in line.sourceRuns) {
        if (run.domPath.size < link.sourcePath.size || run.domPath.take(link.sourcePath.size) != link.sourcePath) continue
        for (offset in run.layoutStart until run.layoutEnd) {
            val bounds = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)
            if (bounds.isEmpty) continue
            val hit = reader.hitTestScrollPage(chapterIndex, pageIndex, bounds.center) ?: continue
            if (hit.point.sourcePath.take(link.sourcePath.size) == link.sourcePath) return hit
        }
    }
    error("邻章脚注链接没有出现在滚动切片中")
}

internal fun withScrollSession(
    bodies: List<String>,
    missingFirst: Boolean = false,
    cacheBudget: ChapterCacheBudget = ChapterCacheBudget(),
    test: suspend (ReaderSession, EpubBook, TextMeasurer, MutableList<String>) -> Unit,
) = withScrollSession(progressBookEntries(bodies, "p { margin:0; padding:0; text-align:left; }").let {
    if (missingFirst) it - "OPS/chapter0.xhtml" else it
}, cacheBudget, test = test)

internal fun withScrollSession(
    entries: Map<String, ByteArray>,
    cacheBudget: ChapterCacheBudget,
    decodeImage: (ByteArray) -> ImageBitmap? = { null },
    imageResources: ReaderImageResources? = null,
    test: suspend (ReaderSession, EpubBook, TextMeasurer, MutableList<String>) -> Unit,
) = withEpubBook(entries) { book ->
    runBlocking {
        val job = Job(coroutineContext[Job])
        val fonts = BookFonts { null }
        val resolver = createFontFamilyResolver()
        val positions = mutableListOf<String>()
        val reader = ReaderSession(book, decodeImage, fonts, lazyOf(resolver),
            CoroutineScope(coroutineContext + job), onPositionChanged = { positions += it }, cacheBudget = cacheBudget,
            imageResources = imageResources)
        try {
            test(reader, book, TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr), positions)
        } finally {
            job.cancelAndJoin()
            fonts.close()
        }
    }
}

private suspend fun awaitScrollPage(condition: () -> Boolean) {
    withTimeout(5_000) { while (!condition()) delay(1) }
}
