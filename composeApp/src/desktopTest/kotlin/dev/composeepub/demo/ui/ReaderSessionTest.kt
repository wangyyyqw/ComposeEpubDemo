package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderSourceMarkerKind
import dev.composeepub.demo.position.ChapterPageIndex
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import kotlinx.coroutines.CompletableDeferred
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

/** 从正式 EPUB 打开和会话入口验证位置提交、重排、预取及取消，不读取会话私有状态。 */
class ReaderSessionTest {
    @Test
    fun `零长度纯图页在连续视口变化后保留已提交图片`() = withSession(
        listOf((0..2).joinToString("") { "<img id=\"image$it\" src=\"marker0.png\"/>" }),
        "img { display: block; break-after: page; width: 24px; height: 36px; }",
    ) { reader, _, measurer ->
        reader.setViewport(IntSize(100, 50), measurer)
        awaitPage(reader)
        val pages = chapterPages(reader, 0)
        assertEquals(3, pages.size)
        assertTrue(pages.all { it.firstOffset == 0 && it.endOffset == 0 })
        reader.commit(PageTarget(0, 1))
        val anchor = assertNotNull(reader.currentPage?.images?.single()?.cfi)

        for (width in listOf(140, 80, 100)) {
            reader.prepareTarget(PageTarget(0, 2))
            reader.setViewport(IntSize(width, 60), measurer)
            assertEquals(anchor, awaitPage(reader).images.single().cfi)
        }
    }

    @Test
    fun `文本变宽再还原沿用原始 CFI 且准备和无效提交不移动位置`() = withSession(
        listOf("<p>${"甲乙丙丁".repeat(120)}</p>"),
    ) { reader, book, measurer ->
        val narrow = IntSize(72, 44)
        reader.setViewport(narrow, measurer)
        awaitPage(reader)
        val originalPages = chapterPages(reader, 0)
        assertTrue(originalPages.size > 4)
        reader.commit(PageTarget(0, 3))
        val original = assertNotNull(reader.currentPage)
        val anchor = assertNotNull(ChapterPageIndex(book.loadChapter(0), originalPages).cfiForPage(3))
        reader.prepareTarget(PageTarget(0, 4))
        reader.commit(PageTarget(0, -1))
        assertSame(original, reader.currentPage)

        reader.setViewport(IntSize(131, 44), measurer)
        val wider = awaitPage(reader)
        val widePages = chapterPages(reader, 0)
        val expected = ChapterPageIndex(book.loadChapter(0), widePages).pageForCfi(anchor)
        assertSame(wider, reader.pageAt(PageTarget(0, assertNotNull(expected))))
        assertTrue(wider.firstOffset < original.firstOffset)

        reader.setViewport(narrow, measurer)
        val restored = awaitPage(reader)
        assertEquals(original.firstOffset, restored.firstOffset)
        assertEquals(original.sourceText, restored.sourceText)
    }

    @Test
    fun `没有页首 CFI 的硬换行页经合页重排仍回到同一原文换行`() = withSession(
        listOf("<p>A\n\nB</p>"), "p { white-space: pre; }",
    ) { reader, book, measurer ->
        val narrow = IntSize(200, 24)
        reader.setViewport(narrow, measurer)
        awaitPage(reader)
        val pages = chapterPages(reader, 0)
        val blankPage = pages.indexOfFirst { page ->
            page.lines.all { it.sourceRuns.isEmpty() } && page.lines.any { line ->
                line.sourceMarkers.any { it.kind == ReaderSourceMarkerKind.HardBreak }
            }
        }
        assertTrue(blankPage >= 0)
        assertNull(pages[blankPage].firstCfi)
        val anchor = assertNotNull(ChapterPageIndex(book.loadChapter(0), pages).cfiForPage(blankPage))
        reader.commit(PageTarget(0, blankPage))

        reader.setViewport(IntSize(200, 80), measurer)
        assertEquals("A\n\nB", awaitPage(reader).sourceText)
        reader.setViewport(narrow, measurer)
        val restored = awaitPage(reader)
        val restoredPages = chapterPages(reader, 0)
        assertSame(restoredPages[blankPage], restored)
        assertEquals(anchor, ChapterPageIndex(book.loadChapter(0), restoredPages).cfiForPage(blankPage))
    }

    @Test
    fun `跨章翻页只保留当前前后章且返回淘汰章节会重新加载`() {
        val loads = AtomicIntegerArray(6)
        withSession(
            (0..5).map { "<p>章节$it</p><img src=\"marker$it.png\"/>" },
            "img { display: block; width: 8px; height: 8px; }",
            decodeImage = { bytes -> loads.incrementAndGet(bytes.single().toInt()); null },
        ) { reader, _, measurer ->
            reader.setViewport(IntSize(200, 80), measurer)
            val first = awaitPage(reader)
            awaitPage(reader, PageTarget(1, 0))
            reader.prepareTarget(PageTarget(5, 0))
            for (chapter in 1..3) {
                val target = assertNotNull(reader.adjacent(1))
                assertEquals(PageTarget(chapter, 0), target)
                reader.prepareTarget(target)
                awaitPage(reader, target)
                reader.commit(target)
                awaitPage(reader, PageTarget(chapter + 1, 0))
            }
            assertNull(reader.pageAt(PageTarget(0, 0)))
            assertNull(reader.pageAt(PageTarget(1, 0)))
            assertNotNull(reader.pageAt(PageTarget(2, 0)))
            assertNotNull(reader.pageAt(PageTarget(4, 0)))
            assertNull(reader.pageAt(PageTarget(5, 0)))
            assertEquals(0, loads[5])

            for (chapter in 2 downTo 0) {
                val target = assertNotNull(reader.adjacent(-1))
                // null 继续表示后退到上一章末页，不能改成章首页。
                assertEquals(PageTarget(chapter, null), target)
                reader.prepareTarget(target)
                awaitPage(reader, target)
                reader.commit(target)
            }
            assertTrue(first !== reader.currentPage)
            assertEquals(2, loads[0])
            assertEquals(2, loads[1])
            assertNull(reader.pageAt(PageTarget(2, 0)))
        }
    }

    @Test
    fun `重排取消中的旧解码结束后只能发布新视口结果`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val decodes = AtomicInteger()
        val positions = mutableListOf<String>()
        withSession(
            listOf("<img src=\"marker0.png\"/>"),
            "img { display: block; width: 24px; height: 36px; }",
            decodeImage = {
                if (decodes.incrementAndGet() == 1) {
                    started.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS)) { "测试未释放旧图片解码" }
                }
                null
            },
            onPositionChanged = { positions.add(it) },
        ) { reader, _, measurer ->
            try {
                reader.setViewport(IntSize(100, 50), measurer)
                withTimeout(5_000) { started.await() }
                reader.setViewport(IntSize(150, 70), measurer)
                assertNull(reader.currentPage)
                assertNull(reader.currentCfi)
                assertTrue(positions.isEmpty())
                release.countDown()
                val current = awaitPage(reader)
                assertEquals(150, current.viewportWidth)
                assertEquals(70, current.viewportHeight)
                assertEquals(2, decodes.get())
                assertEquals(listOf(reader.currentCfi), positions)
            } finally {
                release.countDown()
            }
        }
    }

    @Test
    fun `初始 CFI 恢复任意章内点且重排准备均不重复持久位置`() {
        val initial = "epubcfi(/6/6[chapter2]!/4/2/1:90)"
        val positions = mutableListOf<String>()
        withSession(
            (0..3).map { "<p>${"甲乙丙丁".repeat(120)}</p>" },
            initialCfi = initial, onPositionChanged = { positions.add(it) },
        ) { reader, book, measurer ->
            assertNull(reader.currentCfi)
            assertTrue(positions.isEmpty())
            for (width in listOf(72, 131, 72)) {
                reader.setViewport(IntSize(width, 44), measurer)
                val page = awaitPage(reader)
                assertEquals("OPS/chapter2.xhtml", page.chapterPath)
                val pages = chapterPages(reader, 2)
                val target = ChapterPageIndex(book.loadChapter(2), pages).pageForCfi(initial)
                assertSame(page, reader.pageAt(PageTarget(2, assertNotNull(target))))
                assertEquals(initial, reader.currentCfi)
                assertEquals(listOf(initial), positions)
            }
            reader.prepareTarget(PageTarget(1, 0))
            awaitPage(reader, PageTarget(1, 0))
            reader.commit(PageTarget(2, -1))
            assertEquals(listOf(initial), positions)
            reader.commit(PageTarget(2, 0))
            val expected = ChapterPageIndex(book.loadChapter(2), chapterPages(reader, 2)).cfiForPage(0)
            assertEquals(expected, reader.currentCfi)
            assertEquals(listOf(initial, expected), positions)
        }
    }

    @Test
    fun `显式恢复非相邻纯图章并保留重排原文锚点`() {
        val image = "epubcfi(/6/8[chapter3]!/4/4[image1])"
        val positions = mutableListOf<String>()
        withSession(
            listOf("<p>开篇</p>", "<p>前章</p>", "<p>邻章</p>",
                (0..2).joinToString("") { "<img id=\"image$it\" src=\"marker3.png\"/>" }),
            "img { display: block; break-after: page; width: 24px; height: 36px; }",
            onPositionChanged = { positions.add(it) },
        ) { reader, _, measurer ->
            reader.setViewport(IntSize(100, 50), measurer)
            awaitPage(reader)
            val previous = assertNotNull(reader.currentCfi)
            reader.restoreCfi(image)
            assertNull(reader.currentPage)
            assertEquals(previous, reader.currentCfi)
            for (width in listOf(100, 140, 80)) {
                reader.setViewport(IntSize(width, 50), measurer)
                val page = awaitPage(reader)
                assertEquals("OPS/chapter3.xhtml", page.chapterPath)
                assertEquals(0, page.firstOffset)
                assertEquals(0, page.endOffset)
                assertEquals("epubcfi(/6/8!/4/4[image1])", page.images.single().cfi)
                assertEquals(image, reader.currentCfi)
                assertEquals(listOf(previous, image), positions)
            }
            assertNull(reader.pageAt(PageTarget(0, 0)))
        }
    }

    @Test
    fun `初始硬换行 CFI 经合页和拆页仍定位空白来源页`() {
        val initial = "epubcfi(/6/4[chapter1]!/4/2/1:2)"
        val positions = mutableListOf<String>()
        withSession(
            listOf("<p>开篇</p>", "<p>A\n\nB</p>"), "p { white-space: pre; }",
            initialCfi = initial, onPositionChanged = { positions.add(it) },
        ) { reader, _, measurer ->
            val narrow = IntSize(200, 24)
            reader.setViewport(narrow, measurer)
            val original = awaitPage(reader)
            assertTrue(original.lines.all { it.sourceRuns.isEmpty() })
            assertTrue(original.lines.any { line -> line.sourceMarkers.any { it.kind == ReaderSourceMarkerKind.HardBreak } })
            reader.setViewport(IntSize(200, 80), measurer)
            assertEquals("A\n\nB", awaitPage(reader).sourceText)
            reader.setViewport(narrow, measurer)
            assertEquals(original.sourceText, awaitPage(reader).sourceText)
            assertEquals(initial, reader.currentCfi)
            assertEquals(listOf(initial), positions)
        }
    }

    @Test
    fun `坏正文端点回目标章首而坏包路径回书首`() {
        val positions = mutableListOf<String>()
        withSession(
            (0..2).map { "<p>章节$it</p>" },
            initialCfi = "epubcfi(/6/6[chapter2]!/4/2/1:99999)",
            onPositionChanged = { positions.add(it) },
        ) { reader, book, measurer ->
            reader.setViewport(IntSize(200, 80), measurer)
            assertEquals("OPS/chapter2.xhtml", awaitPage(reader).chapterPath)
            val third = ChapterPageIndex(book.loadChapter(2), chapterPages(reader, 2)).cfiForPage(0)
            assertEquals(third, reader.currentCfi)
            reader.restoreCfi("epubcfi(/6/6[chapter2]!bad-endpoint)")
            assertEquals("OPS/chapter2.xhtml", awaitPage(reader).chapterPath)
            assertEquals(third, reader.currentCfi)
            for (invalid in listOf("epubcfi(/6/6[other]!/4/2/1:0)", "不是 CFI")) {
                reader.restoreCfi(invalid)
                assertEquals("OPS/chapter0.xhtml", awaitPage(reader).chapterPath)
                assertEquals(ChapterPageIndex(book.loadChapter(0), chapterPages(reader, 0)).cfiForPage(0), reader.currentCfi)
            }
            assertEquals(4, positions.size)
            assertEquals(listOf(third, third), positions.take(2))
        }
    }

    @Test
    fun `恢复取消旧章及目标失败均不发布错误持久位置`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val positions = mutableListOf<String>()
        val decodes = AtomicInteger()
        val target = "epubcfi(/6/8[chapter3]!/4/2/1:1)"
        withSession(
            (0..4).map { "<p>章节$it</p><img src=\"marker$it.png\"/>" },
            decodeImage = { bytes ->
                if (bytes.single().toInt() == 0 && decodes.incrementAndGet() == 1) {
                    started.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS)) { "测试未释放旧章节解码" }
                }
                check(bytes.single().toInt() != 4) { "模拟目标章节图片解码失败" }
                null
            },
            onPositionChanged = { positions.add(it) },
        ) { reader, _, measurer ->
            try {
                reader.setViewport(IntSize(200, 80), measurer)
                withTimeout(5_000) { started.await() }
                reader.restoreCfi(target)
                assertNull(reader.currentCfi)
                assertTrue(positions.isEmpty())
                release.countDown()
                assertEquals("OPS/chapter3.xhtml", awaitPage(reader).chapterPath)
                assertEquals(target, reader.currentCfi)
                assertEquals(listOf(target), positions)
                reader.restoreCfi("epubcfi(/6/10[chapter4]!/4/2/1:0)")
                withTimeout(5_000) { while (!reader.currentChapterFailed) delay(1) }
                assertNull(reader.currentPage)
                assertEquals(target, reader.currentCfi)
                assertEquals(listOf(target), positions)
            } finally {
                release.countDown()
            }
        }
    }

    private fun withSession(
        bodies: List<String>,
        css: String = "",
        decodeImage: (ByteArray) -> ImageBitmap? = { null },
        initialCfi: String? = null,
        onPositionChanged: (String) -> Unit = {},
        test: suspend (ReaderSession, EpubBook, TextMeasurer) -> Unit,
    ) = withEpubBook(bookEntries(bodies, css)) { book ->
        runBlocking {
            val job = Job(coroutineContext[Job])
            val fonts = BookFonts { null }
            val resolver = createFontFamilyResolver()
            val reader = ReaderSession(book, decodeImage, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job),
                initialCfi, onPositionChanged)
            try {
                test(reader, book, TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr))
            } finally {
                // 与正式关书顺序相同：先等分页任务结束，再释放共享字体和 EPUB。
                job.cancelAndJoin()
                fonts.close()
            }
        }
    }

    private suspend fun awaitPage(reader: ReaderSession, target: PageTarget? = null): ReaderPage {
        fun page() = if (target == null) reader.currentPage else reader.pageAt(target)
        withTimeout(5_000) {
            while (page() == null) {
                assertFalse(if (target == null) reader.currentChapterFailed else reader.failed(target), "章节分页失败")
                delay(1)
            }
        }
        return assertNotNull(page())
    }

    private fun chapterPages(reader: ReaderSession, chapter: Int): List<ReaderPage> = buildList {
        var pageIndex = 0
        while (true) add(reader.pageAt(PageTarget(chapter, pageIndex++)) ?: break)
    }

    private fun bookEntries(bodies: List<String>, css: String): Map<String, ByteArray> = buildMap {
        put("mimetype", "application/epub+zip".encodeToByteArray())
        put("META-INF/container.xml", """
            <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
                <rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>
        """.trimIndent().encodeToByteArray())
        val manifest = bodies.indices.joinToString("") {
            "<item id=\"chapter$it\" href=\"chapter$it.xhtml\" media-type=\"application/xhtml+xml\"/>"
        }
        val spine = bodies.indices.joinToString("") { "<itemref idref=\"chapter$it\"/>" }
        put("OPS/book.opf", """
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>会话测试</dc:title></metadata>
                <manifest>$manifest</manifest><spine>$spine</spine>
            </package>
        """.trimIndent().encodeToByteArray())
        for ((index, body) in bodies.withIndex()) {
            put("OPS/chapter$index.xhtml", (
                "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><style>" +
                    "html, body, p { margin: 0; padding: 0; } p { font-size: 16px; line-height: 20px; } $css" +
                    "</style></head><body>$body</body></html>"
                ).encodeToByteArray())
            put("OPS/marker$index.png", byteArrayOf(index.toByte()))
        }
    }
}
