package dev.composeepub.demo

import android.content.ContentValues
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.view.FrameMetrics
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
    private val stages = JSONArray()
    private val usage = JSONArray()
    @Volatile private var phase = ""
    @Volatile private var label = ""
    private var session by mutableStateOf<EpubSession?>(null)
    private var turn by mutableStateOf<PageTurn?>(null)
    private var options by mutableStateOf(ReaderPreferences(fontSizePx = 18f))
    private var status by mutableStateOf("准备采集")
    private var peak = 0L
    private var closedReader: EpubSession? = null
    private fun recordUsage(reader: EpubSession, whenObserved: String) {
        val row = JSONArray().put(label).put(whenObserved)
        reader.benchmarkUsage().forEach { row.put(it) }
        usage.put(row)
    }

    private class Interval(val label: String, val phase: String, val start: Long, var end: Long = Long.MAX_VALUE)
    private val intervals = mutableListOf<Interval>()
    private val monitor = Window.OnFrameMetricsAvailableListener { _, frame, dropped ->
        // 回调可能晚于页面提交，按帧实际起始时间归属，避免把上一帧算给下一次操作。
        val stamp = frame.getMetric(FrameMetrics.VSYNC_TIMESTAMP)
        val interval = intervals.lastOrNull { stamp >= it.start && stamp < it.end }
        if (interval != null) frames.put(JSONArray().put(interval.label).put(interval.phase)
            .put(frame.getMetric(FrameMetrics.TOTAL_DURATION)).put(frame.getMetric(FrameMetrics.DEADLINE))
            .put(frame.getMetric(FrameMetrics.FIRST_DRAW_FRAME)).put(dropped))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.addOnFrameMetricsAvailableListener(monitor, Handler(Looper.getMainLooper()))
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
        window.removeOnFrameMetricsAvailableListener(monitor)
        super.onDestroy()
    }

    private suspend fun collect(engine: EpubEngine) = coroutineScope {
        val report = JSONObject(assets.open("benchmark/identity.json").bufferedReader().use { it.readText() })
        report.put("model", android.os.Build.MODEL).put("hz", display?.refreshRate)
            .put("os", android.os.Build.FINGERPRINT).put("viewport", windowManager.currentWindowMetrics.bounds.toShortString())
            .put("density", resources.displayMetrics.densityDpi)
            .put("samples", samples).put("frames", frames).put("resources", usage).put("stages", stages)
        BenchmarkEvents.record = { chapter, stage, time ->
            val row = JSONArray().put(label).put(phase).put(chapter).put(stage).put(time)
            synchronized(stages) { stages.put(row) }
        }
        val memory = launch {
            while (isActive) {
                peak = maxOf(peak, withContext(Dispatchers.IO) { Debug.getPss() })
                delay(250)
            }
        }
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
            BenchmarkEvents.record = null
            memory.cancelAndJoin()
            session = null
            phase = ""
        }
        window.removeOnFrameMetricsAvailableListener(monitor)
        report.put("peakPssKiB", peak)
        val name = "EPUB-perf-" + report.getString("source").take(8) + ".json"
        withContext(Dispatchers.IO) { save(name, report) }
        status = "采集完成 $name " + report.optString("error")
    }

    private suspend fun open(engine: EpubEngine, file: File, gestures: Boolean) {
        options = ReaderPreferences(fontSizePx = 18f)
        val started = start("open")
        engine.withBook(file.absolutePath.toPath()) { reader ->
            val controller = PageTurn(reader, this)
            turn = controller
            session = reader
            ready { reader.currentPage != null }
            finish(started)
            recordUsage(reader, "open")
            val page = reader.currentPage
            val cfi = checkNotNull(reader.readingCfi)
            val reflow = start("reflow")
            options = options.copy(fontSizePx = 20f)
            ready { reader.currentPage != null && reader.currentPage !== page }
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
    }

    private suspend fun interactions(reader: EpubSession, controller: PageTurn) {
        ready { (reader.currentChapterPageCount ?: 0) > 1 }
        repeat(40) { turnOnce(reader, controller, if (it % 2 == 0) 1 else -1) }
        reader.commit(PageTarget(0, null))
        ready { reader.adjacent(1)?.chapterIndex == 1 }
        repeat(40) { turnOnce(reader, controller, if (it % 2 == 0) 1 else -1) }
    }

    private suspend fun scrollAcrossChapters(reader: EpubSession) {
        ready { reader.currentChapterIndex == 0 && reader.adjacent(1)?.chapterIndex == 1 }
        options = options.copy(readingLayoutMode = ReadingLayoutMode.ContinuousScroll)
        // 切换模式会重新分页。固定延时可能让慢设备在恢复完成前就消耗整组手势。
        ready {
            reader.readingLayoutMode == ReadingLayoutMode.ContinuousScroll &&
                reader.currentPage != null && reader.pageAt(PageTarget(0, null)) != null &&
                reader.pageAt(PageTarget(1, null)) != null && reader.scrollRestorePosition == null
        }
        reader.commit(PageTarget(0, null))
        ready { reader.scrollRestorePosition == null && reader.currentChapterIndex == 0 }
        val started = start("scroll")
        // 从第一章末页向后滚入第二章再回滚，避免在中央来回刷同几行。
        val startChapter = reader.currentChapterIndex
        var crossed = false
        repeat(24) {
            swipe(if (it % 12 < 6) 1 else -1)
            reader.flushScrollPosition()
            crossed = crossed || reader.currentChapterIndex != startChapter
        }
        samples.put(JSONArray().put(label).put("crossed").put(if (crossed) 1 else 0))
        finish(started)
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

    private suspend fun swipe(direction: Int) {
        val view = window.decorView
        val start = SystemClock.uptimeMillis()
        for (i in 0..24) {
            withFrameNanos { }
            val action = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                24 -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val y = view.height * (.5f + direction * (.32f - i * .64f / 24))
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, view.width / 2f, y, 0)
            try { dispatchTouchEvent(event) } finally { event.recycle() }
        }
        delay(120)
    }

    private fun start(name: String): Long {
        phase = name
        return System.nanoTime().also { intervals.add(Interval(label, name, it)) }
    }

    private suspend fun ready(condition: () -> Boolean) {
        snapshotFlow(condition).first { it }
        withFrameNanos { }
        val committed = CompletableDeferred<Unit>()
        val view = window.decorView
        view.viewTreeObserver.registerFrameCommitCallback { committed.complete(Unit) }
        view.invalidate()
        committed.await()
    }

    private fun finish(started: Long) {
        val end = System.nanoTime()
        intervals.last().end = end
        samples.put(JSONArray().put(label).put(phase).put(end - started))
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
