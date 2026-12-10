package dev.composeepub.demo.performance

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.capture.encodeJson
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderPaintPalette
import dev.composeepub.demo.layout.drawReaderPage
import dev.composeepub.demo.layout.prepareReaderPagePaint
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.*
import java.io.File
import java.lang.management.ManagementFactory
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import okio.Path.Companion.toPath
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import kotlin.math.abs
import kotlin.test.Test

/** 可选主机测量：不采集窗口呈现、拖动帧率，也不设置性能通过阈值。 */
class MacosSessionBenchmarkTest {
    @Test
    fun collect() {
        val output = System.getenv("COMPOSE_EPUB_BENCHMARK_OUT")?.let(::File) ?: return
        check(System.getProperty("os.name").startsWith("Mac")) { "此入口仅用于 macOS" }
        check(!output.exists()) { "不能覆盖性能报告" }
        val probe = SessionProbe(output.parentFile)
        val input = System.getenv("COMPOSE_EPUB_BENCHMARK_INPUT")?.let(::File)
        try {
            probe.report["runtimeClasspath"] = runtimeClasspath()
            if (input != null) {
                val started = System.nanoTime()
                val book = EpubBook.open(input.absolutePath.toPath())
                probe.report["openWallNs"] = System.nanoTime() - started
                try { probe.run(book) } finally { book.close() }
                probe.report["input"] = mapOf("path" to input.absolutePath, "sha256" to digest(input))
            } else {
                val entries = progressBookEntries(List(5) { chapter ->
                    "<p>章节$chapter</p>" + "<p>正文甲乙丙丁，稳定分页与原文位置。</p>".repeat(if (chapter == 1) 80 else 12)
                })
                withEpubBook(entries) { probe.run(it) }
                probe.report["input"] = mapOf("kind" to "既有ZIP helper的确定性五章控制", "entries" to entries.mapValues { digest(it.value) })
            }
            probe.report["epubCloseReturned"] = true
        } catch (error: Throwable) {
            probe.report["failure"] = error.toString()
            throw error
        } finally {
            output.writeText(encodeJson(probe.report) + "\n")
        }
    }
}

private class SessionProbe(directory: File) {
    val report = linkedMapOf<String, Any?>(
        "schema" to 1, "pid" to ProcessHandle.current().pid(), "host" to System.getProperties().let {
            listOf("os.name", "os.version", "os.arch", "java.runtime.version", "java.vm.name").associateWith(it::getProperty)
        }, "processorCount" to Runtime.getRuntime().availableProcessors(), "maxHeapBytes" to Runtime.getRuntime().maxMemory(),
        "jvmArguments" to ManagementFactory.getRuntimeMXBean().inputArguments,
        "definition" to "首稳定页从setEpubContentSize起算，不含宿主/字体工厂创建；complete仅等待剩余分页。待测长章可能已预取，不当冷样本。热页已就绪；冷章从未成为当前章或邻章。进程冷不代表OS缓存冷。",
        "unsupported" to listOf("窗口呈现/拖动帧率", "RSS/native/GPU真实峰值", "系统缓存冷", "原生文件描述符计数", "系统回退字体的实际字节枚举"),
    )
    private val samples = mutableListOf<Map<String, Any?>>()
    private val fontLoads = AtomicInteger()
    private val fontReleases = AtomicInteger()
    private val fontBytes = ConcurrentHashMap<String, Int>()
    private val chapterSources = mutableMapOf<Int, String>()
    private val platform = desktopReaderFontPlatform(desktopApplicationFontSupply())
    private val resolver = lazy(platform.createResolver)
    private val fonts = BookFonts(platform.applicationFonts, platform.buildChain, platform.systemFont) { request ->
        platform.load(request, resolver.value)?.let { loaded ->
            fontLoads.incrementAndGet()
            fontBytes[digest(request.bytes)] = request.bytes.size
            LoadedBookFont(loaded.font) { loaded.release(); fontReleases.incrementAndGet() }.also { it.covers = loaded.covers }
        }
    }.also { it.fontRunClusters = platform.fontRunClusters }
    private val images by lazy { ReaderImageResources(directory.resolve("image-cache").absolutePath.toPath(), ::decode) }
    private val cpu = ManagementFactory.getThreadMXBean()
    private val size = IntSize(360, 600)
    private val measurer by lazy { TextMeasurer(resolver.value, Density(1f), LayoutDirection.Ltr) }

    fun run(book: EpubBook) = runBlocking {
        val job = Job(coroutineContext[Job])
        val reader = ReaderSession(book, ::decode, fonts, resolver, CoroutineScope(coroutineContext + job), imageResources = images)
        report["ownerThread"] = Thread.currentThread().let { mapOf("name" to it.name, "id" to it.id) }
        report["samples"] = samples
        report["config"] = mapOf("width" to size.width, "height" to size.height, "fontSize" to 18, "reflowFontSize" to 20, "density" to 1, "readyPollMs" to 1)
        try {
            sample("firstStable") {
                reader.setEpubContentSize(size, measurer, CssReaderStyle(fontSize = 18f))
                ready(reader) { reader.currentPage != null }
            }
            sample("initialComplete") { complete(reader) }
            snapshot(reader)
            val chapter = System.getenv("COMPOSE_EPUB_BENCHMARK_CHAPTER")?.toInt() ?: 1
            require(chapter in book.chapters.indices) { "待测长章索引无效" }
            val potentiallyPrepared = mutableSetOf(0, 1)
            sample("longChapterReady") { reader.jumpToChapter(chapter); ready(reader) { reader.currentChapterIndex == chapter && reader.currentPage != null } }
            sample("longChapterComplete") { complete(reader) }
            snapshot(reader)
            potentiallyPrepared.addAll((chapter - 1)..(chapter + 1))
            hotPage(reader)
            draw(checkNotNull(reader.currentPage))
            reflow(reader)
            coldChapter(reader, potentiallyPrepared, book.chapters.indices)
            report["finalCacheEstimateBytes"] = reader.cacheUsage.estimatedBytes
        } finally { close(job) }
    }

    private suspend fun close(job: Job) {
        job.cancelAndJoin()
        report["fontActiveAfterSessionCancel"] = fontLoads.get() - fontReleases.get()
        images.close(); images.awaitClosed(); fonts.close()
        val usage = images.imageUsage
        report["closedResources"] = mapOf("fontLoads" to fontLoads.get(), "fontReleases" to fontReleases.get(),
            "activeJobChildren" to job.children.count { it.isActive }, "imageOwners" to usage.owners.values.sum(),
            "imageTasks" to usage.tasks, "retiringImageTasks" to usage.retiringTasks, "imageBitmaps" to usage.bitmapCount,
            "archiveEncodedBytes" to images.encodedImageBytes, "inlineEncodedBytes" to images.inlineEncodedImageBytes)
        report["loadedFontBytesBySha256"] = fontBytes.toSortedMap()
        check(fontLoads.get() == fontReleases.get() && !job.children.any { it.isActive }) { "可观察资源未归还" }
        check(usage.owners.values.sum() == 0 && usage.tasks == 0 && usage.retiringTasks == 0 &&
            usage.bitmapCount == 0 && images.encodedImageBytes == 0L && images.inlineEncodedImageBytes == 0L) {
            "关闭后仍有图片所有者、任务或受管数据"
        }
    }

    private suspend fun hotPage(reader: ReaderSession) {
        val target = reader.adjacent(1)
        val page = target?.let(reader::pageAt)
        if (target == null || page == null || target.chapterIndex != reader.currentChapterIndex) {
            report["hotPage"] = "unsupported：当前章没有已就绪下一页"; return
        }
        sample("hotPageCommit") { reader.commit(target); check(reader.currentPage === page) }
    }

    private suspend fun reflow(reader: ReaderSession) {
        val cfi = reader.readingCfi
        if (cfi == null) { report["reflow"] = "unsupported：没有原文CFI"; return }
        sample("reflowTarget") {
            reader.setEpubContentSize(size, measurer, CssReaderStyle(fontSize = 20f))
            ready(reader) { reader.currentPage != null && reader.readingCfi == cfi && reader.isCfiOnCurrentPage(cfi) }
        }
        check(reader.readingCfi == cfi && reader.isCfiOnCurrentPage(cfi)) { "重排原文CFI没有恢复" }
        report["reflowAnchor"] = mapOf("before" to cfi, "after" to reader.readingCfi, "onCurrentPage" to true)
        sample("reflowComplete") { complete(reader) }
        snapshot(reader)
    }

    private suspend fun coldChapter(reader: ReaderSession, prepared: Set<Int>, chapters: IntRange) {
        val target = chapters.firstOrNull { it !in prepared && abs(it - reader.currentChapterIndex) > 1 }
        if (target == null) { report["coldChapter"] = "unsupported：没有可证实未触及的非邻章"; return }
        check(target !in reader.cacheUsage.retainedChapters && reader.pageAt(PageTarget(target, 0)) == null)
        report["coldChapter"] = mapOf("index" to target, "fontSize" to 20, "potentiallyPreparedBefore" to prepared.sorted(), "basis" to "新会话此前只请求初始/长章和各自邻章；非邻章无预取入口")
        sample("coldChapterReady") { reader.jumpToChapter(target); ready(reader) { reader.currentChapterIndex == target && reader.currentPage != null } }
        sample("coldChapterComplete") { complete(reader) }
        snapshot(reader)
    }

    private suspend fun complete(reader: ReaderSession) {
        ready(reader) { reader.currentPage != null && !reader.currentChapterPending && reader.pageAt(PageTarget(reader.currentChapterIndex, null)) != null }
    }

    private fun snapshot(reader: ReaderSession) {
        val count = checkNotNull(reader.currentChapterPageCount)
        check(count > 0 && (0 until count).all { reader.pageAt(PageTarget(reader.currentChapterIndex, it)) != null })
        val pages = (0 until count).map { checkNotNull(reader.pageAt(PageTarget(reader.currentChapterIndex, it))) }
        val sourceHash = digest(pages.joinToString("") { it.sourceText }.encodeToByteArray())
        check(chapterSources.getOrPut(reader.currentChapterIndex) { sourceHash } == sourceHash) { "重排后的章节原文改变" }
        report["chapter${reader.currentChapterIndex}At${samples.size}"] = mapOf("count" to count,
            "sourceSha256" to sourceHash,
            "pageCfis" to pages.map { listOf(it.firstCfi, it.endCfi) })
    }

    private suspend fun ready(reader: ReaderSession, condition: () -> Boolean) = withTimeout(600_000) {
        while (!condition()) {
            check(!reader.currentChapterFailed && reader.navigationState !is ReaderNavigationState.Failed) { "章节准备失败" }
            delay(1)
        }
    }

    private suspend fun sample(name: String, action: suspend () -> Unit) {
        val start = System.nanoTime()
        action()
        val end = System.nanoTime()
        samples += mapOf("name" to name, "startNs" to start, "endNs" to end, "wallNs" to end - start)
    }

    private fun draw(page: ReaderPage) {
        Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
            val started = System.nanoTime()
            val cpuStart = if (cpu.isCurrentThreadCpuTimeSupported && cpu.isThreadCpuTimeEnabled) cpu.currentThreadCpuTime else null
            val paint = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(360f, 600f)) {
                drawRect(Color.White); drawReaderPage(page, paint)
            }
            val ended = System.nanoTime()
            samples += mapOf("name" to "rasterDraw", "startNs" to started, "endNs" to ended, "wallNs" to ended - started,
                "threadCpuNs" to cpuStart?.let { cpu.currentThreadCpuTime - it }, "cfi" to page.firstCfi,
                "definition" to "含paint准备的真实raster绘制CPU；不含Surface创建、窗口呈现或拖动")
        }
    }
}

private fun decode(bytes: ByteArray) = runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
private fun digest(file: File): String = file.inputStream().use { input ->
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    while (true) { val count = input.read(buffer); if (count < 0) break; hash.update(buffer, 0, count) }
    hash.digest().joinToString("") { "%02x".format(it) }
}
private fun runtimeClasspath(): Map<String, Any?> {
    val sources = listOf(EpubBook::class.java, ReaderSession::class.java, MacosSessionBenchmarkTest::class.java)
        .map { File(it.protectionDomain.codeSource.location.toURI()).canonicalFile }
    val configured = checkNotNull(System.getProperty("compose.epub.benchmark.classpath")) {
        "请通过run_macos_session_benchmark.py记录测试任务的实际类路径"
    }.split(File.pathSeparator).map { File(it).canonicalFile }
    check(configured.containsAll(sources)) { "执行类来源不在测试任务类路径中" }
    val worker = System.getProperty("java.class.path").split(File.pathSeparator).map(::File)
    return (configured + worker).distinct().associate { file -> file.absolutePath to
        if (file.isFile) digest(file) else file.walkTopDown().filter(File::isFile).sortedBy { it.path }
            .associate { it.relativeTo(file).invariantSeparatorsPath to digest(it) } }
}
