"""仅为独立基准工程添加观察点。遇到未知代码结构应停止构建。"""
from pathlib import Path


def insert(source, marker, value):
    if source.count(marker) != 1:
        raise ValueError(f"采集位置不唯一 {marker}")
    return source.replace(marker, value + marker)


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
    code = insert(code, "        val leaseContext = currentCoroutineContext()",
                  "        val chapterTimer = BenchmarkClock(index)\n    ")
    code = insert(code, "            val prepared = withContext(Dispatchers.IO) {",
                  '            chapterTimer.sample("prepare")\n')
    code = insert(code, "            val meter = ChapterPayloadMeter(",
                  '            chapterTimer.sample("images")\n')
    code = insert(code, "            var firstSent = false", "            val pageTimer = BenchmarkClock(index)\n")
    code = insert(code, "                    pending.addAll(added)",
                  '                    if (!firstSent) pageTimer.sample("firstPage")\n')
    start = code.index("    private suspend fun prepareChapterResources(")
    prefix, code = code[:start], code[start:]
    code = insert(code, "        val loadResource: (String) -> ByteArray? = { context.ensureActive(); book.readResource(it) }",
                  '        timer.sample("xhtml")\n')
    code = insert(code, "        val style = request.readerStyle", '        timer.sample("sheets")\n')
    # 基线按视口复用坐标，候选版在样式未命中时构造坐标。两者都在坐标处理前结束级联计时。
    if "val prepared = cached ?: run {" in code:
        code = insert(code, "            val coordinates = ChapterTextCoordinates.prepareWithCancellation(",
                      '            timer.sample("cascade")\n')
        code = insert(code, "        val styled = prepared.styled",
                      '        if (cached != null) timer.sample("cascade")\n')
    else:
        code = insert(code, "        val coordinates = reusable?.coordinates ?: ChapterTextCoordinates.prepareWithCancellation(",
                      '        timer.sample("cascade")\n')
    code = insert(code, "        val lease = fonts.chapterLease(styled)", '        timer.sample("coordinates")\n')
    code = insert(code, "        ChapterPreparation(chapter, styled, coordinates, lease)", '        timer.sample("fonts")\n')
    code = insert(code, "        val context = currentCoroutineContext()",
                  "        val timer = BenchmarkClock(index)\n")
    session.write_text(prefix + code + '''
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
