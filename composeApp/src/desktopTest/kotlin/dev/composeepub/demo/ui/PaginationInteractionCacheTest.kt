package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.epub.withEpubArchiveFile
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.position.ReaderPageHit
import dev.composeepub.demo.position.ReaderPosition
import dev.composeepub.demo.position.boundsForDocumentRange
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubPaginationCacheOptions
import dev.composeepub.engine.desktopEpubEngine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path

class PaginationInteractionCacheTest {
    @Test
    fun 跨页变换链接在冷排回放与索引重建后保持原文和交互几何() = withEpubArchiveFile(book()) { file ->
        val directory = displayBoxCacheDirectory()
        try {
            runBlocking {
                withTimeout(15_000) {
                    val engine = desktopEpubEngine(directory / "images").withFonts(emptyList())
                        .withPaginationCache(EpubPaginationCacheOptions(directory))
                    val cold = engine.sample(file, null)
                    assertEquals(0, cold.replayed)
                    val reopened = engine.sample(file, cold.position)
                    assertTrue(reopened.replayed > 1)
                    assertEquals(cold.copy(replayed = reopened.replayed), reopened)
                    val record = FileSystem.SYSTEM.list(directory / "chapter-pagination-v1").single()
                    FileSystem.SYSTEM.write(record) { writeUtf8("截断索引") }
                    assertEquals(cold, engine.sample(file, cold.position))
                    assertEquals(reopened, engine.sample(file, cold.position))
                }
            }
        } finally {
            removeDisplayBoxCache(directory)
        }
    }

    private suspend fun EpubEngine.sample(file: Path, resume: ReaderPosition?): Sample =
        withBook(file, initialPosition = resume, contentRevision = "交互样章") { reader ->
            reader.layout(180, 120)
            reader.pagePublications.first { !reader.currentChapterPending }
            if (resume != null) assertEquals(resume.cfi, reader.readingCfi)
            val pages = List(assertNotNull(reader.currentChapterPageCount)) { index ->
                fact(assertNotNull(reader.pageAt(PageTarget(0, index))))
            }
            assertTrue(pages.size > 3)
            val search = reader.searchChapter(0, "word24").single()
            val cfi = assertNotNull(reader.resolveSearchHit(search))
            reader.navigate(ReaderNavigationTarget.Cfi(cfi))
            reader.awaitPage()
            reader.highlightSearchHit(search, cfi)
            val highlight = reader.searchHighlightRects
            val hit = assertNotNull(reader.hitTestCurrentPage(highlight.first().center))
            assertEquals(cfi, hit.cfi)
            assertEquals("target", reader.documentTargetFromHit(hit)?.fragment)
            assertTrue(assertNotNull(reader.currentPageIndex) > 0)
            assertNull(reader.hitTestCurrentPage(Offset(1f, hit.rect.center.y)))
            val position = assertNotNull(reader.currentPosition)
            val replayed = reader.replayedPageCount
            reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
            val scrollPage = awaitScrollPage(reader)
            val range = assertNotNull(search.sources).first()
            val bounds = scrollPage.segment.content.boundsForDocumentRange(range)
            val scrollHit = assertNotNull(reader.hitTestScrollPage(0, scrollPage.pageIndex, bounds.first().center))
            assertEquals(hit.point, scrollHit.point)
            assertEquals("target", reader.documentTargetFromHit(scrollHit)?.fragment)
            Sample(position, replayed, pages, highlight, hit)
        }

    private suspend fun awaitScrollPage(reader: ReaderSession): ReaderScrollPage {
        while (true) {
            reader.scrollPages.firstOrNull { it.chapterIndex == 0 && it.pageIndex == reader.currentPageIndex }?.let { return it }
            delay(1)
        }
    }

    private fun fact(page: ReaderPage) = PageFact(
        page.sourceText, page.firstOffset until page.endOffset, page.firstCfi to page.endCfi,
        page.lines.map { Triple(it.rect, it.baseline, it.firstCfi) },
        page.textSlices.map { Triple(it.origin, it.top, it.bottom) },
    )

    private fun book(): Map<String, ByteArray> {
        val words = (0..89).joinToString(" ") { "word${it.toString().padStart(2, '0')}" }
        val body = "<p class='link'><a href='#target'>$words</a></p><p id='target'>目标正文</p>"
        val css = "html,body,p{margin:0;padding:0;font:16px/20px monospace}" +
            ".link{transform:translateX(6px);clip-path:inset(0 0 0 8px)}" +
            "a{background:#ffffa0;border-bottom:1px solid blue;text-decoration:underline}"
        return progressBookEntries(listOf(body), css)
    }

    private data class PageFact(
        val text: String,
        val offsets: IntRange,
        val cfis: Pair<String?, String?>,
        val lines: List<Triple<Rect, Float, String?>>,
        val bands: List<Triple<Offset, Float, Float>>,
    )

    private data class Sample(
        val position: ReaderPosition,
        val replayed: Int,
        val pages: List<PageFact>,
        val highlight: List<Rect>,
        val hit: ReaderPageHit,
    )
}
