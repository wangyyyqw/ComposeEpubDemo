package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ChapterLayoutContract
import dev.composeepub.demo.layout.ParagraphLayoutCache
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapterCooperatively
import dev.composeepub.demo.layout.paginateChapterWithImageMetadata
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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

class ReaderPhaseTwoSchedulingTest {
    @Test
    fun `首批绑定阻塞且一槽已满时显式目标只在合并尾批到达后提交`() {
        val body = (1..32).joinToString("") { page ->
            val style = when (page) {
                4 -> "font-family:BoldGate;font-weight:bold"
                24 -> "font-family:Gate;font-style:italic"
                else -> ""
            }
            val image = if (page == 1) "<img src='picture.png' style='width:30px;height:20px'/>" else ""
            "<p id='p$page' style='break-before:page;$style'>第${page}页$image</p>"
        }
        val css = baseCss() + gateFontCss() + "@font-face{font-family:BoldGate;src:url(bold.ttf);font-weight:bold}"
        val entries = schedulingEntries(listOf(body), css).toMutableMap().apply {
            put("OPS/bold.ttf", syntheticTrueTypeFont())
            put("OPS/picture.png", displayBoxPng())
            put("OPS/book.opf", getValue("OPS/book.opf").decodeToString().replace("</manifest>",
                "<item id='bold' href='bold.ttf' media-type='font/ttf'/>" +
                    "<item id='pic' href='picture.png' media-type='image/png'/></manifest>").encodeToByteArray())
        }
        withEpubBook(entries) { book -> runBlocking {
            val imageStarted = CountDownLatch(1)
            val imageRelease = CountDownLatch(1)
            val font = FontGate()
            val fourthPagePassed = AtomicBoolean()
            val fonts = BookFonts { request ->
                if (request.weight == FontWeight.Bold) {
                    check(imageStarted.await(5, TimeUnit.SECONDS))
                    fourthPagePassed.set(true)
                }
                if (request.style == FontStyle.Italic) font.await()
                LoadedBookFont(Font("serif", request.weight, request.style)) {}
            }
            val directory = displayBoxCacheDirectory()
            val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal, sampleImage = { bytes, width ->
                imageStarted.countDown()
                check(imageRelease.await(10, TimeUnit.SECONDS))
                sampleDisplayBoxBitmap(bytes, width)
            })
            val resolver = createFontFamilyResolver()
            val job = Job(coroutineContext[Job])
            val positions = mutableListOf<String>()
            val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job),
                imageResources = resources, onPositionChanged = positions::add)
            try {
                val chapter = book.loadChapter(0)
                val target = assertNotNull(ChapterCfiIndex(chapter).pointAt(chapter.resolveFragment("p19") + 0, 0))
                reader.setViewport(IntSize(200, 120), TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr))
                // 第4页在首批绑定图片后才放行。到第24页时，至少一次八页批次发送已占据唯一空槽。
                withTimeout(5_000) { font.started.await() }
                assertTrue(fourthPagePassed.get(), "生产者须在首批被取走后经过第4页")
                assertNull(reader.pageAt(PageTarget(0, 0)))
                reader.navigate(ReaderNavigationTarget.Cfi(target))
                imageRelease.countDown()
                // 生产者仍停在第24页，第二页只能来自已经排队的批次。
                awaitScheduling { reader.pageAt(PageTarget(0, 1)) != null }
                assertNull(reader.pageAt(PageTarget(0, 18)))
                assertTrue(reader.navigationState is ReaderNavigationState.Loading)
                assertTrue(positions.isEmpty())
                font.release.countDown()
                val pages = awaitDisplayBoxChapter(reader)
                assertEquals((1..32).map { "第${it}页" }, pages.map { Regex("第[0-9]+页").find(it.sourceText)?.value })
                assertSame(pages[18], reader.currentPage)
                assertEquals(ReaderNavigationState.Idle, reader.navigationState)
                assertEquals(listOf(target), positions)
            } finally {
                imageRelease.countDown()
                font.release.countDown()
                job.cancelAndJoin()
                fonts.close()
                resources.close()
                resources.awaitClosed()
                removeDisplayBoxCache(directory)
            }
        } }
    }

    @Test
    fun `长章在多个稳定页边界让出并恢复后页界原文CFI及测量次数不变`() {
        val body = (1..64).joinToString("") {
            "<p style='break-after:page'>稳定页第${it}页 ${"文字".repeat(8)}</p>"
        }
        assertStablePageResumes(body, cachedParagraphs = 64, expectedPages = 64)
    }

    @Test
    fun `长单段在整章封页前多次让出并恢复且页界行框和原文锚点不变`() {
        // 保持在段落缓存的 4096 字符上限内，确保测量次数可观测。
        val text = (1..300).joinToString("") { "第${it}句河边有人走过。" }
        assertStablePageResumes("<p>$text</p>", cachedParagraphs = 1)
        // 同时验证超出缓存上限的原生长段不会退回整段结束后才让出。
        assertStablePageResumes("<p>$text$text</p>", cachedParagraphs = 0)
    }

    @Test
    fun `长画廊在局部块间让出但只对外发布完整画廊页`() {
        val body = "<div class='duokan-image-gallery'><div class='duokan-image-gallery-cell'>" +
            (1..48).joinToString("") { "<p id='p$it' style='break-before:page'>帧内第${it}段</p>" } + "</div></div>"
        withEpubBook(progressBookEntries(listOf(body), baseCss())) { book -> runBlocking {
            val chapter = book.loadChapter(0)
            val baseline = StablePageRun(chapter)
            val reference = baseline.paginate()
            val resumed = StablePageRun(chapter)
            val pages = paginateNestedWithInterruptions(resumed, baseline.cache.stats.misses)
            assertTrue(resumed.complete)
            assertEquals(signature(reference), signature(pages))
            assertEquals(pages, resumed.emitted, "局部页不能作为外层章节页发布")
            val expected = reference.single().galleries.single()
            val gallery = pages.single().galleries.single()
            assertEquals(expected.rect, gallery.rect)
            assertEquals(expected.scale, gallery.scale)
            assertEquals(expected.sourceText, gallery.sourceText)
            val frame = gallery.frames.single()
            val control = expected.frames.single()
            assertEquals(control.pageTops, frame.pageTops)
            assertEquals(control.usedHeight, frame.usedHeight)
            assertEquals(signature(control.pages), signature(frame.pages))
            assertEquals((1..48).map { "帧内第${it}段" }, frame.pages.map { it.sourceText })
            val index = ChapterPageIndex(chapter, pages)
            for (page in listOf(1, 24, 48)) {
                val path = chapter.resolveFragment("p$page") + 0
                val cfi = assertNotNull(index.cfiIndex.pointAt(path, 1))
                assertEquals(0, index.pageForCfi(cfi), "帧内锚点必须指向外层画廊页")
                assertEquals(0, gallery.frameIndexForSourcePath(path))
            }
        } }
    }

    private suspend fun CoroutineScope.paginateNestedWithInterruptions(run: StablePageRun, total: Long): List<ReaderPage> {
        val scheduler = PaginationScheduler()
        val owner = Any()
        val grants = mutableListOf<Long>()
        scheduler.acquire(owner) { 0 }
        val pages = try {
            run.paginate(nestedCheckpoint = {
                val measured = run.cache.stats.misses
                if (measured in 1 until total && measured != grants.lastOrNull()) {
                    val competitor = Any()
                    val waiter = launch(start = CoroutineStart.UNDISPATCHED) {
                        scheduler.acquire(competitor) { 1 }
                        try {
                            assertFalse(run.complete)
                            assertTrue(run.emitted.isEmpty(), "局部页尚在构造时不得发布外层纸面")
                            grants += measured
                        } finally { scheduler.release(competitor) }
                    }
                    scheduler.checkpoint(owner) { 0 }
                    waiter.join()
                }
            })
        } finally { scheduler.release(owner) }
        assertTrue(grants.size >= 2, "竞争者应在不同局部段落处理后、画廊完成前实际获权，观测为 $grants")
        assertTrue(grants.size < total - 1, "局部调度应合并多个块，不能每个段落都让出")
        return pages
    }

    private fun assertStablePageResumes(body: String, cachedParagraphs: Int, expectedPages: Int? = null) {
        withEpubBook(progressBookEntries(listOf(body), baseCss())) { book -> runBlocking {
            val chapter = book.loadChapter(0)
            val baseline = StablePageRun(chapter)
            val pages = baseline.paginate()
            if (expectedPages != null) assertEquals(expectedPages, pages.size)
            assertTrue(pages.size >= 8, "样本必须跨足够多页，以便在不同稳定页让出")
            assertTrue(baseline.complete)
            assertEquals(signature(pages), signature(baseline.emitted))

            val resumed = StablePageRun(chapter)
            val result = paginateWithInterruptions(resumed, pages.size)
            assertTrue(resumed.complete)
            assertEquals(signature(pages), signature(result), "恢复后每页原文、页界、CFI 与行框须逐页一致")
            assertEquals(signature(result), signature(resumed.emitted), "稳定页回调不得重复、遗漏或重排")
            if (cachedParagraphs == 0) assertEquals(0L, baseline.cache.stats.misses)
            else assertTrue(baseline.cache.stats.misses >= cachedParagraphs, "基线必须覆盖全部段落的缓存查询")
            assertEquals(baseline.cache.stats.misses, resumed.cache.stats.misses, "恢复不能重复执行段落测量")
            assertEquals(0L, resumed.cache.stats.hits, "恢复不能重新进入已完成的段落布局")
        } }
    }

    private fun signature(pages: List<ReaderPage>) = pages.map { page ->
        listOf(page.sourceText, page.firstOffset, page.endOffset, page.firstCfi, page.endCfi, page.lines.map { it.rect })
    }

    private class StablePageRun(private val chapter: EpubChapter) {
        val cache = ParagraphLayoutCache()
        val emitted = mutableListOf<ReaderPage>()
        var complete = false

        suspend fun paginate(
            nestedCheckpoint: (suspend () -> Unit)? = null, checkpoint: (suspend () -> Unit)? = null,
        ) = paginateChapterCooperatively(
            chapter = chapter,
            styledRoot = prepareChapterStyles(chapter).root,
            viewportWidth = 200,
            viewportHeight = 120,
            textMeasurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr),
            fontFamilyFor = { null },
            checkCancellation = {},
            onStablePages = { pages, finished -> emitted.addAll(pages); complete = finished },
            imageMetadataFor = { null },
            fullscreenVariant = null,
            paperBounds = null,
            layoutContract = ChapterLayoutContract.RawViewport,
            pageBreaks = null,
            paragraphCache = cache,
            paragraphFontKey = "checkpoint-regression",
            resume = null,
            onResumePoints = null,
            checkpoint = checkpoint, nestedCheckpoint = nestedCheckpoint,
            imageFor = { null },
        )
    }

    private suspend fun CoroutineScope.paginateWithInterruptions(run: StablePageRun, pageCount: Int): List<ReaderPage> {
        val scheduler = PaginationScheduler()
        val owner = Any()
        val thresholds = listOf(1, 3, 5, 7).map { pageCount * it / 8 }
        val grantedAt = mutableListOf<Int>()
        scheduler.acquire(owner) { 0 }
        val pages = try {
            run.paginate {
                val count = run.emitted.size
                val threshold = thresholds.getOrNull(grantedAt.size) ?: return@paginate
                if (count < threshold || count >= pageCount - 1 || grantedAt.lastOrNull() == count) return@paginate
                val competitor = Any()
                val waiter = launch(start = CoroutineStart.UNDISPATCHED) {
                    scheduler.acquire(competitor) { 1 }
                    try {
                        assertFalse(run.complete, "竞争者必须在整章封页前拿到排版权")
                        grantedAt += run.emitted.size
                    } finally {
                        scheduler.release(competitor)
                    }
                }
                scheduler.checkpoint(owner) { 0 }
                waiter.join()
            }
        } finally {
            scheduler.release(owner)
        }
        assertEquals(thresholds.size, grantedAt.distinct().size, "必须在四个稳定页边界实际让出并恢复，已让出页数为 $grantedAt")
        return pages
    }

    @Test
    fun `首章未满四页储备时不会提前尝试准入邻章`() {
        val early = FontGate()
        val tail = FontGate()
        val body = (1..32).joinToString("") { number ->
            val style = when (number) {
                4 -> "font-family:Gate;font-style:italic"
                32 -> "font-family:Tail;font-weight:bold"
                else -> ""
            }
            "<p style='break-after:page;$style'>第${number}页</p>"
        }
        val css = baseCss() + gateFontCss() + "@font-face{font-family:Tail;src:url(gate.ttf);font-weight:bold}"
        val entries = schedulingEntries(listOf(body, "<p>邻章</p>"), css)
        val fonts = BookFonts { request ->
            if (request.style == FontStyle.Italic) early.await()
            if (request.weight == FontWeight.Bold) tail.await()
            LoadedBookFont(Font("serif", request.weight, request.style)) {}
        }
        // 零预算将每次普通邻章准入变为同步、可观察的 skipped 状态，无需等待竞争任务跑起来。
        withSchedulingReader(entries, fonts, budget = ChapterCacheBudget(0)) { reader, measurer ->
            try {
                reader.setViewport(IntSize(200, 120), measurer)
                withTimeout(5_000) { early.started.await() }
                awaitScheduling { reader.currentPage != null }
                assertNull(reader.pageAt(PageTarget(0, 3)), "第四页尚未排完")
                assertFalse(1 in reader.cacheUsage.skippedChapters, "第一批不足四页时不应尝试邻章")
                early.release.countDown()
                withTimeout(5_000) { tail.started.await() }
                awaitScheduling { reader.pageAt(PageTarget(0, 3)) != null && 1 in reader.cacheUsage.skippedChapters }
                assertNull(reader.pageAt(PageTarget(0, null)), "无需等待长章最后一页")
            } finally {
                early.release.countDown()
                tail.release.countDown()
            }
        }
    }

    @Test
    fun `首章储备未满时切到滚动立即恢复邻章预排`() {
        val gate = FontGate()
        val body = "<p style='break-after:page'>首页</p><p style='break-after:page'>第二页</p>" +
            "<p style='font-family:Gate;font-style:italic'>末页</p>"
        val entries = schedulingEntries(listOf(body, "<p>邻章</p>"), baseCss() + gateFontCss())
        withSchedulingReader(entries, gatedFonts(gate), budget = ChapterCacheBudget(0)) { reader, measurer ->
            try {
                reader.setViewport(IntSize(200, 120), measurer)
                withTimeout(5_000) { gate.started.await() }
                awaitScheduling { reader.currentPage != null }
                assertFalse(1 in reader.cacheUsage.skippedChapters)
                reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
                assertTrue(1 in reader.cacheUsage.skippedChapters)
            } finally { gate.release.countDown() }
        }
    }

    @Test
    fun `短章完成不足四页也会自动预排邻章`() {
        val entries = progressBookEntries(listOf("<p>短首章</p>", "<p>短邻章</p>"), baseCss())
        withSchedulingReader(entries, BookFonts { null }) { reader, measurer ->
            reader.setViewport(IntSize(200, 120), measurer)
            awaitScheduling { reader.pageAt(PageTarget(1, 0)) != null }
            assertSame(reader.currentPage, reader.pageAt(PageTarget(0, null)))
            assertEquals("短邻章", reader.pageAt(PageTarget(1, 0))?.sourceText)
        }
    }

    @Test
    fun `首章储备不足时显式邻章目标仍可在零预排预算下交付`() {
        val gate = FontGate()
        val body = "<p style='break-after:page'>首页</p><p style='break-after:page'>第二页</p>" +
            "<p style='font-family:Gate;font-style:italic'>被闸门挡住的末页</p>"
        val entries = schedulingEntries(listOf(body, "<p>显式目标</p>"), baseCss() + gateFontCss())
        withSchedulingReader(entries, gatedFonts(gate), budget = ChapterCacheBudget(0)) { reader, measurer ->
            val target = PageTarget(1, 0)
            try {
                reader.setViewport(IntSize(200, 120), measurer)
                withTimeout(5_000) { gate.started.await() }
                awaitScheduling { reader.currentPage != null }
                assertNull(reader.pageAt(PageTarget(0, null)))
                assertNull(reader.pageAt(target))
                reader.prepareTarget(target)
            } finally { gate.release.countDown() }
            awaitScheduling { reader.pageAt(target) != null }
            assertEquals("显式目标", reader.pageAt(target)?.sourceText)
            assertEquals(0, reader.currentChapterIndex)
        }
    }

    @Test
    fun `本章已有余页时下一章首页可在本章末段前交付`() {
        val gate = FontGate()
        val body = (1..240).joinToString("") { "<p style='break-after:page'>当前长章第${it}页</p>" } +
            "<p style='font-family:Gate;font-style:italic'>本章末段</p>"
        val entries = schedulingEntries(listOf(body, "<p>下一章首页</p>"), baseCss() + gateFontCss())
        withSchedulingReader(entries, gatedFonts(gate)) { reader, measurer ->
            try {
                reader.setViewport(IntSize(200, 120), measurer)
                withTimeout(5_000) { gate.started.await() }
                awaitScheduling { reader.pageAt(PageTarget(1, 0)) != null }
                assertNull(reader.pageAt(PageTarget(0, null)))
                assertEquals(1, reader.currentChapterPageNumber)
                assertEquals(0, reader.currentChapterIndex)
            } finally { gate.release.countDown() }
            awaitScheduling { reader.pageAt(PageTarget(0, null)) != null }
        }
    }

    @Test
    fun `反向阅读跳到长章章首时上一章末页先于本章末页就绪`() =
        assertPreviousChapterReady(turnBackFirst = true)

    @Test
    fun `首次跳到长章章首时先交付下一章首页也能提前回翻`() =
        assertPreviousChapterReady(turnBackFirst = false)

    private fun assertPreviousChapterReady(turnBackFirst: Boolean) {
        val previous = (1..16).joinToString("") { "<p style='break-after:page'>前章第${it}页</p>" }
        val current = (1..240).joinToString("") { "<p style='break-after:page'>长章第${it}页</p>" }
        val entries = progressBookEntries(listOf(previous, current, "<p>过渡</p>", "<p>折返</p>", "<p>起点</p>"), baseCss())
        withSchedulingReader(entries, BookFonts { null }, initialCfi = "epubcfi(/6/10[chapter4]!/4/2/1:0)") { reader, _ ->
            reader.layout(200, 120)
            if (turnBackFirst) assertTrue(reader.turnPage(false))
            reader.jumpToChapter(1)
            val origin = reader.awaitPage()
            val target = PageTarget(0, null)
            assertEquals(target, reader.adjacent(-1))
            awaitScheduling { reader.pageAt(target) != null || !reader.currentChapterPending }
            val last = assertNotNull(reader.pageAt(target), "上一章交付首页后应继续排到末页")
            assertTrue(reader.currentChapterPending)
            if (!turnBackFirst) {
                assertNotNull(reader.pageAt(PageTarget(1, 4)), "正向阅读应先储备本章四页")
                assertNotNull(reader.pageAt(PageTarget(2, 0)))
            }
            assertSame(origin, reader.currentPage)
            assertEquals("前章第16页", last.sourceText)
            assertTrue(reader.turnPage(false))
            assertSame(last, reader.currentPage)
            assertEquals(15, reader.currentPageIndex)
            assertEquals(last.firstCfi, reader.readingCfi)
        }
    }

    @Test
    fun `两侧长章轮流取得排版权并完成末页`() {
        val long = (1..200).joinToString("") { "<p style='break-after:page'>第${it}页</p>" }
        withSchedulingReader(progressBookEntries(listOf(long, "<p>中间</p>", long), baseCss()),
            BookFonts { null }, initialCfi = "epubcfi(/6/4[chapter1]!/4/2/1:0)") { reader, _ ->
            reader.layout(200, 120)
            for (index in listOf(0, 2)) {
                awaitScheduling { reader.pageAt(PageTarget(index, null)) != null }
                assertEquals("第200页", reader.pageAt(PageTarget(index, null))?.sourceText)
            }
            assertEquals(1, reader.currentChapterIndex)
        }
    }

    @Test
    fun `整章排版等待字体时同会话搜索仍完成`() {
        val gate = FontGate()
        val fonts = gatedFonts(gate)
        withSchedulingReader(
            schedulingEntries(
                listOf("<p style='font-family:Gate;font-style:italic'>第一章闸门正文</p>", "<p>第二章正文</p>"),
                baseCss() + gateFontCss(),
            ),
            fonts,
        ) { reader, measurer ->
            try {
                reader.setViewport(IntSize(200, 120), measurer)
                withTimeout(5_000) { gate.started.await() }
                assertNull(reader.currentPage)
                val hits = withTimeout(2_000) { reader.searchChapter(1, "第二章") }
                assertTrue(hits.isNotEmpty())
            } finally { gate.release.countDown() }
            awaitScheduling { reader.currentPage != null }
        }
    }

    @Test
    fun `反向邻章在后续长章按稳定页让出后完成且不冒充完整末页`() {
        val gate = FontGate()
        val fonts = gatedFonts(gate)
        val longNext = (1..120).joinToString("") { "<p style='break-after:page'>下一章第${it}页</p>" } +
            "<p style='font-family:Gate;font-style:italic'>下一章末段闸门</p>"
        withSchedulingReader(
            schedulingEntries(listOf("<p>上一章</p>", "<p>当前章</p>", longNext), baseCss() + gateFontCss()),
            fonts, initialCfi = "epubcfi(/6/4[chapter1]!/4/2/1:0)",
        ) { reader, measurer ->
            try {
                reader.setViewport(IntSize(200, 120), measurer)
                awaitScheduling { reader.currentPage != null && reader.currentChapterIndex == 1 }
                awaitScheduling { reader.pageAt(PageTarget(0, null)) != null }
                withTimeout(5_000) { gate.started.await() }
                assertNull(reader.pageAt(PageTarget(2, null)), "闸门未释放前不能披露完整末页")
                assertNotNull(reader.pageAt(PageTarget(0, 0)))
            } finally { gate.release.countDown() }
            awaitScheduling { reader.pageAt(PageTarget(2, null)) != null }
            assertEquals(1, reader.currentChapterIndex)
        }
    }

    @Test
    fun `显式远章目标在旧长章完成前取得排版机会`() {
        val longCurrent = (1..240).joinToString("") { "<p style='break-after:page'>当前长章第${it}页</p>" }
        val entries = schedulingEntries(listOf(longCurrent, "<p>过渡一</p>", "<p>过渡二</p>", "<p>目标章</p>"), baseCss())
        withSchedulingReader(entries, BookFonts { error("本用例不加载字体") }) { reader, measurer ->
            reader.setViewport(IntSize(200, 120), measurer)
            awaitScheduling { reader.currentPage != null }
            reader.jumpToChapter(3)
            var oldCompleted = false
            withTimeout(5_000) {
                while (reader.currentChapterIndex != 3 || reader.navigationState is ReaderNavigationState.Loading) {
                    if (reader.pageAt(PageTarget(0, null)) != null) oldCompleted = true
                    delay(1)
                }
            }
            assertFalse(oldCompleted, "目标章应在旧章整章完成之前交付")
            assertEquals(3, reader.currentChapterIndex)
            assertNotNull(reader.currentPage)
        }
    }

    @Test
    fun `正文图片跨页按需读取一次且升级采样时复用原字节`() = withDisplayBoxBook(
        DisplayBoxBookSpec("<p style='break-after:page'>前页无图</p>" +
            listOf(60, 100, 100).joinToString("") { width ->
                "<p style='break-before:page'><img src='picture.png' width='$width'/>图宽$width</p>"
            }),
    ) { book ->
        val directory = displayBoxCacheDirectory()
        val reads = AtomicInteger()
        val samples = AtomicInteger()
        val resources = ReaderImageResources(directory, { error("正文图片消费采样结果") }, sampleImage = { bytes, width ->
            samples.incrementAndGet()
            sampleDisplayBoxBitmap(bytes, width)
        })
        var prepared: ReaderPageImagePreparation? = null
        try {
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter)
            val result = resources.prepareForDisplayBoxes(chapter, styled, IntSize(200, 250),
                probeArchive = { book.probeImageResource(it) }, deferBodyRead = true) { path ->
                reads.incrementAndGet()
                book.readResource(path)
            }
            prepared = result
            assertEquals(0, reads.get())
            assertEquals(0L, resources.encodedImageBytes)
            assertTrue(result.images.metadata.isNotEmpty())
            val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
            val pages = paginateChapterWithImageMetadata(chapter, styled.root, 200, 250, measurer,
                checkCancellation = {}, imageMetadataFor = result.images.metadata::get,
                fullscreenVariant = result.images.fullscreenVariant, imageFor = result.images.bitmaps::get)
            assertEquals(4, pages.size)
            val textPage = pages.first()
            assertTrue(textPage.images.isEmpty())
            val binding = assertNotNull(result.displayBoxes)
            binding.bind(listOf(textPage), 1f)
            assertEquals(0, reads.get())
            assertEquals(0, samples.get())
            assertEquals(0L, resources.encodedImageBytes)
            val bound = binding.bind(listOf(pages[1]), 1f).single()
            assertEquals(1, reads.get())
            assertEquals(1, samples.get())
            assertEquals(60, assertNotNull(bound.images.single().bitmap).width)
            val heldBytes = resources.encodedImageBytes
            assertTrue(heldBytes > 0)
            val larger = binding.bind(listOf(pages[2]), 1f).single().images.single()
            val repeated = binding.bind(listOf(pages[3]), 1f).single().images.single()
            assertEquals(100, assertNotNull(larger.bitmap).width)
            assertSame(larger.bitmap, repeated.bitmap)
            assertEquals(1, reads.get(), "升级采样和同宽复用都不应重读归档")
            assertEquals(2, samples.get())
            assertEquals(heldBytes, resources.encodedImageBytes)
            binding.clear()
            prepared = null
            assertEquals(0L, resources.encodedImageBytes)
        } finally {
            prepared?.displayBoxes?.clear()
            resources.close()
            resources.awaitClosed()
            removeDisplayBoxCache(directory)
        }
    }
}

private class FontGate {
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    private val entered = AtomicBoolean()
    fun await() {
        if (entered.compareAndSet(false, true)) {
            started.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS)) { "测试字体闸门未释放" }
        }
    }
}

private fun gatedFonts(gate: FontGate) = BookFonts { request ->
    if (request.style == FontStyle.Italic) gate.await()
    val loaded = request.inMemory(::Font)
    LoadedBookFont(loaded.font) { loaded.release() }
}

private fun baseCss() = "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:20px}"

private fun gateFontCss() = "@font-face{font-family:Gate;src:url(gate.ttf);font-style:italic}"

private fun schedulingEntries(bodies: List<String>, css: String): Map<String, ByteArray> =
    progressBookEntries(bodies, css).toMutableMap().apply {
        put("OPS/gate.ttf", syntheticTrueTypeFont())
        put("OPS/book.opf", getValue("OPS/book.opf").decodeToString().replace("</manifest>",
            "<item id='gate' href='gate.ttf' media-type='font/ttf'/></manifest>").encodeToByteArray())
    }

private fun withSchedulingReader(
    entries: Map<String, ByteArray>,
    fonts: BookFonts,
    initialCfi: String? = null,
    budget: ChapterCacheBudget = ChapterCacheBudget(),
    test: suspend (ReaderSession, TextMeasurer) -> Unit,
) = withEpubBook(entries) { book ->
    runBlocking {
        val job = Job(coroutineContext[Job])
        val resolver = createFontFamilyResolver()
        val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver),
            CoroutineScope(coroutineContext + job), initialCfi, cacheBudget = budget)
        try {
            test(reader, TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr))
        } finally {
            job.cancelAndJoin()
            fonts.close()
        }
    }
}

private suspend fun awaitScheduling(condition: suspend () -> Boolean) = withTimeout(5_000) {
    while (!condition()) delay(1)
}
