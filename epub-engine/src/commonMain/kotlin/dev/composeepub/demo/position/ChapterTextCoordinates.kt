package dev.composeepub.demo.position

import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.BLOCK_TREE_HIDDEN_TAGS
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.isRubyAnnotation
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubLink
import dev.composeepub.demo.epub.estimatedBytes
import dev.composeepub.demo.epub.findFragmentPath
import dev.composeepub.demo.epub.ChapterDocumentIndex
import kotlin.math.roundToInt

/**
 * 单章作者原文坐标，不依赖视口、字体测量或页数。生成内容、不可见文本和注释定义不计入比例；
 * 图片独占章按实际图片叶元素顺序定位。对象只随章节缓存存活，不建立全书 DOM 缓存。
 */
class ChapterTextCoordinates private constructor(chapter: EpubChapter, data: CoordinateData) {
    constructor(chapter: EpubChapter, styledRoot: StyledElement) : this(
        chapter, collectCoordinates(ChapterDocumentIndex(chapter, {}), styledRoot) {},
    )
    private val cfi = ChapterCfiIndex(chapter)
    private val root = chapter.root
    /** 独立锚点串保留格内段间分隔，通过 DOM／CFI 对接分页来源。 */
    val text: String = data.text
    private val runs = data.runs
    private val sourceRunsOrdered = data.sourceRunsOrdered
    private val elements = data.elements
    private val images = data.images
    private val linksByPath = data.linksByPath

    /** 附加文本、坐标、路径及链接索引估算；链接字符串共享按保守口径计量。 */
    val estimatedBytes: Long = data.estimatedBytes

    /** 复用准备期已提取的链接；命中查询不扫描 DOM，也不触发公开链接 lazy。 */
    internal fun nearestLink(sourcePath: List<Int>): EpubLink? {
        for (size in sourcePath.size downTo 1) linksByPath[sourcePath.take(size)]?.let { return it }
        return null
    }

    companion object {
        /** 同步准备的协作取消入口；回调只在构造期间使用，不随完成后的坐标存活。 */
        internal fun prepareWithCancellation(
            chapter: EpubChapter, styledRoot: StyledElement, checkCancellation: () -> Unit,
        ): ChapterTextCoordinates = prepareWithCancellation(ChapterDocumentIndex(chapter, checkCancellation), styledRoot, checkCancellation)

        internal fun prepareWithCancellation(
            index: ChapterDocumentIndex, styledRoot: StyledElement, checkCancellation: () -> Unit,
        ): ChapterTextCoordinates = ChapterTextCoordinates(index.chapter, collectCoordinates(index, styledRoot, checkCancellation))
            .also { checkCancellation() }
    }

    /** 正文浮图在分页时单独放置，保留其在段内占用的原文及相邻折叠空格。 */
    internal val floatSources = data.floatSources

    fun ratioForCfi(value: String): Double? {
        val point = cfi.resolve(value) ?: elementZeroPoint(value) ?: return null
        if (text.isEmpty()) {
            if (point.offset != null) return null
            val index = images.indexOf(point.sourcePath)
            return if (index < 0) null else if (images.size == 1) 0.0 else index.toDouble() / images.lastIndex
        }
        val offset = if (point.offset == null) elements[point.sourcePath] else sourceOffset(point, point.offset)
        return offset?.toDouble()?.div(text.length)
    }

    private fun sourceOffset(point: DocumentPoint, at: Int): Int? {
        if (!sourceRunsOrdered) return runs.firstNotNullOfOrNull { it.offsetFor(point) }
        var low = 0
        var high = runs.size
        while (low < high) {
            val mid = low + (high - low) / 2
            if (runs[mid].compareSourceEnd(point.sourcePath, at) < 0) low = mid + 1 else high = mid
        }
        // 右端可命中。折叠空白有多个来源时，仍使用原序中首个匹配区间。
        for (index in low until runs.size) {
            val run = runs[index]
            if (run.path != point.sourcePath) break
            run.offsetFor(point)?.let { return it }
        }
        return null
    }

    /** UTF-16 中间的代理对边界向前收口；章尾向后收口，不产生拆开的 Unicode 字符。 */
    fun cfiForRatio(ratio: Double): String? {
        val safe = ratio.unitRatio()
        if (text.isEmpty()) return images.getOrNull((safe * images.lastIndex.coerceAtLeast(0)).roundToInt())?.let { cfi.pointAt(it) }
        var offset = (safe * text.length).roundToInt()
        if (offset in 1 until text.length && text[offset - 1].isHighSurrogate() && text[offset].isLowSurrogate()) offset--
        val end = safe == 1.0
        val run = if (end) runs.lastOrNull { offset > it.start && offset <= it.end }
            else runs.firstOrNull { offset >= it.start && offset < it.end }
        val nearest = run ?: if (end) runs.lastOrNull { it.end <= offset } ?: runs.firstOrNull()
            else runs.firstOrNull { it.start >= offset } ?: runs.lastOrNull()
        return nearest?.pointAt(offset)?.let { cfi.pointAt(it.sourcePath, it.offset) }
    }

    /** TOC 的同章有效 CFI 优先，其次元素 ID，最后章首；不读取其他章节。 */
    fun cfiForFragment(fragment: String?): String? {
        if (fragment != null && cfi.resolve(fragment) != null) return fragment
        if (fragment != null) cfi.resolveRange(fragment)?.start?.let { return cfi.pointAt(it.sourcePath, it.offset) }
        val path = root.findFragmentPath(fragment)
        return if (path.isNotEmpty()) cfi.pointAt(path) else cfiForRatio(0.0)
    }

    private fun elementZeroPoint(value: String): DocumentPoint? =
        value.takeIf { it.endsWith(":0)") }?.dropLast(3)?.plus(")")?.let(cfi::resolve)?.takeIf { it.offset == null }
}

private data class CoordinateData(
    val text: String,
    val runs: List<CoordinateRun>,
    val sourceRunsOrdered: Boolean,
    val elements: Map<List<Int>, Int>,
    val images: List<List<Int>>,
    val floatSources: Map<List<Int>, String>,
    val linksByPath: Map<List<Int>, EpubLink>,
    val estimatedBytes: Long,
)

private fun collectCoordinates(
    index: ChapterDocumentIndex, styledRoot: StyledElement, checkCancellation: () -> Unit,
): CoordinateData {
    checkCancellation()
    return CoordinateCollector(index, checkCancellation).apply { walk(styledRoot); flush() }.snapshot()
}

private data class CoordinateRun(val start: Int, val end: Int, val path: List<Int>, val from: Int?, val until: Int?) {
    fun compareSourceEnd(otherPath: List<Int>, otherEnd: Int): Int {
        for (index in 0 until minOf(path.size, otherPath.size)) {
            val order = path[index].compareTo(otherPath[index])
            if (order != 0) return order
        }
        val depth = path.size.compareTo(otherPath.size)
        return if (depth != 0) depth else (until ?: -1).compareTo(otherEnd)
    }

    fun offsetFor(point: DocumentPoint): Int? {
        if (point.sourcePath != path || point.offset == null || from == null || until == null) return null
        if (point.offset !in from..until) return null
        return when {
            point.offset == until -> end
            until - from == end - start -> start + point.offset - from
            else -> start
        }
    }

    fun pointAt(offset: Int): DocumentPoint = DocumentPoint(path, from?.let {
        when {
            offset >= end -> until
            offset <= start -> from
            else -> from + (offset - start) * (checkNotNull(until) - from) / (end - start)
        }
    })
}

private class CoordinateCollector(index: ChapterDocumentIndex, private val checkCancellation: () -> Unit) {
    val text = StringBuilder()
    val runs = mutableListOf<CoordinateRun>()
    val elements = mutableMapOf<List<Int>, Int>()
    val images = mutableListOf<List<Int>>()
    private val floatSources = mutableMapOf<List<Int>, String>()
    private var backgroundPath: List<Int>? = null
    private val linksByPath = index.linksByPath
    private val hidden = index.hidden
    private var block = CoordinateBlock(checkCancellation)
    private var cellStart: Int? = null

    fun walk(node: StyledElement, inFlexItem: Boolean = false) {
        checkCancellation()
        if (node.source != StyledElementSource.Document || node.style.display == CssDisplay.None ||
            node.sourcePath in hidden || node.tag in ignoredTags || node.tag in BLOCK_TREE_HIDDEN_TAGS ||
            node.isRubyAnnotation && node.style.display != CssDisplay.Block) return
        // 弹性格内的浮图由子页独立消费，按格位初测的插入点定位。普通段落保留既有图片坐标。
        val blockLevel = node.style.display != CssDisplay.Inline && node.style.display != CssDisplay.InlineBlock ||
            inFlexItem && cellStart == null && node.style.float != CssFloat.None && node.isImageLeaf()
        if (blockLevel) flush()
        val cell = node.tag == "td" || node.tag == "th" || node.tag == "caption"
        val previousCell = cellStart
        if (cell) cellStart = text.length
        val visible = node.style.visibility == CssVisibility.Visible
        if (visible && node.tag == "body" && node.style.backgroundLayers.any { it.url != null }) {
            backgroundPath = node.sourcePath
        }
        val inlineBox = visible && node.style.display == CssDisplay.InlineBlock
        if (visible && (inlineBox || node.isImageLeaf())) block.openInlineMark()
        if (visible) node.sourcePath?.let { block.elements.getOrPut(it) { block.text.length } }
        when {
            node.tag == "br" -> if (visible) block.breakAt(node.sourcePath)
            node.isImageLeaf() -> if (visible) {
                node.sourcePath?.let { images.add(it); block.imageAt(it, blockLevel, node.style.float != CssFloat.None) }
            }
            else -> node.children.forEach { child ->
                checkCancellation()
                when (child) {
                    is StyledText -> if (visible && child.sourcePath != null) block.addText(child, node.style.whiteSpace)
                    is StyledElement -> {
                        val nested = if (node.style.display == CssDisplay.Flex || node.style.display == CssDisplay.Grid) !child.isImageLeaf() else inFlexItem
                        walk(child, nested)
                    }
                }
            }
        }
        if (inlineBox) block.endInlineBox()
        if (blockLevel || cell) flush()
        if (cell) cellStart = previousCell
    }

    fun flush() {
        checkCancellation()
        val value = block.text
        val hasText = value.any { checkCancellation(); !it.isWhitespace() && it != '\uFFFC' }
        val first = if (hasText && cellStart != null) value.indexOfFirst { checkCancellation(); !it.isWhitespace() }.coerceAtLeast(0) else 0
        val end = if (hasText && cellStart != null) value.indexOfLast { checkCancellation(); !it.isWhitespace() } + 1 else value.length
        if (hasText && cellStart?.let { text.length > it } == true) text.append('\n')
        val base = text.length
        for ((path, offset) in block.elements) {
            checkCancellation()
            recordElement(path, base + if (hasText) (offset - first).coerceIn(0, end - first) else 0)
        }
        if (hasText) {
            checkCancellation()
            block.floatSources?.let(floatSources::putAll)
            text.appendRange(value, first, end)
            checkCancellation()
            for (run in block.runs) {
                checkCancellation()
                val start = maxOf(first, run.start)
                val until = minOf(end, run.end)
                if (start >= until) continue
                runs += CoordinateRun(base + start - first, base + until - first, run.path,
                    run.pointAt(start).offset, run.pointAt(until).offset)
                recordElement(run.path.dropLast(if (run.from == null) 0 else 1), base + start - first)
            }
        }
        block = CoordinateBlock(checkCancellation)
    }

    private fun recordElement(path: List<Int>, offset: Int) {
        for (length in 1..path.size) {
            checkCancellation()
            val prefix = path.take(length)
            checkCancellation()
            elements.getOrPut(prefix) { offset }
        }
    }

    fun snapshot(): CoordinateData {
        checkCancellation()
        val value = text.toString()
        checkCancellation()
        val copiedRuns = runs.toList()
        checkCancellation()
        val copiedElements = elements.toMap()
        checkCancellation()
        // 无正文和前景图时，整页背景以真实 body 元素参与章内进度。
        val copiedImages = if (value.isEmpty() && images.isEmpty()) listOfNotNull(backgroundPath) else images.toList()
        checkCancellation()
        var sourceRunsOrdered = true
        var previous: CoordinateRun? = null
        val runBytes = copiedRuns.sumOf { run ->
            checkCancellation()
            // 样式树可按显示顺序传入，直接验证来源顺序，避免额外建立一份索引。
            val prior = previous
            if (sourceRunsOrdered && prior != null && prior.compareSourceEnd(run.path, run.until ?: -1) > 0) {
                sourceRunsOrdered = false
            }
            previous = run
            56L + run.path.size * 4L
        }
        val elementBytes = copiedElements.keys.sumOf { checkCancellation(); 40L + it.size * 4L }
        val imageBytes = copiedImages.sumOf { checkCancellation(); 32L + it.size * 4L }
        val linkBytes = linksByPath.values.sumOf {
            checkCancellation()
            it.estimatedBytes
        }
        checkCancellation()
        return CoordinateData(value, copiedRuns, sourceRunsOrdered, copiedElements, copiedImages, floatSources, linksByPath,
            128L + value.length * 2L + runBytes + elementBytes + imageBytes + linkBytes + floatSources.size * 56L)
    }
}

/** 非重叠正文串配以可重叠来源；折叠空白的各 DOM 来源不重复增加文本长度。 */
private class CoordinateBlock(private val checkCancellation: () -> Unit) {
    val text = StringBuilder()
    val runs = mutableListOf<CoordinateRun>()
    val elements = mutableMapOf<List<Int>, Int>()
    private val pending = mutableListOf<CoordinateRun>()
    private var inlineBoxBoundary = false
    private var collapsedSpaceEnd = -1
    var floatSources: MutableMap<List<Int>, String>? = null
        private set

    fun openInlineMark() = emitSpace()

    fun endInlineBox() {
        pending.clear()
        inlineBoxBoundary = true
    }

    fun addText(node: StyledText, mode: CssWhiteSpace) {
        val path = checkNotNull(node.sourcePath)
        val source = node.text
        val preserve = mode == CssWhiteSpace.Pre || mode == CssWhiteSpace.PreWrap
        var index = 0
        var start = 0
        while (index < source.length) {
            checkCancellation()
            val raw = source[index]
            val needsHandling = when (raw) {
                '\r', '\n', '\u000C' -> true
                ' ', '\t' -> !preserve
                else -> false
            }
            if (!needsHandling) {
                index++
                continue
            }
            appendDirectText(source, path, start, index)
            val end = index + if (raw == '\r' && source.getOrNull(index + 1) == '\n') 2 else 1
            val lineBreak = raw != ' ' && raw != '\t'
            if (lineBreak && (preserve || mode == CssWhiteSpace.PreLine)) {
                emitSpace()
                if (text.isNotEmpty()) append('\n', path, index, end)
            } else {
                queueSpace(path, index, end)
            }
            index = end
            start = end
        }
        appendDirectText(source, path, start, index)
        checkCancellation()
    }

    private fun appendDirectText(source: String, path: List<Int>, start: Int, end: Int) {
        if (start == end) return
        emitSpace()
        recordRun(path, start, end, end - start)
        text.appendRange(source, start, end)
        inlineBoxBoundary = false
    }

    fun breakAt(path: List<Int>?) {
        checkCancellation()
        pending.clear()
        checkCancellation()
        if (path != null && text.isNotEmpty()) append('\n', path, null, null)
    }

    fun imageAt(path: List<Int>, blockLevel: Boolean, floating: Boolean) {
        checkCancellation()
        pending.clear()
        checkCancellation()
        elements.getOrPut(path) { text.length }
        if (blockLevel) return
        if (floating) {
            val markers = floatSources ?: mutableMapOf<List<Int>, String>().also { floatSources = it }
            markers[path] = if (collapsedSpaceEnd == text.length) " \uFFFC" else "\uFFFC"
        }
        append('\uFFFC', path, null, null)
    }

    private fun queueSpace(path: List<Int>, start: Int, end: Int) {
        if (text.isEmpty() && !inlineBoxBoundary || text.lastOrNull() == '\n') return
        val previous = pending.lastOrNull()
        if (previous != null && previous.path == path && previous.until == start) pending[pending.lastIndex] = previous.copy(until = end)
        else pending += CoordinateRun(text.length, text.length + 1, path, start, end)
    }

    private fun emitSpace() {
        if (pending.isEmpty()) return
        if ((text.isNotEmpty() || inlineBoxBoundary) && text.lastOrNull() != '\n' &&
            (text.lastOrNull() != ' ' || inlineBoxBoundary)) {
            // 两张浮图之间的折叠空格归前图。预格式空格仍由文字行消费。
            val path = runs.lastOrNull()?.path
            val marker = path?.let { floatSources?.get(it) }
            if (marker == null) collapsedSpaceEnd = text.length + 1
            else floatSources?.set(path, "$marker ")
            for (run in pending) {
                checkCancellation()
                runs += run.copy(start = text.length, end = text.length + 1)
            }
            text.append(' ')
            inlineBoxBoundary = false
        }
        checkCancellation()
        pending.clear()
        checkCancellation()
    }

    private fun append(char: Char, path: List<Int>, from: Int?, until: Int?) {
        recordRun(path, from, until, 1)
        text.append(char)
        inlineBoxBoundary = false
    }

    private fun recordRun(path: List<Int>, from: Int?, until: Int?, length: Int) {
        val end = text.length + length
        val previous = runs.lastOrNull()
        if (from != null && until == from + length && previous != null && previous.path == path &&
            previous.end == text.length && previous.until == from && previous.end - previous.start == from - checkNotNull(previous.from)) {
            runs[runs.lastIndex] = previous.copy(end = end, until = until)
        } else runs += CoordinateRun(text.length, end, path, from, until)
    }
}

private fun StyledElement.isImageLeaf(): Boolean = tag == "img" || tag == "image" ||
    tag == "object" && !attributes["data"].isNullOrBlank()

private val ignoredTags = setOf("head", "script", "style", "noscript")
