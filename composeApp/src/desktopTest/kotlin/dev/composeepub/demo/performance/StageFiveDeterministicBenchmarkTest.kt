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
            }
        }
    }

    private fun collectReport(iterations: Int): Map<String, Any?> = linkedMapOf(
        "schema" to 1,
        "pid" to ProcessHandle.current().pid(),
        "host" to host(),
        "definition" to "每项样本预热后重复执行，耗时取当前线程 System.nanoTime；allocation 为当前线程累计分配字节差。桌面局部成本不代表 Android 真机帧率、PSS 或 OS 缓存冷启动。",
        "scenarios" to linkedMapOf(
            "longChapterBatchDelivery" to longChapterBatchDelivery(iterations),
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

    private fun longChapterBatchDelivery(iterations: Int): Map<String, Any?> {
        val chapter = EpubChapter(0, "EPUB/long.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), List(24) {
                EpubElement("p", emptyMap(), listOf(EpubText("A甲A甲 ".repeat(12))))
            }))),
            listOf(EpubStyleSheet("EPUB/long.xhtml", "html,body,p{margin:0;padding:0}" +
                "p{font-family:Probe;font-size:20px;line-height:30px}")))
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        val pages = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 180, 120, measurer,
            fontFamilyFor = { probeFamily() }, trimTextEdges = false)
        val batchSize = 3
        val fullLayout = ScrollChapterLayout.fromPages(0, pages)
        val expected = layoutIndexDigest(fullLayout, ChapterScrollIndex(chapter, fullLayout))
        val input = mapOf(
            "sha256" to inputDigest(pages.joinToString("|") { it.sourceText } + "|" + digestBytes(probeBytes())),
            "paragraphs" to 24,
            "pages" to pages.size,
            "batchSize" to batchSize,
            "viewport" to listOf(180, 120),
        )
        val action = {
            val layout = ScrollChapterLayout.fromPages(0, emptyList())
            val index = ChapterScrollIndex(chapter, layout)
            var end = 0
            while (end < pages.size) {
                end = minOf(end + batchSize, pages.size)
                val changed = layout.appendPublished(pages.subList(0, end))
                index.updateFrom(changed)
            }
            layoutIndexDigest(layout, index).also { check(it == expected) { "分批切片结果与完整排版不一致" } }
        }
        return scenario("longChapterBatchDelivery", input,
            "长章按3页一批追加到滚动切片与定位索引，每次校验切片布局和CFI往返",
            measureSync(iterations, action), mapOf("referenceChecksum" to expected, "pages" to pages.size))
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
            fun step(): String {
                var rolling = 1469598103934665603L
                repeat(32) {
                    for (offset in offsets) {
                        reader.stageScrollPosition(0, page.pageIndex, offset, version)
                        val cfi = checkNotNull(reader.currentCfi)
                        val hint = checkNotNull(reader.currentPosition?.pageHint)
                        rolling = (rolling xor (cfi.hashCode().toLong() and 0xffffffffL)) * 1099511628211L
                        rolling = (rolling xor ((hint.layoutFingerprint?.hashCode() ?: 0).toLong() and 0xffffffffL)) *
                            1099511628211L
                        rolling = (rolling xor (hint.scrollOffset ?: 0f).toRawBits().toLong()) * 1099511628211L
                    }
                }
                val final = checkNotNull(reader.currentPosition)
                return digestString("$rolling|${reader.currentCfi}|${final.pageHint?.pageIndex}|${final.pageHint?.layoutFingerprint}|" +
                    "${final.pageHint?.scrollOffset}|${final.pageHint?.contentRevision}|${notifications - baseNotifications}")
            }
            step()
            reader.flushScrollPosition()
            baseNotifications = notifications
            val fingerprint = reader.currentPosition?.pageHint?.layoutFingerprint
            val run = measureSync(iterations, ::step)
            scenario("sameLineScrollWithContentRevision",
                mapOf("sha256" to inputDigest(text + "|" + revision + "|" + digestBytes(probeBytes())),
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
            suspend fun scan(): String {
                val digest = MessageDigest.getInstance("SHA-256")
                var updates = 0
                var lastScanned = 0
                var lastTotal = 0
                var lastSize = 0
                var rolling = 0L
                var finalResults: List<ReaderSearchHit>? = null
                search.scan("A甲") { progress ->
                    updates++
                    check(progress.scanned == updates)
                    lastScanned = progress.scanned
                    lastTotal = progress.total
                    lastSize = progress.results.size
                    finalResults = progress.results
                    rolling = (rolling * 31 + progress.scanned) xor progress.results.size.toLong()
                }
                check(updates == 500 && lastScanned == 500 && lastTotal == 500)
                val result = checkNotNull(finalResults) { "搜索没有发布最终快照" }
                for (hit in result) {
                    digest.updateInt(hit.chapterIndex)
                    digest.updateInt(hit.charOffset)
                    digest.update(hit.query.encodeToByteArray())
                    digest.update(hit.context.encodeToByteArray())
                    digest.updateInt(hit.sources?.size ?: -1)
                }
                digest.updateLong(rolling); digest.updateLong(result.size.toLong())
                digest.updateInt(updates); digest.updateInt(lastSize)
                return digest.hex() + "|${updates}|${result.size}|${lastSize}"
            }
            val run = measureSuspend(iterations) { scan() }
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
            fun roundTrip(): String {
                var rolling = 1125899906842597L
                val startVersion = reader.navigationVersion
                repeat(cycles) {
                    reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
                    rolling = (rolling xor (reader.currentCfi?.hashCode()?.toLong() ?: 0)) * 31 +
                        (reader.navigationVersion - startVersion)
                    reader.setReadingLayoutMode(ReadingLayoutMode.Paged)
                    rolling = (rolling xor (reader.currentCfi?.hashCode()?.toLong() ?: 0)) * 31 +
                        (reader.navigationVersion - startVersion)
                }
                check(reader.currentPage === page) { "模式往返不应替换同条件页面对象" }
                return digestString("$rolling|${reader.currentChapterIndex}|${reader.currentPageIndex}|" +
                    "${reader.currentCfi}|${reader.readingLayoutMode}|${reader.navigationVersion - startVersion}|" +
                    "${reader.currentPosition}")
            }
            val run = measureSync(iterations, ::roundTrip)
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
            suspend fun sequence(): String {
                val digest = MessageDigest.getInstance("SHA-256")
                for (target in targets) {
                    reader.jumpToChapter(target)
                    awaitUntil(reader) { reader.navigationState == ReaderNavigationState.Idle &&
                        reader.currentChapterIndex == target && reader.currentPage != null &&
                        reader.currentPageIndex == 0 && !reader.currentChapterPending }
                    check(reader.turnPage(false)) { "反向跨章翻页失败：$target" }
                    val page = checkNotNull(reader.currentPage)
                    check(reader.currentChapterIndex == target - 1) { "反向跨章未到上一章末页：$target" }
                    digest.updateInt(reader.currentChapterIndex); digest.updateInt(checkNotNull(reader.currentPageIndex))
                    digest.update(page.firstCfi.orEmpty().encodeToByteArray())
                    digest.update(page.endCfi.orEmpty().encodeToByteArray())
                    digest.update(page.sourceText.encodeToByteArray())
                }
                return digest.hex() + "|${reader.currentChapterIndex}|${reader.currentPageIndex}"
            }
            val run = measureSuspend(iterations) { sequence() }
            scenario("reverseCrossChapter",
                mapOf("sha256" to entriesDigest(entries), "chapters" to 10, "targets" to targets,
                    "viewport" to listOf(180, 130), "cacheBudgetBytes" to 1),
                "低预算下跳到远章章首后立即向上一章翻页并提交末页，核对原文、CFI与页号",
                run, mapOf("targets" to targets, "finalChapter" to reader.currentChapterIndex))
        }
    }

    private fun scenario(
        name: String, input: Map<String, Any?>, definition: String, run: Run, details: Map<String, Any?>,
    ): Map<String, Any?> = linkedMapOf(
        "name" to name, "definition" to definition, "input" to input, "details" to details,
        "checksum" to run.checksum,
        "samples" to run.samples.map { linkedMapOf("wallNs" to it.wallNs, "allocatedBytes" to it.allocatedBytes) },
        "time" to stats(run.samples.map { it.wallNs }, "ns"),
        "allocation" to stats(run.samples.map { it.allocatedBytes }, "bytes"),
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

    private data class Sample(val wallNs: Long, val allocatedBytes: Long)
    private data class Run(val checksum: String, val samples: List<Sample>)

    private fun measureSync(iterations: Int, action: () -> String): Run {
        repeat(1) { action() }
        val samples = measureSamples(iterations, action)
        return Run(samples.first().checksum, samples.map { it.sample })
    }

    private suspend fun measureSuspend(iterations: Int, action: suspend () -> String): Run {
        action()
        val samples = mutableListOf<Measured>()
        repeat(iterations) {
            val before = allocatedBytes()
            val start = System.nanoTime()
            val checksum = action()
            val end = System.nanoTime()
            samples += Measured(checksum, Sample(end - start, allocatedBytes() - before))
        }
        check(samples.map { it.checksum }.distinct().size == 1) { "同一样本结果校验值不稳定" }
        return Run(samples.first().checksum, samples.map { it.sample })
    }

    private data class Measured(val checksum: String, val sample: Sample)

    private fun measureSamples(iterations: Int, action: () -> String): List<Measured> {
        val samples = mutableListOf<Measured>()
        repeat(iterations) {
            val before = allocatedBytes()
            val start = System.nanoTime()
            val checksum = action()
            val end = System.nanoTime()
            samples += Measured(checksum, Sample(end - start, allocatedBytes() - before))
        }
        check(samples.map { it.checksum }.distinct().size == 1) { "同一样本结果校验值不稳定" }
        return samples
    }

    private fun allocatedBytes(): Long {
        val bean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
            ?: error("当前JVM不支持线程分配量采集")
        check(bean.isThreadAllocatedMemorySupported) { "当前JVM不支持线程分配量采集" }
        if (!bean.isThreadAllocatedMemoryEnabled) bean.setThreadAllocatedMemoryEnabled(true)
        return bean.getThreadAllocatedBytes(Thread.currentThread().id)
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
                    onPositionChanged = onPositionChanged, cacheBudget = cacheBudget, contentRevision = contentRevision)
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
