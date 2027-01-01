"""仅为独立基准工程添加观察点。遇到未知代码结构应停止构建。"""
from pathlib import Path
import re


TEXT_MEASURE_FILES = ("ParagraphLayout", "SpacedParagraph", "CjkJustification", "TextLineMetrics", "VerticalParagraphLayout")
KOTLIN_MEASURE_TOKENS = re.compile(
    r'''""".*?"""|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|/\*.*?\*/|//[^\n]*|\b(?:measurer|probes)\.measure\(|[()]''',
    re.S,
)


def split_once(source, marker):
    if source.count(marker) != 1:
        raise ValueError(f"采集位置不唯一 {marker}")
    return source.split(marker)


def replace_once(source, marker, value):
    before, after = split_once(source, marker)
    return before + value + after


def insert(source, marker, value):
    return replace_once(source, marker, value + marker)


def instrument(project: Path, engine="epubflux-engine", package="dev.epubflux"):
    source_sets = project / engine / "src"
    package_dir = Path(*package.split("."))
    root = source_sets / "commonMain/kotlin" / package_dir
    session = root / "ui/ReaderSession.kt"
    code = session.read_text()
    code = insert(code, "    internal val cacheUsage:", '''
    fun benchmarkUsage(): LongArray {
        val images = imageOwnershipUsage
        return longArrayOf(cacheUsage.estimatedBytes, images?.estimatedBitmapBytes ?: 0L,
            (images?.tasks ?: 0).toLong(), (images?.owners?.values?.sum() ?: 0).toLong(),
            if (fontResourcesClosed) fonts.benchmarkBytes() else
                readyEstimates().values.flatMap { it.fontBytes.entries }.distinctBy { it.key }.sumOf { it.value }, (imageResources?.encodedImageBytes ?: 0L) +
                (imageResources?.inlineEncodedImageBytes ?: 0L))
    }

''')
    code = instrument_preparation(instrument_pagination(code))
    session.write_text(code + '''
private class BenchmarkClock(val index: Int) {
    private var mark = kotlin.time.TimeSource.Monotonic.markNow()
    fun sample(stage: String) {
        BenchmarkEvents.record?.invoke(index, stage, mark.elapsedNow().inWholeNanoseconds)
        mark = kotlin.time.TimeSource.Monotonic.markNow()
    }
}

object BenchmarkEvents {
    var paperLayer: ((Long?) -> Unit)? = null
    var paperWindow: ((Int, Boolean) -> Unit)? = null
    var paperWork: ((String, Long) -> Unit)? = null
    var record: ((Int, String, Long) -> Unit)? = null
    var capture: (() -> BenchmarkPhaseRecorder?)? = null
}

class BenchmarkPhaseRecorder(
    val stage: (Int, String, Long) -> Unit,
    val textMeasure: (Int, Int, Long) -> Unit,
    val pagePublished: (Any) -> Unit,
)

internal class BenchmarkFirstPage(private val index: Int) {
    private val recorder = if (index == 0) BenchmarkEvents.capture?.invoke() else null
    private var stableAt: kotlin.time.TimeMark? = null
    private var published = false
    private var calls = 0
    private var wallNanos = 0L
    var measuring = false
        private set

    fun startText() { measuring = recorder != null }

    fun recordText(nanos: Long) {
        calls++
        wallNanos += nanos
    }

    fun firstStable() {
        measuring = false
        if (recorder != null) stableAt = kotlin.time.TimeSource.Monotonic.markNow()
    }

    fun reportText() { recorder?.textMeasure?.invoke(index, calls, wallNanos) }

    fun permit(stage: String, started: kotlin.time.TimeMark) {
        recorder?.stage?.invoke(index, stage, started.elapsedNow().inWholeNanoseconds)
    }

    fun published(page: ReaderPage?) {
        if (page != null) recorder?.pagePublished?.invoke(page)
        val stable = stableAt ?: return
        if (published) return
        published = true
        recorder?.stage?.invoke(index, "firstStableToPublish", stable.elapsedNow().inWholeNanoseconds)
    }
}
''')
    fonts = root / "ui/BookFonts.kt"
    fonts.write_text(insert(fonts.read_text(), "    private val loaded = mutableMapOf<FontSourceKey, FontSource>()",
                            "    fun benchmarkBytes(): Long = loaded.values.sumOf { it.bytes }\n"))
    instrument_text_measurements(source_sets, root)
    paper = project / "epub-compose/src/commonMain/kotlin" / package_dir / "ui/ReaderPaper.kt"
    paper.write_text(instrument_paper_layers(paper.read_text()))


def instrument_paper_layers(source):
    before, layers = split_once(source, "internal class PaperLayers(")
    layers, after = split_once(layers, "internal fun rememberPaperLayers(")
    # 只统计组合线程实际执行的配色准备，不把后台预取计入界面耗时。
    before = replace_once(before, "recent.remove(page) ?: prepareReaderPagePaint(page, palette, safeBounds)",
                          '''recent.remove(page) ?: run {
            val work = BenchmarkEvents.paperWork
            val started = work?.let { kotlin.time.TimeSource.Monotonic.markNow() }
            val result = prepareReaderPagePaint(page, palette, safeBounds)
            if (started != null) work("paperPrepare", started.elapsedNow().inWholeNanoseconds)
            result
        }''')
    # 构造时绑定观察者，离开分页模式才释放的旧层不归入滚动窗口。
    layers = insert(layers, "    private val recent = linkedMapOf<ReaderPage, Entry>()",
                    "    private val windowObserver = BenchmarkEvents.paperWindow\n")
    entry = "Entry(layer, scope.size, origin, reader.retainPresentedPages(listOf(page)))"
    layers = replace_once(layers, entry, entry + ".also { windowObserver?.invoke(1, it.images != null) }")
    layers = replace_once(layers, "        entry.images?.close()",
                          "        entry.images?.close()\n        windowObserver?.invoke(-1, entry.images != null)")
    layers = insert(layers, "        val cached = recent.remove(page)",
                    "        val layerObserver = BenchmarkEvents.paperLayer\n")
    layers = insert(layers, "            layer.record(",
                    """            val work = BenchmarkEvents.paperWork
            val recordStart = if (layerObserver != null || work != null) kotlin.time.TimeSource.Monotonic.markNow() else null
""")
    layers = insert(layers, "            Entry(layer, scope.size, origin,",
                    """            if (recordStart != null) {
                val nanos = recordStart.elapsedNow().inWholeNanoseconds
                layerObserver?.invoke(nanos)
                work?.invoke("paperRecord", nanos)
            }
""")
    layers = insert(layers, "        scope.drawLayer(entry.layer)",
                    "        if (entry === cached) layerObserver?.invoke(null)\n")
    return before + "internal class PaperLayers(" + layers + "internal fun rememberPaperLayers(" + after


def instrument_pagination(code):
    code = insert(code, "            val leaseContext = currentCoroutineContext()",
                  "            val chapterTimer = BenchmarkClock(index)\n")
    code = insert(code, "            val prepared = withContext(Dispatchers.IO) {",
                  '            chapterTimer.sample("prepare")\n')
    code = insert(code, "            val meter = ChapterPayloadMeter(",
                  '            chapterTimer.sample("images")\n')
    code = instrument_first_page_pipeline(code)
    # 首次非空稳定页已经产出，即使通道繁忙或只有最终批次，也只计一次。
    buffer = "            val pending = ReaderStablePageBuffer("
    if buffer not in code:
        buffer = "            var pending = mutableListOf<ReaderPage>()"
    code = insert(code, buffer,
                  "            val pageTimer = BenchmarkClock(index)\n            var firstPageMeasured = false\n"
                  "            benchmark.startText()\n")
    callback = "                onStablePages = { added, complete ->"
    return replace_once(code, callback, callback + '''
                    if (!firstPageMeasured && added.isNotEmpty()) {
                        firstPageMeasured = true
                        benchmark.firstStable()
                        pageTimer.sample("firstPage")
                        benchmark.reportText()
                    }''')


def instrument_first_page_pipeline(code):
    code = insert(code, "            producer = launch(Dispatchers.IO) {",
                  "            val benchmark = BenchmarkFirstPage(index)\n")
    pattern = r"try \{ producePages\(hints, request, preparation, prepared\?\.images, updates(, resume)?\) \}"
    code, found = re.subn(pattern, r"try {\n                    withBenchmarkTextTiming(benchmark) {\n"
                          r"                        producePages(hints, request, preparation, prepared?.images, updates\1, benchmark = benchmark)\n"
                          r"                    }\n                }", code)
    if found != 1:
        raise ValueError("首次稳定页生产调用不唯一")
    prefix, producer = split_once(code, "    private suspend fun producePages(")
    producer = insert(producer, "    ) {\n        val (chapter, styled, coordinates, lease) = preparation",
                      "        benchmark: BenchmarkFirstPage,\n")
    producer = replace_once(producer, ", pageBreaks)", ", pageBreaks, benchmark = benchmark)")
    if "        rendering.acquire(owner, priority)" in producer:
        marker = "        rendering.acquire(owner, priority)\n        val finalBatch = try {"
        producer = replace_once(producer, marker, "        val permitStart = kotlin.time.TimeSource.Monotonic.markNow()\n"
                                + marker + '\n            benchmark.permit("renderPermitWait", permitStart)')
    else:
        marker = "        val finalBatch = worker.withLock {\n            val context = currentCoroutineContext()"
        producer = replace_once(producer, marker, "        val permitStart = kotlin.time.TimeSource.Monotonic.markNow()\n"
                                + marker + '\n            benchmark.permit("paginationWorkerWait", permitStart)')
    prefix = replace_once(prefix, "\n)\nprivate data class ChapterPageBatch(",
                          "\n    val benchmark: BenchmarkFirstPage,\n)\nprivate data class ChapterPageBatch(")
    pre_delivery, delivery = split_once(prefix, "    private suspend fun deliverChapter(")
    delivery, post_delivery = split_once(delivery, "    private suspend fun priorityPage(")
    delivery, found = re.subn(r"(?m)^([ ]+)acceptPages\(index, result\)$",
                               r"\g<0>\n\1batch.content.benchmark.published(currentPage?.takeIf { it.spineIndex == index })",
                               delivery)
    if found not in (1, 2):
        raise ValueError("会话发布首次稳定页的位置未知")
    return (pre_delivery + "    private suspend fun deliverChapter(" + delivery + "    private suspend fun priorityPage("
            + post_delivery + "    private suspend fun producePages(" + producer)


def instrument_text_measurements(source_sets, root):
    uses_text_style_cache = False
    for name in TEXT_MEASURE_FILES:
        path = root / "layout" / f"{name}.kt"
        source = path.read_text()
        source, found = re.subn(r"withTextStyleCache(\s*\{\s*(?:measurer|probes)\.measure\()",
                               r"withBenchmarkTextMeasurement\1", source)
        if found:
            uses_text_style_cache = True
        else:
            source, found = wrap_direct_measurements(source)
        if not found:
            raise ValueError(f"缺少同步文字测量调用 {name}")
        path.write_text(source)
    package_dir = root.relative_to(source_sets / "commonMain/kotlin")
    package = ".".join(package_dir.parts)
    header = f"package {package}.layout\n\nimport {package}.ui.BenchmarkFirstPage\n"
    helper = header + '''

internal expect fun activeBenchmarkTextTiming(): BenchmarkFirstPage?
internal expect suspend fun <T> withBenchmarkTextTiming(timing: BenchmarkFirstPage, block: suspend () -> T): T

internal inline fun <T> benchmarkTextMeasurement(block: () -> T): T {
    val timing = activeBenchmarkTextTiming()
    return if (timing == null || !timing.measuring) block() else {
        // 这里只包围同步 TextMeasurer 调用；不跨挂起点累计，也不报称原生缓存未命中次数。
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        try { block() } finally { timing.recordText(started.elapsedNow().inWholeNanoseconds) }
    }
}
'''
    if uses_text_style_cache:
        helper += '''
internal inline fun <T> withBenchmarkTextMeasurement(block: () -> T): T =
    withTextStyleCache { benchmarkTextMeasurement(block) }
'''
    (root / "layout/BenchmarkTextMeasurement.kt").write_text(helper)
    for target in ("androidMain", "desktopMain", "iosMain"):
        path = source_sets / target / "kotlin" / package_dir
        path = path / f"layout/BenchmarkTextMeasurement.{target.removesuffix('Main')}.kt"
        path.parent.mkdir(parents=True, exist_ok=True)
        if target == "androidMain":
            actual = '''import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext

private val benchmarkThreadTiming = ThreadLocal<BenchmarkFirstPage?>()

internal actual fun activeBenchmarkTextTiming(): BenchmarkFirstPage? = benchmarkThreadTiming.get()

internal actual suspend fun <T> withBenchmarkTextTiming(timing: BenchmarkFirstPage, block: suspend () -> T): T =
    withContext(benchmarkThreadTiming.asContextElement(timing)) { block() }
'''
        else:
            actual = '''
internal actual fun activeBenchmarkTextTiming(): BenchmarkFirstPage? = null
internal actual suspend fun <T> withBenchmarkTextTiming(timing: BenchmarkFirstPage, block: suspend () -> T): T = block()
'''
        path.write_text(header + actual)
    session = root / "ui/ReaderSession.kt"
    session.write_text(insert(session.read_text(), f"import {package}.layout.ReaderPage\n",
                              f"import {package}.layout.withBenchmarkTextTiming\n"))


def wrap_direct_measurements(source):
    """旧基线在同步调用外没有样式缓存锁。按括号边界包裹原调用。"""
    calls = []
    depth = 0
    for token in KOTLIN_MEASURE_TOKENS.finditer(source):
        value = token[0]
        if value in ("measurer.measure(", "probes.measure("):
            if depth == 0:
                start = token.start()
            depth += 1
        elif depth and value == "(":
            depth += 1
        elif depth and value == ")":
            depth -= 1
            if depth == 0:
                calls.append((start, token.end()))
    if depth:
        raise ValueError("旧基线文字测量调用缺少结束括号")
    for start, end in reversed(calls):
        source = source[:start] + "benchmarkTextMeasurement { " + source[start:end] + " }" + source[end:]
    return source, len(calls)


def instrument_preparation(code):
    marker = "    private suspend fun prepareChapterResources("
    prefix, body = split_once(code, marker)
    body = insert(body, "        val context = currentCoroutineContext()",
                  "        val timer = BenchmarkClock(index)\n")
    body = insert(body, "        val loadResource: (String) -> ByteArray? = { context.ensureActive(); book.readResource(it) }",
                  '        timer.sample("xhtml")\n')
    # 新版把样式和坐标准备提取到搜索也调用的函数，只在分页路径传入计时器。
    cached_preparation = "        val prepared = cached ?: run {"
    shared = "    private fun prepareDisplayChapter(" in prefix
    if shared:
        body = insert(body, "        val options = ChapterStyleOptions(request.readerStyle, viewport, author)",
                      '        timer.sample("sheets")\n')
        prefix = insert(prefix, "checkCancellation: () -> Unit,\n    ): PreparedChapter {",
                        "timer: BenchmarkClock? = null, ")
        body = replace_once(body, "prepareDisplayChapter(chapter, options) {",
                            "prepareDisplayChapter(chapter, options, timer) {")
        prefix = insert(prefix, "        val coordinates = ChapterTextCoordinates.prepareWithCancellation(document,",
                        '        timer?.sample("cascade")\n')
    else:
        body = insert(body, "        val style = request.readerStyle", '        timer.sample("sheets")\n')
        coordinates = ("            val coordinates = ChapterTextCoordinates.prepareWithCancellation("
                       if cached_preparation in body else
                       "        val coordinates = reusable?.coordinates ?: ChapterTextCoordinates.prepareWithCancellation(")
        body = insert(body, coordinates, '        timer.sample("cascade")\n')
    if shared or cached_preparation in body:
        # 命中时在缓存查询结束后计时，避免把后续阅读样式投影算入级联。
        body = insert(body, cached_preparation,
                      '        if (cached != null) timer.sample("cascade")\n')
    body = insert(body, "            val lease = fonts.chapterLease(styled)", '            timer.sample("coordinates")\n')
    body = insert(body, "            ChapterPreparation(chapter, styled, coordinates, lease)", '            timer.sample("fonts")\n')
    return prefix + marker + body
