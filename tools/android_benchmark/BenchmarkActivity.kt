package dev.composeepub.demo

import android.content.ContentValues
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.MediaStore
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import dev.composeepub.compose.EpubReader
import dev.composeepub.demo.ui.*
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubSession
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okio.Path.Companion.toPath
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 只在隔离工程编译。使用正式纸面和翻页队列，所有输入均来自合成书。 */
class BenchmarkActivity : ComponentActivity() {
    private val frames = JSONArray()
    private val samples = JSONArray()
    private val paperLayerFrames = JSONArray()
    private class LayerEvent(val interval: Interval, val frameMillis: Long, val recordNanos: Long?)
    private val paperLayerEvents = mutableListOf<LayerEvent>()
    private val scrollBatches = JSONArray()
    private val scrollWindow = ScrollWindow()
    private var closedScrollWindow: JSONObject? = null

    private class ScrollWindow {
        var created = 0
        var released = 0
        var layers = 0
        var leases = 0
        var peakLayers = 0
        var peakLeases = 0

        fun observe(delta: Int, hasLease: Boolean) {
            if (delta > 0) created++ else released++
            layers += delta
            if (hasLease) leases += delta
            peakLayers = maxOf(peakLayers, layers)
            peakLeases = maxOf(peakLeases, leases)
        }

        fun snapshot(): JSONObject = JSONObject().put("created", created).put("released", released)
            .put("peakLayers", peakLayers).put("peakLeases", peakLeases)
            .put("endLayers", layers).put("endLeases", leases)
    }

    private val stages = JSONArray()
    private val textMeasurements = JSONArray()
    private val usage = JSONArray()
    private val pssSamples = JSONArray()
    private val memoryDiagnostics = JSONArray()
    private val scrollDiagnostics = JSONArray()
    private val frameThread = HandlerThread("EPUB 帧采集")
    private var collectingFrames = false
    @Volatile private var phase = ""
    @Volatile private var label = ""
    private var session by mutableStateOf<EpubSession?>(null)
    private var turn by mutableStateOf<PageTurn?>(null)
    private var options by mutableStateOf(ReaderPreferences(fontSizePx = 18f))
    private var status by mutableStateOf("准备采集")
    private var peak = 0L
    private var peakLabel = ""
    private var peakPhase = ""
    private var peakMemoryDiagnostic: JSONObject? = null
    private var closedReader: EpubSession? = null
    private val paperWorkNanos = mutableMapOf<String, Long>()
    private var pagePublication: Pair<Any, Long>? = null
    private fun recordUsage(reader: EpubSession, whenObserved: String) {
        val row = JSONArray().put(label).put(whenObserved)
        reader.benchmarkUsage().forEach { row.put(it) }
        usage.put(row)
    }

    private class Interval(val label: String, val phase: String, val start: Long, val sequence: Int, var end: Long = Long.MAX_VALUE)
    private val intervals = mutableListOf<Interval>()
    private val monitor = Window.OnFrameMetricsAvailableListener { _, frame, dropped ->
        // 回调可能晚于页面提交，按帧实际起始时间归属，避免把上一帧算给下一次操作。
        val stamp = frame.getMetric(FrameMetrics.VSYNC_TIMESTAMP)
        val interval = synchronized(intervals) { intervals.lastOrNull { stamp >= it.start && stamp < it.end } }
        if (interval != null) {
            if (interval.phase in LAYER_PHASES) {
                paperLayerFrames.put(JSONArray().put(frames.length()).put(interval.sequence).put(stamp / 1_000_000))
            }
            frames.put(JSONArray().put(interval.label).put(interval.phase)
                .put(frame.getMetric(FrameMetrics.TOTAL_DURATION)).put(frame.getMetric(FrameMetrics.DEADLINE))
                .put(frame.getMetric(FrameMetrics.FIRST_DRAW_FRAME)).put(dropped))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        frameThread.start()
        window.addOnFrameMetricsAvailableListener(monitor, Handler(frameThread.looper))
        collectingFrames = true
        setContent {
            val fonts = rememberReaderFontPlatform(useBundledFonts = true)
            val reader = session
            if (reader == null) Text(status) else EpubReader(reader, Modifier.fillMaxSize(), options, checkNotNull(turn))
            LaunchedEffect(Unit) {
                val engine = EpubEngine(fonts, cacheDir.absolutePath.toPath() / "images", { bytes ->
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }, ::decodeReaderImageAtWidth, ::planReaderImageDecode)
                collect(engine)
            }
        }
    }

    override fun onDestroy() {
        stopFrameCollection()
        super.onDestroy()
    }

    private fun stopFrameCollection() {
        if (!collectingFrames) return
        collectingFrames = false
        window.removeOnFrameMetricsAvailableListener(monitor)
        frameThread.quitSafely()
    }

    private suspend fun collect(engine: EpubEngine) = coroutineScope {
        val report = JSONObject(assets.open("benchmark/identity.json").bufferedReader().use { it.readText() })
        report.put("model", android.os.Build.MODEL).put("hz", display?.refreshRate)
            .put("os", android.os.Build.FINGERPRINT).put("viewport", windowManager.currentWindowMetrics.bounds.toShortString())
            .put("density", resources.displayMetrics.densityDpi)
            .put("samples", samples).put("frames", frames).put("resources", usage).put("stages", stages)
            .put("scrollDiagnostics", scrollDiagnostics).put("textMeasurements", textMeasurements)
            .put("memoryDiagnostics", memoryDiagnostics)
        BenchmarkEvents.record = { chapter, stage, time -> recordStage(label, phase, chapter, stage, time) }
        BenchmarkEvents.capture = ::captureFirstPagePhase
        val memory = launch {
            while (isActive) {
                recordPss(label, phase.ifBlank { "idle" })
                delay(250)
            }
        }
        recordPss("startup", "startup")
        try {
            for (name in listOf("mixed", "notes", "plain")) {
                val file = File(cacheDir, "$name.epub")
                withContext(Dispatchers.IO) {
                    assets.open("benchmark/" + file.name).use { input -> file.outputStream().use { input.copyTo(it) } }
                }
                repeat(21) { round ->
                    label = "$name-$round"
                    withTimeout(if (round == 20) 360_000L else 60_000L) { open(engine, file, round == 20) }
                }
            }
        } catch (cancel: CancellationException) {
            if (cancel !is TimeoutCancellationException) throw cancel
            report.put("error", "$label $phase 超时")
        } catch (error: Exception) {
            report.put("error", "$label $phase " + error.stackTraceToString())
        } finally {
            BenchmarkEvents.paperWork = null
            paperWorkNanos.clear()
            BenchmarkEvents.paperLayer = null
            BenchmarkEvents.paperWindow = null
            BenchmarkEvents.record = null
            BenchmarkEvents.capture = null
            pagePublication = null
            memory.cancelAndJoin()
            session = null
            phase = ""
        }
        stopFrameCollection()
        report.put("peakPssKiB", peak).put("peakPssLabel", peakLabel).put("peakPssPhase", peakPhase)
            .put("pssSamples", pssSamples).put("peakMemoryDiagnostic", peakMemoryDiagnostic ?: JSONObject.NULL)
        val name = "EPUB-perf-" + report.getString("source").take(8) + ".json"
        withContext(Dispatchers.IO) {
            frameThread.join()
            val events = JSONArray()
            for (event in paperLayerEvents) {
                events.put(JSONArray().put(event.interval.label).put(event.interval.phase).put(event.interval.sequence)
                    .put(event.frameMillis).put(event.recordNanos ?: JSONObject.NULL))
            }
            report.put("paperLayers", JSONObject().put("frames", paperLayerFrames).put("events", events)
                .put("scrollBatches", scrollBatches).put("scrollWindow", closedScrollWindow ?: JSONObject.NULL))
            save(name, report)
        }
        status = "采集完成 $name " + report.optString("error")
    }

    private suspend fun open(engine: EpubEngine, file: File, gestures: Boolean) {
        options = ReaderPreferences(fontSizePx = 18f)
        val started = start("open")
        engine.withBook(file.absolutePath.toPath()) { reader ->
            val controller = PageTurn(reader, this)
            turn = controller
            session = reader
            ready(observedPage = { reader.currentPage }) { reader.currentPage != null }
            finish(started)
            recordUsage(reader, "open")
            val page = reader.currentPage
            val cfi = checkNotNull(reader.readingCfi)
            val reflow = start("reflow")
            options = options.copy(fontSizePx = 20f)
            ready(observedPage = { reader.currentPage }) { reader.currentPage != null && reader.currentPage !== page }
            finish(reflow)
            recordUsage(reader, "reflow")
            check(reader.isCfiOnCurrentPage(cfi))
            if (gestures && file.name == "mixed.epub") interactions(reader, controller)
            if (gestures && file.name == "notes.epub") {
                // 在相距较远的章首立即向后翻。是否命中以输入当时的实际就绪状态为准。
                repeat(32) {
                    val chapter = if (it % 2 == 0) 4 else 1
                    reader.jumpToChapter(chapter)
                    snapshotFlow { reader.currentChapterIndex == chapter && reader.currentPageIndex == 0 }.first { it }
                    controller.reset()
                    turnOnce(reader, controller, -1)
                }
                scrollAcrossChapters(reader)
            }
            controller.reset()
            closedReader = reader
            session = null
            withFrameNanos { }
        }
        recordUsage(checkNotNull(closedReader), "closed")
        closedReader = null
        turn = null
        pagePublication = null
        awaitPaperFrame()
        if (BenchmarkEvents.paperWindow != null) {
            BenchmarkEvents.paperWindow = null
            closedScrollWindow = scrollWindow.snapshot()
        }
        recordPss(label, "closed")
        recordMemoryDiagnostic(label, "immediate")
        delay(250)
        recordMemoryDiagnostic(label, "250ms")
        delay(750)
        recordMemoryDiagnostic(label, "1000ms")
    }

    private suspend fun recordPss(observedLabel: String, observedPhase: String) {
        val peakAtStart = peak
        var diagnostic: JSONObject? = null
        val value = withContext(Dispatchers.IO) {
            val gcBefore = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull()
            val pssKiB = Debug.getPss()
            if (pssKiB > peakAtStart) {
                // 同线程相邻观察值，堆分配量与进程 PSS 的统计口径不同。
                val runtime = Runtime.getRuntime()
                val javaHeap = runtime.totalMemory() - runtime.freeMemory()
                val nativeHeap = Debug.getNativeHeapAllocatedSize()
                val gcAfter = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull()
                diagnostic = JSONObject().put("label", observedLabel).put("phase", observedPhase)
                    .put("pssKiB", pssKiB).put("javaHeapUsedBytes", javaHeap)
                    .put("nativeHeapAllocatedBytes", nativeHeap)
                    .put("gcCountBefore", gcBefore ?: JSONObject.NULL).put("gcCountAfter", gcAfter ?: JSONObject.NULL)
            }
            pssKiB
        }
        val sampleIndex = pssSamples.length()
        pssSamples.put(JSONArray().put(observedLabel).put(observedPhase).put(value))
        if (value > peak) {
            peak = value
            peakLabel = observedLabel
            peakPhase = observedPhase
            peakMemoryDiagnostic = checkNotNull(diagnostic).put("sampleIndex", sampleIndex)
        }
    }

    private suspend fun recordMemoryDiagnostic(observedLabel: String, point: String) {
        val pssKiB = withContext(Dispatchers.IO) { Debug.getPss() }
        val runtime = Runtime.getRuntime()
        memoryDiagnostics.put(JSONObject()
            .put("label", observedLabel)
            .put("point", point)
            .put("pssKiB", pssKiB)
            .put("javaHeapUsedBytes", runtime.totalMemory() - runtime.freeMemory())
            .put("nativeHeapAllocatedBytes", Debug.getNativeHeapAllocatedSize())
            .put("gcCount", Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull()))
    }

    private suspend fun interactions(reader: EpubSession, controller: PageTurn) {
        ready { (reader.currentChapterPageCount ?: 0) > 1 }
        repeat(40) { turnOnce(reader, controller, if (it % 2 == 0) 1 else -1) }
        reader.commit(PageTarget(0, null))
        val next = PageTarget(1, 0)
        reader.prepareTarget(next)
        ready { reader.adjacent(1) == next && reader.pageAt(next) != null }
        repeat(40) { turnOnce(reader, controller, if (it % 2 == 0) 1 else -1) }
    }

    private suspend fun scrollAcrossChapters(reader: EpubSession) {
        val lastPage = PageTarget(0, null)
        val nextChapter = 1
        scrollReady(reader, "分页模式章尾") {
            reader.currentChapterIndex == 0 && reader.adjacent(1)?.chapterIndex == nextChapter
        }
        BenchmarkEvents.paperWindow = scrollWindow::observe
        options = options.copy(readingLayoutMode = ReadingLayoutMode.ContinuousScroll)
        // 纸面尺寸可能随模式变化。先等本章末页和初次回位，再请求邻章。
        scrollReady(reader, "连续滚动初次回位") {
            reader.readingLayoutMode == ReadingLayoutMode.ContinuousScroll &&
                reader.currentChapterIndex == 0 && reader.pageAt(lastPage) != null && reader.scrollRestorePosition == null
        }
        // 以已完整发布的首章页数定位，给反向手势留出一页，避开两章交界处的落点歧义。
        val pageCount = checkNotNull(reader.currentChapterPageCount)
        check(pageCount >= 2) { "连续滚动基准的首章至少需要两页，实际为 $pageCount" }
        val startPage = PageTarget(0, pageCount - 2)
        awaitScrollNeighbour(reader, nextChapter)
        reader.commit(startPage)
        scrollReady(reader, "首章倒数第二页可滚动回位") {
            reader.currentChapterIndex == 0 && reader.currentPage != null &&
                reader.currentPage === reader.pageAt(startPage) && reader.scrollRestorePosition == null
        }
        // 回位会更新可见章和缓存保护范围，必须在回位后按当前纸面复核邻章。
        awaitScrollNeighbour(reader, nextChapter)
        recordScrollProgress(reader, 0, 0, true)
        measureScroll(reader, nextChapter)
    }

    private suspend fun awaitScrollNeighbour(reader: EpubSession, nextChapter: Int) {
        reader.prepareScrollChapter(nextChapter)
        scrollReady(reader, "第二章可滚范围至少一屏") {
            val viewport = reader.currentPage?.viewportHeight ?: return@scrollReady false
            reader.publishedScrollHeight(nextChapter) > viewport
        }
    }

    private suspend fun measureScroll(reader: EpubSession, nextChapter: Int) {
        val started = start("scroll")
        var crossed = false
        val observe = { crossed = crossed || reader.currentChapterIndex == nextChapter }
        repeat(4) { batch ->
            val direction = if (batch % 2 == 0) 1 else -1
            val firstEventIndex = paperLayerEvents.size
            var handled = 0
            repeat(6) {
                handled += swipe(direction, observe)
                reader.flushScrollPosition()
                observe()
            }
            val settled = settleScroll(reader, observe)
            scrollBatches.put(JSONArray().put(direction).put(firstEventIndex).put(paperLayerEvents.size))
            recordScrollProgress(reader, direction, handled, settled)
        }
        samples.put(JSONArray().put(label).put("crossed").put(if (crossed) 1 else 0))
        finish(started)
    }

    private fun EpubSession.publishedScrollHeight(chapter: Int): Double =
        scrollPages.asSequence().filter { it.chapterIndex == chapter }.sumOf { it.segment.extent.toDouble() }

    private fun recordScrollProgress(reader: EpubSession, direction: Int, handled: Int, settled: Boolean) {
        scrollDiagnostics.put(JSONObject().put("label", label).put("direction", direction)
            .put("handledTouchEvents", handled).put("settled", settled)
            .put("chapter", reader.currentChapterIndex).put("page", reader.currentPageIndex)
            .put("cfi", reader.readingCfi).put("nextChapterExtent", reader.publishedScrollHeight(1)))
    }

    private suspend fun settleScroll(reader: EpubSession, observe: () -> Unit): Boolean {
        val settled = withTimeoutOrNull(3_000L) {
            var previous = reader.readingCfi
            var stableSince = SystemClock.uptimeMillis()
            while (SystemClock.uptimeMillis() - stableSince < 300L) {
                withFrameNanos { }
                observe()
                val current = reader.readingCfi
                if (current != previous) {
                    previous = current
                    stableSince = SystemClock.uptimeMillis()
                }
            }
            true
        }
        reader.flushScrollPosition()
        observe()
        return settled == true
    }

    private suspend fun scrollReady(reader: EpubSession, step: String, condition: () -> Boolean) {
        var waiting = "等待状态"
        val settled = withTimeoutOrNull(30_000L) {
            do {
                waiting = "等待状态"
                snapshotFlow(condition).first { it }
                waiting = "等待纸面提交"
                awaitPaperFrame()
            } while (!condition())
            true
        }
        check(settled == true) {
            val nextSlices = reader.scrollPages.count { it.chapterIndex == 1 }
            "滚动准备「$step」$waiting 超时。模式=${reader.readingLayoutMode}，" +
                "当前章页=${reader.currentChapterIndex}/${reader.currentPageIndex}，回位=${reader.scrollRestorePosition}，" +
                "首章末页就绪=${reader.pageAt(PageTarget(0, null)) != null}，次章切片=$nextSlices，" +
                "次章已发布高度=${reader.publishedScrollHeight(1)}，" +
                "次章失败=${reader.failed(PageTarget(1, 0))}，导航=${reader.navigationState}"
        }
    }

    private suspend fun turnOnce(reader: EpubSession, controller: PageTurn, direction: Int) {
        val target = checkNotNull(reader.adjacent(direction))
        val kind = when {
            target.chapterIndex == reader.currentChapterIndex -> "turn"
            reader.pageAt(target) == null -> "miss"
            else -> "hit"
        }
        controller.startDrag()
        controller.dragBy(-direction * .32f)
        val started = start(kind)
        controller.endDrag(true)
        check(controller.offset != 0f || controller.waiting || reader.pageAt(target) === reader.currentPage || kind == "miss")
        if (kind == "miss") {
            snapshotFlow { reader.pageAt(target) != null || reader.failed(target) }.first { it }
            check(!reader.failed(target))
            samples.put(JSONArray().put(label).put("wait").put(System.nanoTime() - started))
        }
        ready { reader.currentChapterIndex == target.chapterIndex && reader.currentPage != null &&
            reader.pageAt(target) === reader.currentPage && controller.offset == 0f }
        finish(started)
    }

    private suspend fun swipe(direction: Int, observe: () -> Unit): Int {
        val view = window.decorView
        val pointer = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
        val coordinate = MotionEvent.PointerCoords().apply {
            x = view.width / 2f
            size = 1f
        }
        val pointers = arrayOf(pointer)
        val coordinates = arrayOf(coordinate)
        val start = SystemClock.uptimeMillis()
        var handled = 0
        for (i in 0..24) {
            withFrameNanos { }
            val action = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                24 -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            coordinate.y = view.height * (.5f + direction * (.32f - i * .64f / 24))
            coordinate.pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 1, pointers, coordinates,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try {
                if (dispatchTouchEvent(event)) handled++
            } finally { event.recycle() }
            observe()
        }
        delay(120)
        return handled
    }

    private fun start(name: String): Long {
        phase = name
        pagePublication = null
        val interval = synchronized(intervals) {
            Interval(label, name, System.nanoTime(), intervals.size).also(intervals::add)
        }
        if (name == "open" || name == "reflow") {
            paperWorkNanos["paperPrepare"] = 0L
            paperWorkNanos["paperRecord"] = 0L
            BenchmarkEvents.paperWork = { stage, nanos ->
                paperWorkNanos[stage] = paperWorkNanos.getValue(stage) + nanos
            }
        }
        if (name in LAYER_PHASES) {
            val view = window.decorView
            BenchmarkEvents.paperLayer = { recordNanos ->
                // drawingTime 与 FrameMetrics 的实际 VSYNC 同源，按毫秒关联，不读取回调到达时间。
                paperLayerEvents.add(LayerEvent(interval, view.drawingTime, recordNanos))
            }
        }
        return interval.start
    }

    private fun captureFirstPagePhase(): BenchmarkPhaseRecorder? {
        val round = label
        val action = phase
        if (action != "open" && action != "reflow") return null
        return BenchmarkPhaseRecorder(
            { chapter, stage, time -> recordStage(round, action, chapter, stage, time) },
            { chapter, calls, nanos ->
                val row = JSONArray().put(round).put(action).put(chapter).put(calls).put(nanos)
                synchronized(textMeasurements) { textMeasurements.put(row) }
            },
            { page ->
                // 发布与等待界面均在调用方界面协程，仅关联同一轮的同一个已公开页对象。
                if (label == round && phase == action && pagePublication?.first !== page) {
                    pagePublication = page to System.nanoTime()
                }
            },
        )
    }

    private fun recordStage(round: String, action: String, chapter: Int, stage: String, time: Long) {
        val row = JSONArray().put(round).put(action).put(chapter).put(stage).put(time)
        synchronized(stages) { stages.put(row) }
    }

    private suspend fun ready(observedPage: (() -> Any?)? = null, condition: () -> Boolean) {
        snapshotFlow(condition).first { it }
        val observedAt = if (observedPage == null) 0L else System.nanoTime()
        val page = observedPage?.invoke()
        val publication = pagePublication
        if (observedPage != null && publication != null && publication.first === page) {
            recordStage(label, phase, 0, "publishToReady", observedAt - publication.second)
        }
        val frameAt = awaitPaperFrame(measureFrame = observedPage != null)
        if (observedPage != null) {
            val committedAt = System.nanoTime()
            recordStage(label, phase, 0, "readyToPaperCommit", committedAt - observedAt)
            recordStage(label, phase, 0, "readyToFrame", frameAt - observedAt)
            recordStage(label, phase, 0, "frameToCommit", committedAt - frameAt)
        }
    }

    private suspend fun awaitPaperFrame(measureFrame: Boolean = false): Long {
        // 在帧回调实际执行时取样，和就绪、提交完成使用同一单调时钟。
        val frameAt = withFrameNanos { if (measureFrame) System.nanoTime() else 0L }
        val committed = CompletableDeferred<Unit>()
        val view = window.decorView
        view.viewTreeObserver.registerFrameCommitCallback { committed.complete(Unit) }
        view.invalidate()
        committed.await()
        return frameAt
    }

    private fun finish(started: Long) {
        val end = System.nanoTime()
        BenchmarkEvents.paperLayer = null
        synchronized(intervals) { intervals.last().end = end }
        samples.put(JSONArray().put(label).put(phase).put(end - started))
        if (paperWorkNanos.isNotEmpty()) {
            BenchmarkEvents.paperWork = null
            for ((stage, nanos) in paperWorkNanos) recordStage(label, phase, 0, stage, nanos)
            paperWorkNanos.clear()
        }
        phase = ""
    }

    private fun save(name: String, report: JSONObject) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/EPUB-performance")
        }
        val uri = checkNotNull(contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        checkNotNull(contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(report.toString()) }
    }
}

private val LAYER_PHASES = setOf("turn", "hit", "miss", "scroll")
