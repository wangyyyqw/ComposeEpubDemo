package dev.composeepub.demo.performance

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.capture.encodeJson
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ScrollChapterLayout
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.search.ReaderSearch
import dev.composeepub.demo.search.ReaderSearchHit
import dev.composeepub.demo.ui.BookFonts
import dev.composeepub.demo.ui.ChapterCacheBudget
import dev.composeepub.demo.ui.PageTarget
import dev.composeepub.demo.ui.ReaderSession
import dev.composeepub.demo.ui.ReadingLayoutMode
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 第30项确定性基准：五项样本均使用正式 EPUB/会话/布局/搜索入口，
 * 固定输入后输出输入身份、结果校验值、原始耗时与当前线程分配量。
 */
class StageFiveDeterministicBenchmarkTest {
    @Test
    fun collect() {
        val output = System.getenv("COMPOSE_EPUB_STAGE5_BENCHMARK_OUT")?.let(::File) ?: return
        check(!output.exists()) { "不能覆盖既有基准报告：$output" }
        output.writeText(encodeJson(collectReport(iterations = 5)) + "\n")
    }

    @Test
    fun `五项样本校验值稳定且记录分配量`() {
        val report = collectReport(iterations = 2)
        val scenarios = report["scenarios"] as Map<*, *>
        assertEquals(listOf("longChapterBatchDelivery", "sameLineScrollWithContentRevision",
            "search500Chapters", "layoutModeRoundTrip", "reverseCrossChapter"), scenarios.keys.toList())
        for ((name, value) in scenarios) {
            val scenario = value as Map<*, *>
            assertTrue((scenario["input"] as Map<*, *>).isNotEmpty(), "$name 缺少输入身份")
            assertTrue((scenario["checksum"] as String).isNotEmpty(), "$name 缺少校验值")
            val samples = scenario["samples"] as List<*>
            assertEquals(2, samples.size, "$name 样本数")
            for (sample in samples) {
                val row = sample as Map<*, *>
                assertTrue((row["wallNs"] as Long) > 0, "$name 时间无效")
                assertTrue((row["allocatedBytes"] as Long) > 0, "$name 分配量无效")
                assertTrue((row["jvmAllocatedBytes"] as Long) > 0, "$name 全线程分配量无效")
            }
        }
    }

    private fun collectReport(iterations: Int): Map<String, Any?> = linkedMapOf(
        "schema" to 2,
        "pid" to ProcessHandle.current().pid(),
        "host" to host(),
        "definition" to "仅计目标操作，校验摘要在计时结束后生成。allocatedBytes 为调用线程分配量，jvmAllocatedBytes 含后台任务及同期其他 JVM 线程。桌面局部成本不代表 Android 真机帧率或 PSS。",
        "scenarios" to linkedMapOf(
            "longChapterBatchDelivery" to runBlocking { longChapterBatchDelivery(iterations) },
            "sameLineScrollWithContentRevision" to runBlocking { sameLineScroll(iterations) },
            "search500Chapters" to runBlocking { search500Chapters(iterations) },
            "layoutModeRoundTrip" to runBlocking { layoutModeRoundTrip(iterations) },
            "reverseCrossChapter" to runBlocking { reverseCrossChapter(iterations) },
        ),
    )

    private fun host(): Map<String, Any?> = System.getProperties()
        .filterKeys { it in setOf("os.name", "os.version", "os.arch", "java.runtime.version", "java.vm.name") }
        .mapKeys { it.key.toString() } + ("processorCount" to Runtime.getRuntime().availableProcessors()) +
        ("maxHeapBytes" to Runtime.getRuntime().maxMemory()) +
        ("jvmArguments" to ManagementFactory.getRuntimeMXBean().inputArguments)

    private suspend fun longChapterBatchDelivery(iterations: Int): Map<String, Any?> {
        val text = "A甲A甲 ".repeat(12)
        val css = "html,body,p{margin:0;padding:0}p{font-family:Probe;font-size:20px;line-height:30px}"
        val chapter = EpubChapter(0, "EPUB/long.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), List(24) {
                EpubElement("p", emptyMap(), listOf(EpubText(text)))
            }))),
            listOf(EpubStyleSheet("EPUB/long.xhtml", css)))
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        val pages = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 180, 120, measurer,
            fontFamilyFor = { probeFamily() }, trimTextEdges = false)
        val batchSize = 3
        val fullLayout = ScrollChapterLayout.fromPages(0, pages)
        val expected = layoutIndexDigest(fullLayout, ChapterScrollIndex(chapter, fullLayout))
        val input = mapOf(
            "sha256" to inputDigest("24|$text|$css|${digestBytes(probeBytes())}"),
            "paragraphs" to 24,
            "pages" to pages.size,
            "batchSize" to batchSize,
            "viewport" to listOf(180, 120),
        )
        val run = measure(iterations) {
            start()
            val layout = ScrollChapterLayout.fromPages(0, emptyList())
            val index = ChapterScrollIndex(chapter, layout)
            var end = 0
            while (end < pages.size) {
                end = minOf(end + batchSize, pages.size)
                val changed = layout.appendPublished(pages.subList(0, end))
                index.updateFrom(changed)
            }
            stop()
            layoutIndexDigest(layout, index).also { check(it == expected) { "分批切片结果与完整排版不一致" } }
        }
        return scenario("longChapterBatchDelivery", input,
            "长章按3页一批追加到滚动切片与定位索引，每次校验切片布局和CFI往返",
            run, mapOf("referenceChecksum" to expected, "pages" to pages.size))
    }

    private suspend fun sameLineScroll(iterations: Int): Map<String, Any?> {
        val revision = "stage5-scroll-rev-1"
        val text = "A甲 ".repeat(80)
        val entries = probeEntries(listOf("<p>$text</p>"), "p{text-align:left}")
        var notifications = 0
        return withProbeSession(entries, contentRevision = revision, onPositionChanged = { notifications++ }) { session ->
            val reader = session.reader
            reader.setEpubContentSize(IntSize(180, 130), session.measurer, CssReaderStyle(fontSize = 18f))
            awaitUntil(reader) { reader.currentPage != null && !reader.currentChapterPending &&
                reader.pageAt(PageTarget(0, null)) != null && reader.readingCfi != null }
            reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
            val page = reader.scrollPages.first { it.chapterIndex == 0 &&
                it.segment.content.lines.any { line -> line.rect.height > 0f && line.sourceRuns.isNotEmpty() } }
            val line = page.segment.content.lines.first { it.rect.height > 0f && it.sourceRuns.isNotEmpty() }
            val offsets = List(64) { index -> line.rect.top.coerceAtLeast(0f) + line.rect.height * (index + 1) / 65f }
            require(offsets.all { it in 0f..page.segment.extent })
            val version = reader.navigationVersion
            var baseNotifications = 0
            fun Meter.step(): String {
                var rolling = 1469598103934665603L
                start()
                repeat(32) {
                    for (offset in offsets) {
                        reader.stageScrollPosition(0, page.pageIndex, offset, version)
                        val cfi = checkNotNull(reader.currentCfi)
                        val hint = checkNotNull(reader.currentPosition?.pageHint)
                        check(hint.scrollOffset == offset && hint.contentRevision == revision && hint.layoutFingerprint != null)
                        rolling = (rolling xor (cfi.hashCode().toLong() and 0xffffffffL)) * 1099511628211L
                        rolling = (rolling xor ((hint.layoutFingerprint?.hashCode() ?: 0).toLong() and 0xffffffffL)) *
                            1099511628211L
                        rolling = (rolling xor (hint.scrollOffset ?: 0f).toRawBits().toLong()) * 1099511628211L
                    }
                }
                stop()
                val final = checkNotNull(reader.currentPosition)
                return digestString("$rolling|${reader.currentCfi}|${final.pageHint?.pageIndex}|${final.pageHint?.layoutFingerprint}|" +
                    "${final.pageHint?.scrollOffset}|${final.pageHint?.contentRevision}|${notifications - baseNotifications}")
            }
            Meter().step()
            reader.flushScrollPosition()
            baseNotifications = notifications
            val fingerprint = reader.currentPosition?.pageHint?.layoutFingerprint
            val run = measure(iterations) { step() }
            scenario("sameLineScrollWithContentRevision",
                mapOf("sha256" to entriesDigest(entries),
                    "contentRevision" to revision, "viewport" to listOf(180, 130),
                    "offsetsPerLine" to offsets.size, "repeats" to 32, "layoutFingerprint" to fingerprint),
                "contentRevision启用时在同一可见行内反复暂存64档偏移并核对提示/回调稳定",
                run, mapOf("layoutFingerprint" to fingerprint, "notifications" to notifications))
        }
    }

    private suspend fun search500Chapters(iterations: Int): Map<String, Any?> {
        val bodies = List(500) { index ->
            when {
                index % 7 == 0 -> "<p>A甲 A甲 A甲 needle$index</p>"
                index % 11 == 0 -> "<p>A A A reagent$index</p>"
                else -> "<p>A A A filler$index</p>"
            }
        }
        val entries = progressBookEntries(bodies, "p{margin:0;text-align:left}")
        return withProbeSession(entries) { session ->
            val search = ReaderSearch(session.reader)
            val run = measure(iterations) {
                val digest = MessageDigest.getInstance("SHA-256")
                var updates = 0
                var lastScanned = 0
                var lastTotal = 0
                var lastSize = 0
                var rolling = 0L
                var finalResults: List<ReaderSearchHit>? = null
                start()
                search.scan("A甲") { progress ->
                    updates++
                    check(progress.scanned == updates)
                    lastScanned = progress.scanned
                    lastTotal = progress.total
                    lastSize = progress.results.size
                    finalResults = progress.results
                    rolling = (rolling * 31 + progress.scanned) xor progress.results.size.toLong()
                }
                stop()
                check(updates == 500 && lastScanned == 500 && lastTotal == 500)
                val result = checkNotNull(finalResults) { "搜索没有发布最终快照" }
                check(result.size == 216 && lastSize == 216)
                for ((i, hit) in result.withIndex()) {
                    check(hit.chapterIndex == i / 3 * 7 && hit.query == "A甲" && !hit.sources.isNullOrEmpty())
                    check(hit.context.substring(hit.contextMatchStart, hit.contextMatchStart + 2) == hit.query)
                    digest.updateInt(hit.chapterIndex)
                    digest.updateInt(hit.charOffset)
                    digest.update(hit.query.encodeToByteArray())
                    digest.update(hit.context.encodeToByteArray())
                    digest.updateInt(hit.sources?.size ?: -1)
                }
                digest.updateLong(rolling); digest.updateLong(result.size.toLong())
                digest.updateInt(updates); digest.updateInt(lastSize)
                digest.hex() + "|${updates}|${result.size}|${lastSize}"
            }
            scenario("search500Chapters",
                mapOf("sha256" to entriesDigest(entries), "chapters" to 500, "query" to "A甲",
                    "publishesPerScan" to 500),
                "正式ReaderSession对500章书执行全文轻扫并逐章发布累计快照",
                run, mapOf("chapters" to 500, "query" to "A甲"))
        }
    }

    private suspend fun layoutModeRoundTrip(iterations: Int): Map<String, Any?> {
        val revision = "stage5-mode-rev-1"
        val entries = probeEntries(listOf(
            "<p>${"A甲 ".repeat(70)}</p>", "<p>${"甲A ".repeat(50)}</p>",
        ), "p{text-align:left}")
        return withProbeSession(entries, contentRevision = revision) { session ->
            val reader = session.reader
            reader.setEpubContentSize(IntSize(180, 130), session.measurer, CssReaderStyle(fontSize = 18f))
            awaitUntil(reader) { reader.currentPage != null && !reader.currentChapterPending &&
                reader.pageAt(PageTarget(0, null)) != null && reader.currentPosition?.pageHint != null }
            val page = checkNotNull(reader.currentPage)
            val cycles = 16
            val run = measure(iterations) {
                var rolling = 1125899906842597L
                val startVersion = reader.navigationVersion
                start()
                repeat(cycles) {
                    reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
                    rolling = (rolling xor (reader.currentCfi?.hashCode()?.toLong() ?: 0)) * 31 +
                        (reader.navigationVersion - startVersion)
                    reader.setReadingLayoutMode(ReadingLayoutMode.Paged)
                    rolling = (rolling xor (reader.currentCfi?.hashCode()?.toLong() ?: 0)) * 31 +
                        (reader.navigationVersion - startVersion)
                }
                stop()
                check(reader.currentPage === page) { "模式往返不应替换同条件页面对象" }
                digestString("$rolling|${reader.currentChapterIndex}|${reader.currentPageIndex}|" +
                    "${reader.currentCfi}|${reader.readingLayoutMode}|${reader.navigationVersion - startVersion}|" +
                    "${reader.currentPosition}")
            }
            scenario("layoutModeRoundTrip",
                mapOf("sha256" to entriesDigest(entries), "contentRevision" to revision,
                    "viewport" to listOf(180, 130), "cycles" to cycles),
                "相同排版条件下在分页与连续滚动间往返切换，核对导航代次、位置提示和页面复用",
                run, mapOf("cycles" to cycles, "navigationVersion" to reader.navigationVersion))
        }
    }

    private suspend fun reverseCrossChapter(iterations: Int): Map<String, Any?> {
        val entries = probeEntries(List(10) { index ->
            "<p>" + "A甲 ".repeat(50) + "A".repeat(index) + "</p>"
        }, "p{text-align:left}")
        val targets = listOf(3, 6, 9)
        return withProbeSession(entries, contentRevision = "stage5-reverse-rev-1", cacheBudget = ChapterCacheBudget(1)) { session ->
            val reader = session.reader
            reader.setEpubContentSize(IntSize(180, 130), session.measurer, CssReaderStyle(fontSize = 18f))
            awaitUntil(reader) { reader.currentPage != null && !reader.currentChapterPending &&
                reader.pageAt(PageTarget(0, null)) != null }
            val run = measure(iterations) {
                val digest = MessageDigest.getInstance("SHA-256")
                for (target in targets) {
                    reader.jumpToChapter(target)
                    awaitUntil(reader) { reader.navigationState == ReaderNavigationState.Idle &&
                        reader.currentChapterIndex == target && reader.currentPage != null &&
                        reader.currentPageIndex == 0 && !reader.currentChapterPending }
                    val previous = PageTarget(target - 1, null)
                    check(reader.pageAt(previous) == null) { "上一章末页已命中：$target" }
                    start()
                    val turned = reader.turnPage(false)
                    stop()
                    check(turned) { "反向跨章翻页失败：$target" }
                    val page = checkNotNull(reader.currentPage)
                    check(reader.pageAt(previous) === page && reader.currentPageIndex == checkNotNull(reader.currentChapterPageCount) - 1)
                    check(page.sourceText.endsWith("A".repeat(target - 1)) && page.firstCfi != null && page.endCfi != null)
                    check(reader.currentChapterIndex == target - 1) { "反向跨章未到上一章末页：$target" }
                    digest.updateInt(reader.currentChapterIndex); digest.updateInt(checkNotNull(reader.currentPageIndex))
                    digest.update(page.firstCfi.orEmpty().encodeToByteArray())
                    digest.update(page.endCfi.orEmpty().encodeToByteArray())
                    digest.update(page.sourceText.encodeToByteArray())
                }
                digest.hex() + "|${reader.currentChapterIndex}|${reader.currentPageIndex}"
            }
            scenario("reverseCrossChapter",
                mapOf("sha256" to entriesDigest(entries), "chapters" to 10, "targets" to targets,
                    "viewport" to listOf(180, 130), "cacheBudgetBytes" to 1),
                "累计三次未命中上一章末页的翻页等待与提交，排除前置远章跳转，核对原文、CFI与页号",
                run, mapOf("targets" to targets, "finalChapter" to reader.currentChapterIndex))
        }
    }

    @Test
    fun compareInitialPageDelivery() = runBlocking {
        val output = System.getenv("COMPOSE_EPUB_INITIAL_DELIVERY_OUT")?.let(::File)
        check(output?.exists() != true) { "不能覆盖既有首屏交付报告：$output" }
        val body = (1..48).joinToString("") { "<p id='p$it' style='break-before:page'>A甲 $it A甲</p>" }
        val entries = probeEntries(listOf(body))
        val pageNumbers = listOf(1, 25)
        val anchors = mutableMapOf<Int, String>()
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val index = ChapterCfiIndex(chapter)
            for (page in pageNumbers) {
                val offset = if (page == 1) 0 else 2
                anchors[page] = checkNotNull(index.pointAt(chapter.resolveFragment("p$page") + 0, offset))
            }
        }
        val samples = pageNumbers.associateWith { mutableListOf<InitialPageSample>() }
        // 普通回归做一次预热和两次测量；导出报告时测六轮并交替执行顺序。
        val rounds = if (output == null) 2 else 6
        for (round in 0..rounds) {
            for (page in if (round % 2 == 0) pageNumbers else pageNumbers.reversed()) {
                val sample = initialPageSample(entries, page, anchors.getValue(page))
                if (round > 0) samples.getValue(page).add(sample)
            }
        }
        val groups = samples.mapKeys { (page, _) -> if (page == 1) "firstPage" else "middleCfi" }.mapValues { (_, rows) ->
            mapOf("targetCfi" to rows.first().cfi, "targetPage" to rows.first().page,
                "samples" to rows.map { mapOf("commitNs" to it.commitNs, "chapterCompleteNs" to it.chapterCompleteNs) },
                "commitNs" to stats(rows.map { it.commitNs }, "ns"),
                "chapterCompleteNs" to stats(rows.map { it.chapterCompleteNs }, "ns"))
        }
        val report = encodeJson(mapOf("inputSha256" to entriesDigest(entries), "host" to host(),
            "viewport" to listOf(180, 130), "totalPages" to 48, "groups" to groups))
        if (output == null) println(report) else output.writeText(report + "\n")
    }

    private data class InitialPageSample(val page: Int, val cfi: String, val commitNs: Long, val chapterCompleteNs: Long)

    private suspend fun initialPageSample(entries: Map<String, ByteArray>, page: Int, cfi: String): InitialPageSample {
        val positions = mutableListOf<String>()
        var commitTime = 0L
        return withProbeSession(entries, initialCfi = cfi.takeIf { page != 1 }, onPositionChanged = {
            if (positions.isEmpty()) commitTime = System.nanoTime()
            positions += it
        }) { session ->
            val reader = session.reader
            val started = System.nanoTime()
            reader.setEpubContentSize(IntSize(180, 130), session.measurer, CssReaderStyle(fontSize = 18f))
            withTimeout(10_000) {
                reader.pagePublications.first { reader.currentChapterPageCount != null || reader.currentChapterFailed }
            }
            val completed = System.nanoTime()
            assertEquals(48, reader.currentChapterPageCount)
            assertEquals("A甲 48 A甲", reader.pageAt(PageTarget(0, null))?.sourceText)
            assertEquals(page, reader.currentChapterPageNumber)
            assertEquals("A甲 $page A甲", reader.currentPage?.sourceText)
            assertEquals(cfi, reader.readingCfi)
            assertEquals(listOf(cfi), positions)
            check(commitTime in started..completed)
            InitialPageSample(page, cfi, commitTime - started, completed - started)
        }
    }

    @Test
    fun compareReversePreparation() = runBlocking {
        val output = System.getenv("COMPOSE_EPUB_REVERSE_WAIT_OUT")?.let(::File)
        check(output?.exists() != true) { "不能覆盖既有反向等待报告：$output" }
        val entries = probeEntries(List(5) { chapter ->
            (1..24).joinToString("") { "<p>${"A甲 ".repeat(8)}<a epub:type='noteref' href='#n'>1</a></p>" } +
                "<aside id='n' epub:type='footnote'>注释</aside><p style='break-before:page'>末页$chapter</p>"
        })
        val samples = mutableListOf<ReverseWaitSample>()
        val reference = mutableMapOf<Int, String>()
        // 极低预算隔离显式请求，默认预算观察自动预排；首轮预热不计入报告。
        val strategies = ReverseStrategy.entries
        val rounds = if (output == null) 2 else strategies.size * 2
        for (round in 0..rounds) {
            val shift = round % strategies.size
            val order = strategies.drop(shift) + strategies.take(shift)
            for (strategy in order) withProbeSession(entries, cacheBudget = strategy.budget) { session ->
                val reader = session.reader
                reader.setEpubContentSize(IntSize(180, 130), session.measurer, CssReaderStyle(fontSize = 18f))
                awaitUntil(reader) { reader.currentPage != null && !reader.currentChapterPending }
                for (origin in listOf(4, 1)) {
                    val sample = reverseGesture(reader, origin, strategy)
                    assertEquals(reference.getOrPut(origin) { sample.checksum }, sample.checksum)
                    if (round > 0) samples += sample
                }
            }
        }
        val groups = samples.groupBy { it.strategy }.mapValues { (_, rows) ->
            val misses = rows.filterNot { it.hit }
            mapOf("samples" to rows.map { it.report() }, "hitRate" to (rows.size - misses.size).toDouble() / rows.size,
                "missWaitNs" to misses.takeIf { it.isNotEmpty() }?.let { stats(it.map { row -> row.readyNs }, "ns") },
                "gestureToCommitNs" to stats(rows.map { it.commitNs }, "ns"))
        }
        val report = encodeJson(mapOf("inputSha256" to entriesDigest(entries), "host" to host(),
            "viewport" to listOf(180, 130),
            "cacheBudgetBytes" to strategies.associate { it.name to it.budget.maxBytes },
            "leadIntervalMs" to strategies.associate { it.name to it.leadMs },
            "originChapters" to listOf(5, 2), "groups" to groups))
        if (output == null) println(report) else output.writeText(report + "\n")
    }

    private enum class ReverseStrategy(val leadMs: Long, val automatic: Boolean = false) {
        EarlyRequest(32), GestureRequest(32), Immediate(0), AutoImmediate(0, true), AutoAfterDelay(32, true);

        val budget get() = if (automatic) ChapterCacheBudget() else ChapterCacheBudget(1)
    }

    private data class ReverseWaitSample(
        val strategy: String, val chapter: Int, val hit: Boolean, val leadNs: Long,
        val readyNs: Long, val commitNs: Long, val checksum: String,
    ) {
        fun report() = mapOf("originChapter" to chapter, "readyAtGesture" to hit,
            "observedLeadNs" to leadNs, "gestureToReadyNs" to readyNs,
            "gestureToCommitNs" to commitNs, "lastPageChecksum" to checksum)
    }

    private suspend fun reverseGesture(reader: ReaderSession, origin: Int, strategy: ReverseStrategy): ReverseWaitSample {
        reader.jumpToChapter(origin)
        awaitUntil(reader) { reader.navigationState == ReaderNavigationState.Idle && reader.currentChapterIndex == origin &&
            reader.currentPageIndex == 0 && reader.currentPage != null }
        val target = PageTarget(origin - 1, null)
        check(reader.adjacent(-1) == target)
        if (!strategy.automatic) check(reader.pageAt(target) == null)
        val leadStart = System.nanoTime()
        if (strategy == ReverseStrategy.EarlyRequest) reader.prepareTarget(target)
        delay(strategy.leadMs)
        val hit = reader.pageAt(target) != null
        check(strategy.automatic || strategy == ReverseStrategy.EarlyRequest || !hit)
        val gesture = System.nanoTime()
        var ready = 0L
        check(reader.turnPageWithPreview(false) {
            ready = System.nanoTime()
            true
        })
        val committed = System.nanoTime()
        val page = checkNotNull(reader.currentPage)
        val count = checkNotNull(reader.currentChapterPageCount)
        check(ready >= gesture && reader.currentChapterIndex == target.chapterIndex && reader.pageAt(target) === page)
        check(count > 1 && reader.currentPageIndex == count - 1 && page.sourceText.endsWith("末页${target.chapterIndex}"))
        val checksum = digestString("$count|${checkNotNull(page.firstCfi)}|${checkNotNull(page.endCfi)}|${page.sourceText}")
        return ReverseWaitSample(strategy.name, origin + 1, hit, gesture - leadStart, ready - gesture, committed - gesture, checksum)
    }

    private fun scenario(
        name: String, input: Map<String, Any?>, definition: String, run: Run, details: Map<String, Any?>,
    ): Map<String, Any?> = linkedMapOf(
        "name" to name, "definition" to definition, "input" to input, "details" to details,
        "checksum" to run.checksum,
        "samples" to run.samples.map { linkedMapOf("wallNs" to it.wallNs, "allocatedBytes" to it.allocatedBytes,
            "jvmAllocatedBytes" to it.jvmAllocatedBytes) },
        "time" to stats(run.samples.map { it.wallNs }, "ns"),
        "allocation" to stats(run.samples.map { it.allocatedBytes }, "bytes"),
        "jvmAllocation" to stats(run.samples.map { it.jvmAllocatedBytes }, "bytes"),
    )

    private fun stats(values: List<Long>, unit: String): Map<String, Any?> {
        val sorted = values.sorted()
        return linkedMapOf(
            "unit" to unit, "count" to sorted.size, "raw" to sorted,
            "min" to sorted.first(), "median" to median(sorted),
            "p95" to sorted[(kotlin.math.ceil(sorted.size * .95).toInt() - 1).coerceAtLeast(0)],
            "max" to sorted.last(),
        )
    }

    private fun median(sorted: List<Long>): Double = if (sorted.size % 2 == 1) sorted[sorted.size / 2].toDouble()
    else (sorted[sorted.size / 2 - 1].toDouble() + sorted[sorted.size / 2].toDouble()) / 2

    private data class Sample(val wallNs: Long, val allocatedBytes: Long, val jvmAllocatedBytes: Long)
    private data class Run(val checksum: String, val samples: List<Sample>)

    private suspend fun measure(iterations: Int, action: suspend Meter.() -> String): Run {
        val expected = Meter().action()
        val samples = List(iterations) {
            val meter = Meter()
            check(meter.action() == expected) { "同一样本结果校验值不稳定" }
            meter.sample()
        }
        return Run(expected, samples)
    }

    private class Meter {
        private val bean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
            ?: error("当前JVM不支持线程分配量采集")
        private val thread = Thread.currentThread()
        private var time = 0L
        private var caller = 0L
        private var total = 0L

        init {
            check(bean.isThreadAllocatedMemorySupported) { "当前JVM不支持线程分配量采集" }
            if (!bean.isThreadAllocatedMemoryEnabled) bean.isThreadAllocatedMemoryEnabled = true
        }

        fun start() {
            total -= bean.totalThreadAllocatedBytes
            caller -= bean.currentThreadAllocatedBytes
            time -= System.nanoTime()
        }

        fun stop() {
            time += System.nanoTime()
            caller += bean.currentThreadAllocatedBytes
            total += bean.totalThreadAllocatedBytes
            check(thread === Thread.currentThread()) { "调用线程已变更" }
        }

        fun sample() = Sample(time, caller, total)
    }

    private fun probeFamily(): FontFamily = FontFamily(Font("StageFiveProbe", probeBytes(),
        FontWeight.Normal, FontStyle.Normal))

    private fun probeBytes(): ByteArray = syntheticTrueTypeFont()

    private fun probeEntries(bodies: List<String>, extraCss: String = ""): Map<String, ByteArray> {
        val css = "@font-face{font-family:Probe;src:url(probe.ttf)}" +
            "html,body,p{margin:0;padding:0}p{font-family:Probe;font-size:18px;line-height:24px}$extraCss"
        val entries = progressBookEntries(bodies, css).toMutableMap()
        entries["OPS/probe.ttf"] = probeBytes()
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
            "<item id='probe' href='probe.ttf' media-type='font/ttf'/></manifest>").encodeToByteArray()
        return entries
    }

    private class ProbeSession(val reader: ReaderSession, val measurer: TextMeasurer)

    private suspend fun <T> withProbeSession(
        entries: Map<String, ByteArray>, contentRevision: String? = null,
        cacheBudget: ChapterCacheBudget = ChapterCacheBudget(),
        onPositionChanged: (String) -> Unit = {},
        initialCfi: String? = null,
        block: suspend (ProbeSession) -> T,
    ): T {
        var result: Any? = null
        withEpubBook(entries) { book ->
            runBlocking {
                val job = Job(coroutineContext[Job])
                val platform = desktopReaderFontPlatform()
                val resolver = platform.createResolver()
                val fonts = platform.bookFonts(lazyOf(resolver))
                val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job),
                    onPositionChanged = onPositionChanged, cacheBudget = cacheBudget, contentRevision = contentRevision,
                    initialCfi = initialCfi)
                try {
                    result = block(ProbeSession(reader, TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)))
                } finally {
                    job.cancelAndJoin()
                    fonts.close()
                }
            }
        }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private suspend fun awaitUntil(reader: ReaderSession, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) {
                check(!reader.currentChapterFailed) { "章节准备失败" }
                delay(1)
            }
        }
    }

    private fun layoutIndexDigest(layout: ScrollChapterLayout, index: ChapterScrollIndex): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.updateLong(layout.extent.toRawBits().toLong())
        digest.updateInt(layout.pageCount); digest.updateInt(layout.segments.size)
        for (segment in layout.segments) {
            digest.updateInt(segment.pageIndex)
            digest.updateLong(segment.extent.toRawBits().toLong())
            digest.updateLong(segment.content.firstOffset.toLong())
            digest.updateLong(segment.content.endOffset.toLong())
            digest.update(segment.content.sourceText.encodeToByteArray())
            val cfi = index.cfiAt(segment.pageIndex, 0f)
            digest.update(cfi.orEmpty().encodeToByteArray())
            val position = index.positionForCfi(cfi.orEmpty())
            digest.updateInt(position?.pageIndex ?: -1)
            digest.updateLong((position?.offset ?: 0f).toRawBits().toLong())
        }
        return digest.hex()
    }

    private fun entriesDigest(entries: Map<String, ByteArray>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for ((path, bytes) in entries.toSortedMap()) {
            digest.update(path.encodeToByteArray()); digest.update(0); digest.update(bytes)
        }
        return digest.hex()
    }

    private fun inputDigest(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).joinToString("") { "%02x".format(it) }

    private fun digestBytes(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun digestString(value: String): String = inputDigest(value)

    private fun MessageDigest.hex(): String = digest().joinToString("") { "%02x".format(it) }

    private fun MessageDigest.updateInt(value: Int) {
        digestScratch.clear()
        digestScratch.putInt(value)
        update(digestScratch.array(), 0, 4)
    }

    private fun MessageDigest.updateLong(value: Long) {
        digestScratch.clear()
        digestScratch.putLong(value)
        update(digestScratch.array(), 0, 8)
    }

    private companion object {
        val digestScratch: ByteBuffer = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
    }
}
