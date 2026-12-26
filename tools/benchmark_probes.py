"""仅为独立基准工程添加观察点。遇到未知代码结构应停止构建。"""
from pathlib import Path


def split_once(source, marker):
    if source.count(marker) != 1:
        raise ValueError(f"采集位置不唯一 {marker}")
    return source.split(marker)


def replace_once(source, marker, value):
    before, after = split_once(source, marker)
    return before + value + after


def insert(source, marker, value):
    return replace_once(source, marker, value + marker)


def instrument(project: Path):
    root = project / "epub-engine/src/commonMain/kotlin/dev/composeepub/demo"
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
    var record: ((Int, String, Long) -> Unit)? = null
}
''')
    fonts = root / "ui/BookFonts.kt"
    fonts.write_text(insert(fonts.read_text(), "    private val loaded = mutableMapOf<FontSourceKey, FontSource>()",
                            "    fun benchmarkBytes(): Long = loaded.values.sumOf { it.bytes }\n"))


def instrument_pagination(code):
    code = insert(code, "            val leaseContext = currentCoroutineContext()",
                  "            val chapterTimer = BenchmarkClock(index)\n")
    code = insert(code, "            val prepared = withContext(Dispatchers.IO) {",
                  '            chapterTimer.sample("prepare")\n')
    code = insert(code, "            val meter = ChapterPayloadMeter(",
                  '            chapterTimer.sample("images")\n')
    # 首次非空稳定页已经产出，即使通道繁忙或只有最终批次，也只计一次。
    code = insert(code, "            var pending = mutableListOf<ReaderPage>()",
                  "            val pageTimer = BenchmarkClock(index)\n            var firstPageMeasured = false\n")
    callback = "                onStablePages = { added, complete ->"
    return replace_once(code, callback, callback + '''
                    if (!firstPageMeasured && added.isNotEmpty()) {
                        firstPageMeasured = true
                        pageTimer.sample("firstPage")
                    }''')


def instrument_preparation(code):
    marker = "    private suspend fun prepareChapterResources("
    prefix, body = split_once(code, marker)
    body = insert(body, "        val context = currentCoroutineContext()",
                  "        val timer = BenchmarkClock(index)\n")
    body = insert(body, "        val loadResource: (String) -> ByteArray? = { context.ensureActive(); book.readResource(it) }",
                  '        timer.sample("xhtml")\n')
    # 新版把样式和坐标准备提取到搜索也调用的函数，只在分页路径传入计时器。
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
                       if "val prepared = cached ?: run {" in body else
                       "        val coordinates = reusable?.coordinates ?: ChapterTextCoordinates.prepareWithCancellation(")
        body = insert(body, coordinates, '        timer.sample("cascade")\n')
    if shared or "val prepared = cached ?: run {" in body:
        body = insert(body, "        val styled = prepared.styled",
                      '        if (cached != null) timer.sample("cascade")\n')
    body = insert(body, "            val lease = fonts.chapterLease(styled)", '            timer.sample("coordinates")\n')
    body = insert(body, "            ChapterPreparation(chapter, styled, coordinates, lease)", '            timer.sample("fonts")\n')
    return prefix + marker + body
