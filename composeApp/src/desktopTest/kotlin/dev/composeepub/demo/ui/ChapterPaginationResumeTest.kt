package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.ui.ReadingLayoutMode
import dev.composeepub.demo.position.ReaderPosition
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.epub.withEpubArchiveFile
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubFont
import dev.composeepub.engine.EpubImageOptions
import dev.composeepub.engine.EpubPaginationCacheOptions
import dev.composeepub.engine.desktopEpubEngine
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okio.FileSystem
import okio.Path
import okio.SYSTEM
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ChapterPaginationResumeTest {
    private data class PageFact(
        val text: String,
        val offsets: Pair<Int, Int>,
        val cfis: Pair<String?, String?>,
        val lines: List<Pair<Rect, String?>>,
        val flowExtent: Float,
    )

    @Test
    fun `冷开从完整分页的纯文本块恢复点继续并可回填前缀`() = fixture { file, directory ->
        val engine = engine(directory)
        lateinit var saved: ReaderPosition
        var savedCount = 0
        var fullMisses = 0L
        val baseline = mutableListOf<PageFact>()
        engine.withBook(file, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            reader.pagePublications.first { !reader.currentChapterPending }
            fullMisses = reader.paragraphCacheStats.misses
            savedCount = assertNotNull(reader.currentChapterPageCount)
            for (page in 0 until savedCount) baseline += fact(assertNotNull(reader.pageAt(PageTarget(0, page))))
            reader.commit(PageTarget(0, 5))
            saved = assertNotNull(reader.currentPosition)
        }
        assertTrue(savedCount > 6)
        assertTrue(fullMisses > 0)
        val reopened = engine.withBook(file, initialPosition = saved, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            val page = reader.currentPage
            val start = reader.resumedPageStart
            val count = reader.currentChapterPageCount
            val index = reader.currentPageIndex
            val cfi = reader.currentCfi
            assertNotNull(page)
            assertNotNull(start)
            assertTrue(start in 1..5)
            assertEquals(savedCount, count)
            assertEquals(5, index)
            assertEquals(saved.cfi, cfi)
            assertTrue(reader.paragraphCacheStats.misses in 1 until fullMisses,
                "恢复应跳过前缀测量 ${reader.paragraphCacheStats} full=$fullMisses")
            assertEquals(savedCount - start, reader.replayedPageCount)
            assertNull(reader.pageAt(PageTarget(0, 0)))
            for (pageIndex in start until savedCount) {
                assertEquals(baseline[pageIndex], fact(assertNotNull(reader.pageAt(PageTarget(0, pageIndex)))))
            }
            assertTrue(reader.isCfiOnCurrentPage(saved.cfi))
            val prefixCfi = assertNotNull(baseline[0].cfis.first)
            reader.commit(PageTarget(0, start))
            assertFalse(reader.isCfiOnCurrentPage(prefixCfi), "缺失前缀的 CFI 不能吸附到后缀首屏")
            for (pageIndex in start - 1 downTo 0) {
                val target = PageTarget(0, pageIndex)
                reader.prepareTarget(target)
                withTimeout(5_000) {
                    while (reader.pageAt(target) == null) {
                        check(!reader.currentChapterFailed) { "恢复前缀排版失败" }
                        delay(1)
                    }
                }
                reader.commit(target)
            }
            assertEquals(0, reader.currentPageIndex)
            assertNull(reader.resumedPageStart)
            assertNotEquals(saved.cfi, reader.currentCfi)
            (0 until savedCount).map { fact(assertNotNull(reader.pageAt(PageTarget(0, it)))) }
        }
        assertEquals(baseline, reopened)
    }

    @Test
    fun `损坏的恢复点经校验拒绝后回退完整分页并保持页面一致`() = fixture { file, directory ->
        val engine = engine(directory)
        lateinit var saved: ReaderPosition
        lateinit var expected: List<PageFact>
        engine.withBook(file, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            reader.pagePublications.first { !reader.currentChapterPending }
            expected = List(assertNotNull(reader.currentChapterPageCount)) {
                fact(assertNotNull(reader.pageAt(PageTarget(0, it))))
            }
            reader.commit(PageTarget(0, 5))
            saved = assertNotNull(reader.currentPosition)
        }
        val cache = FileSystem.SYSTEM.list(directory / "chapter-pagination-v1").single { it.name.endsWith(".pagination") }
        val raw = FileSystem.SYSTEM.read(cache) { readByteArray() }
        val magicSize = 8
        val rowsStart = magicSize + 68
        val count = raw.copyOfRange(rowsStart - 4, rowsStart).fold(0) { value, byte -> (value shl 8) or (byte.toInt() and 255) }
        val resumesStart = rowsStart + count * 48
        val damaged = raw.copyOf()
        val total = raw.copyOfRange(resumesStart, resumesStart + 4).fold(0) { value, byte ->
            (value shl 8) or (byte.toInt() and 255)
        }
        var cursor = resumesStart + 4
        repeat(total) {
            val pathSize = raw.copyOfRange(cursor + 4, cursor + 8).fold(0) { value, byte ->
                (value shl 8) or (byte.toInt() and 255)
            }
            damaged[cursor + 11] = (damaged[cursor + 11] + 1).toByte()
            cursor += 12 + pathSize * 4
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(damaged.copyOf(damaged.size - 32))
        digest.copyInto(damaged, damaged.size - 32)
        FileSystem.SYSTEM.write(cache) { write(damaged) }

        val reopened = engine.withBook(file, initialPosition = saved, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            reader.pagePublications.first { !reader.currentChapterPending }
            assertNull(reader.resumedPageStart)
            assertEquals(0, reader.replayedPageCount)
            assertEquals(5, reader.currentPageIndex)
            assertEquals(saved.cfi, reader.currentCfi)
            assertLeaseReleased(reader)
            List(assertNotNull(reader.currentChapterPageCount)) {
                fact(assertNotNull(reader.pageAt(PageTarget(0, it))))
            }
        }
        assertEquals(expected, reopened)
        val repaired = FileSystem.SYSTEM.read(cache) { readByteArray() }
        assertTrue(repaired.size >= raw.size)
        assertTrue(total > 0)
        assertEquals(total, resumeCount(repaired))
        engine.withBook(file, initialPosition = saved, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            reader.pagePublications.first { !reader.currentChapterPending }
            assertTrue(assertNotNull(reader.resumedPageStart) in 1..5)
            assertEquals(saved.cfi, reader.currentCfi)
        }
    }

    @Test
    fun `非纯文本章节不写入恢复点且切换连续滚动时回到完整前缀`() = fixture(resumeSafe = false) { file, directory ->
        val engine = engine(directory)
        lateinit var saved: ReaderPosition
        engine.withBook(file, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            reader.pagePublications.first { !reader.currentChapterPending }
            reader.commit(PageTarget(0, 0))
            saved = assertNotNull(reader.currentPosition)
        }
        val cache = FileSystem.SYSTEM.list(directory / "chapter-pagination-v1").single { it.name.endsWith(".pagination") }
        val raw = FileSystem.SYSTEM.read(cache) { readByteArray() }
        assertEquals(0, resumeCount(raw))
        engine.withBook(file, initialPosition = saved, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            reader.pagePublications.first { !reader.currentChapterPending }
            assertNull(reader.resumedPageStart)
            assertNotNull(reader.currentPage)
        }
    }


    @Test
    fun `恢复页启动后切换连续滚动补齐完整前缀并保留原文位置`() = fixture { file, directory ->
        val engine = engine(directory)
        lateinit var saved: ReaderPosition
        engine.withBook(file, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            reader.pagePublications.first { !reader.currentChapterPending }
            reader.commit(PageTarget(0, 5))
            saved = assertNotNull(reader.currentPosition)
        }
        engine.withBook(file, initialPosition = saved, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            reader.pagePublications.first { !reader.currentChapterPending }
            assertNotNull(reader.resumedPageStart)
            reader.prepareTarget(PageTarget(0, 0))
            assertNull(reader.pageAt(PageTarget(0, 0)))
            assertNotNull(reader.currentPage)
            reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
            withTimeout(5_000) {
                while (reader.currentPage == null || reader.currentChapterPending || reader.scrollPages.isEmpty()) delay(1)
            }
            assertNull(reader.resumedPageStart)
            assertNotNull(reader.pageAt(PageTarget(0, 0)))
            assertEquals(saved.cfi, reader.readingCfi)
            assertNotNull(reader.scrollPages.firstOrNull { it.pageIndex == 0 })
            assertLeaseReleased(reader)
        }
    }


    @Test
    fun `字体依赖改变使磁盘恢复点失效并保留原文位置重排`() {
        val bodies = (1..50).joinToString("") { "<p>段落${it.toString().padStart(2, '0')}正文</p>" }
        val entries = progressBookEntries(listOf(bodies),
            "html,body,p{margin:0;padding:0} p{font-family:CacheTest;font-size:16px;line-height:20px}")
        val directory = displayBoxCacheDirectory()
        try {
            withEpubArchiveFile(entries) { file ->
                runBlocking {
                    lateinit var saved: ReaderPosition
                    val supplied = engine(directory).withFonts(listOf(EpubFont("CacheTest") { syntheticTrueTypeFont() }))
                    supplied.withBook(file, contentRevision = "resume-v2") { reader ->
                        reader.layout(180, 100)
                        reader.pagePublications.first { !reader.currentChapterPending }
                        reader.commit(PageTarget(0, 5))
                        saved = assertNotNull(reader.currentPosition)
                    }
                    val missing = engine(directory).withFonts(listOf(EpubFont("CacheTest") { null }))
                    missing.withBook(file, initialPosition = saved, contentRevision = "resume-v2") { reader ->
                        reader.layout(180, 100)
                        reader.pagePublications.first { !reader.currentChapterPending }
                        assertNull(reader.resumedPageStart)
                        assertEquals(0, reader.replayedPageCount)
                        assertTrue(reader.isCfiOnCurrentPage(saved.cfi))
                        assertEquals(saved.cfi, reader.readingCfi)
                        assertNotNull(reader.pageAt(PageTarget(0, 0)))
                        assertLeaseReleased(reader)
                    }
                }
            }
        } finally { removeDisplayBoxCache(directory) }
    }

    @Test
    fun `旧版无恢复点记录安全失效并在完整分页后重建`() = fixture { file, directory ->
        val engine = engine(directory)
        lateinit var saved: ReaderPosition
        var count = 0
        val baseline = mutableListOf<PageFact>()
        engine.withBook(file, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            reader.pagePublications.first { !reader.currentChapterPending }
            count = assertNotNull(reader.currentChapterPageCount)
            for (page in 0 until count) baseline += fact(assertNotNull(reader.pageAt(PageTarget(0, page))))
            reader.commit(PageTarget(0, 5))
            saved = assertNotNull(reader.currentPosition)
        }
        val cache = FileSystem.SYSTEM.list(directory / "chapter-pagination-v1").single { it.name.endsWith(".pagination") }
        val raw = FileSystem.SYSTEM.read(cache) { readByteArray() }
        val rowsStart = 8 + 68
        val v1Body = raw.copyOfRange(8, rowsStart + count * 48)
        writeWithDigest(cache, v1Body)

        val reopened = engine.withBook(file, initialPosition = saved, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            reader.pagePublications.first { !reader.currentChapterPending }
            assertNull(reader.resumedPageStart)
            assertEquals(0, reader.replayedPageCount)
            assertEquals(count, reader.currentChapterPageCount)
            assertEquals(5, reader.currentPageIndex)
            assertEquals(saved.cfi, reader.currentCfi)
            assertLeaseReleased(reader)
            List(count) { fact(assertNotNull(reader.pageAt(PageTarget(0, it)))) }
        }
        assertEquals(baseline, reopened)
        val upgraded = FileSystem.SYSTEM.read(cache) { readByteArray() }
        assertTrue(upgraded.size > v1Body.size)
        assertTrue(upgraded.copyOfRange(0, 8).decodeToString() == "EPUBPAG2")
        assertTrue(resumeCount(upgraded) > 0)
    }

    @Test
    fun `v2恢复点区截断时安全失效并完整重排修复`() = fixture { file, directory ->
        val engine = engine(directory)
        lateinit var saved: ReaderPosition
        lateinit var expected: List<PageFact>
        engine.withBook(file, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            reader.pagePublications.first { !reader.currentChapterPending }
            val count = assertNotNull(reader.currentChapterPageCount)
            expected = List(count) { fact(assertNotNull(reader.pageAt(PageTarget(0, it)))) }
            reader.commit(PageTarget(0, 5))
            saved = assertNotNull(reader.currentPosition)
        }
        val cache = FileSystem.SYSTEM.list(directory / "chapter-pagination-v1").single { it.name.endsWith(".pagination") }
        val raw = FileSystem.SYSTEM.read(cache) { readByteArray() }
        val rowsStart = 8 + 68
        val count = readInt(raw, rowsStart - 4)
        val body = raw.copyOf(raw.size - 32)
        val truncated = body.copyOf(rowsStart + count * 48 + 2)
        writeWithDigest(cache, truncated)

        val reopened = engine.withBook(file, initialPosition = saved, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            reader.pagePublications.first { !reader.currentChapterPending }
            assertNull(reader.resumedPageStart)
            assertEquals(0, reader.replayedPageCount)
            assertEquals(5, reader.currentPageIndex)
            assertEquals(saved.cfi, reader.currentCfi)
            assertLeaseReleased(reader)
            List(assertNotNull(reader.currentChapterPageCount)) {
                fact(assertNotNull(reader.pageAt(PageTarget(0, it))))
            }
        }
        assertEquals(expected, reopened)
        val repaired = FileSystem.SYSTEM.read(cache) { readByteArray() }
        assertTrue(repaired.size > truncated.size)
        assertTrue(repaired.copyOfRange(0, 8).decodeToString() == "EPUBPAG2")
        assertTrue(resumeCount(repaired) > 0)
    }

    @Test
    fun `向后翻页触发前缀回填前保留后缀页可读`() = fixture { file, directory ->
        val engine = engine(directory)
        lateinit var saved: ReaderPosition
        val baseline = mutableListOf<PageFact>()
        var count = 0
        engine.withBook(file, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            reader.pagePublications.first { !reader.currentChapterPending }
            count = assertNotNull(reader.currentChapterPageCount)
            for (page in 0 until count) baseline += fact(assertNotNull(reader.pageAt(PageTarget(0, page))))
            reader.commit(PageTarget(0, 5))
            saved = assertNotNull(reader.currentPosition)
        }
        engine.withBook(file, initialPosition = saved, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            val start = assertNotNull(reader.resumedPageStart)
            reader.commit(PageTarget(0, start))
            val old = assertNotNull(reader.currentPage)
            val target = PageTarget(0, start - 1)
            assertEquals(target, reader.adjacent(-1))
            reader.prepareTarget(target)
            assertSame(old, reader.currentPage)
            assertNull(reader.pageAt(target))
            assertTrue(reader.turnPage(false))
            assertEquals(start - 1, reader.currentPageIndex)
            assertNull(reader.resumedPageStart)
            assertNotNull(reader.pageAt(PageTarget(0, 0)))
            assertEquals(baseline, List(count) { fact(assertNotNull(reader.pageAt(PageTarget(0, it)))) })
            assertLeaseReleased(reader)
        }
    }

    @Test
    fun `恢复途中切换连续滚动不发布后缀页`() = fixture(paragraphs = 200) { file, directory ->
        val engine = engine(directory)
        lateinit var saved: ReaderPosition
        engine.withBook(file, contentRevision = "resume-v2") { reader ->
            reader.layout(180, 100)
            reader.pagePublications.first { !reader.currentChapterPending }
            reader.commit(PageTarget(0, 5))
            saved = assertNotNull(reader.currentPosition)
        }
        engine.withBook(file, initialPosition = saved, contentRevision = "resume-v2") { reader ->
            val laying = launch(start = CoroutineStart.UNDISPATCHED) { reader.layout(180, 100) }
            withTimeout(5_000) {
                while (reader.currentChapterPending && reader.paragraphCacheStats.misses == 0L) yield()
            }
            reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
            withTimeout(5_000) { laying.join() }
            withTimeout(5_000) {
                while (reader.currentPage == null || reader.currentChapterPending || reader.scrollPages.isEmpty()) delay(1)
            }
            assertNull(reader.resumedPageStart)
            assertNotNull(reader.pageAt(PageTarget(0, 0)))
            assertEquals(saved.cfi, reader.readingCfi)
            assertNotNull(reader.scrollPages.firstOrNull { it.pageIndex == 0 })
            assertLeaseReleased(reader)
        }
    }
    private fun fixture(resumeSafe: Boolean = true, paragraphs: Int = 50, test: suspend (Path, Path) -> Unit) {
        val bodies = listOf(
            (1..paragraphs).joinToString("") {
                if (resumeSafe) "<p>段落${it.toString().padStart(2, '0')}正文</p>"
                else "<p style='background:#f0f0f0'>段落${it.toString().padStart(2, '0')}正文</p>"
            },
        )
        val entries = progressBookEntries(bodies, "html,body,p{margin:0;padding:0} p{font-size:16px;line-height:20px}")
        val directory = displayBoxCacheDirectory()
        try {
            withEpubArchiveFile(entries) { file -> runBlocking { withTimeout(15_000) { test(file, directory) } } }
        } finally { removeDisplayBoxCache(directory) }
    }

    private fun engine(directory: Path): EpubEngine =
        desktopEpubEngine(directory / "images").withPaginationCache(EpubPaginationCacheOptions(directory))
            .withFonts(emptyList()).withImages(EpubImageOptions())

    private fun fact(page: ReaderPage): PageFact = PageFact(page.sourceText, page.firstOffset to page.endOffset,
        page.firstCfi to page.endCfi, page.lines.map { it.rect to it.firstCfi }, page.flowExtent)

    private suspend fun assertLeaseReleased(reader: ReaderSession) {
        withTimeout(5_000) {
            while (true) {
                val usage = reader.imageOwnershipUsage ?: break
                if (usage.owners[ReaderImageOwnerKind.Chapter] == 1 &&
                    usage.owners[ReaderImageOwnerKind.Preparing] == null &&
                    usage.owners[ReaderImageOwnerKind.Presenting] == null && usage.tasks == 0) break
                yield()
            }
        }
        val usage = assertNotNull(reader.imageOwnershipUsage)
        assertEquals(1, usage.owners[ReaderImageOwnerKind.Chapter] ?: 0)
        assertEquals(0, usage.owners[ReaderImageOwnerKind.Preparing] ?: 0)
        assertEquals(0, usage.owners[ReaderImageOwnerKind.Presenting] ?: 0)
        assertEquals(0, usage.tasks)
    }

    private fun resumeCount(bytes: ByteArray): Int {
        val rowsStart = 8 + 68
        return readInt(bytes, rowsStart + readInt(bytes, rowsStart - 4) * 48)
    }

    private fun readInt(bytes: ByteArray, offset: Int): Int =
        bytes.copyOfRange(offset, offset + 4).fold(0) { value, byte -> (value shl 8) or (byte.toInt() and 255) }

    private fun writeWithDigest(file: Path, body: ByteArray) {
        val digest = MessageDigest.getInstance("SHA-256").digest(body)
        FileSystem.SYSTEM.write(file) {
            write(body)
            write(digest)
        }
    }
}
