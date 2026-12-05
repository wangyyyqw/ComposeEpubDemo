package dev.composeepub.demo.position

import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubLink
import dev.composeepub.demo.epub.EpubLinkKind
import dev.composeepub.demo.epub.findFragmentPath
import dev.composeepub.demo.epub.readEpubLinks
import dev.composeepub.demo.epub.resolveEpubDocumentReference
import kotlin.math.roundToInt

/**
 * 单章作者原文坐标，不依赖视口、字体测量或页数。生成内容、不可见文本和注释定义不计入比例；
 * 图片独占章按实际图片叶元素顺序定位。对象只随章节缓存存活，不建立全书 DOM 缓存。
 */
class ChapterTextCoordinates private constructor(chapter: EpubChapter, data: CoordinateData) {
    constructor(chapter: EpubChapter, styledRoot: StyledElement) : this(
        chapter, collectCoordinates(chapter, styledRoot) {},
    )
    private val cfi = ChapterCfiIndex(chapter)
    private val root = chapter.root
    val text: String = data.text
    private val runs = data.runs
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
        ): ChapterTextCoordinates = ChapterTextCoordinates(chapter, collectCoordinates(chapter, styledRoot, checkCancellation))
            .also { checkCancellation() }
    }

    fun ratioForCfi(value: String): Double? {
        val point = cfi.resolve(value) ?: elementZeroPoint(value) ?: return null
        if (text.isEmpty()) {
            if (point.offset != null) return null
            val index = images.indexOf(point.sourcePath)
            return if (index < 0) null else if (images.size == 1) 0.0 else index.toDouble() / images.lastIndex
        }
        val offset = if (point.offset == null) elements[point.sourcePath] else runs.firstNotNullOfOrNull { it.offsetFor(point) }
        return offset?.toDouble()?.div(text.length)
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
    val elements: Map<List<Int>, Int>,
    val images: List<List<Int>>,
    val linksByPath: Map<List<Int>, EpubLink>,
    val estimatedBytes: Long,
)

private fun collectCoordinates(
    chapter: EpubChapter, styledRoot: StyledElement, checkCancellation: () -> Unit,
): CoordinateData {
    checkCancellation()
    return CoordinateCollector(chapter, checkCancellation).apply { walk(styledRoot); flush() }.snapshot()
}

private data class CoordinateRun(val start: Int, val end: Int, val path: List<Int>, val from: Int?, val until: Int?) {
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

private class CoordinateCollector(chapter: EpubChapter, private val checkCancellation: () -> Unit) {
    val text = StringBuilder()
    val runs = mutableListOf<CoordinateRun>()
    val elements = mutableMapOf<List<Int>, Int>()
    val images = mutableListOf<List<Int>>()
    private val linksByPath = buildMap {
        for (link in readEpubLinks(chapter, checkCancellation)) {
            checkCancellation()
            put(link.sourcePath, link)
        }
    }
    private val hidden = noteDefinitions(chapter, linksByPath.values, checkCancellation)
    private var block = CoordinateBlock(checkCancellation)
    private var cellStart: Int? = null

    fun walk(node: StyledElement) {
        checkCancellation()
        if (node.source != StyledElementSource.Document || node.style.display == CssDisplay.None ||
            node.sourcePath in hidden || node.tag in ignoredTags) return
        val blockLevel = node.style.display !in setOf(CssDisplay.Inline, CssDisplay.InlineBlock)
        if (blockLevel) flush()
        val cell = node.tag in setOf("td", "th", "caption")
        val previousCell = cellStart
        if (cell) cellStart = text.length
        val visible = node.style.visibility == CssVisibility.Visible
        if (visible) node.sourcePath?.let { block.elements.getOrPut(it) { block.text.length } }
        when {
            node.tag == "br" -> if (visible) block.breakAt(node.sourcePath)
            node.isImageLeaf() -> if (visible) {
                node.sourcePath?.let { images.add(it); block.imageAt(it, blockLevel) }
            }
            else -> node.children.forEach { child ->
                checkCancellation()
                when (child) {
                    is StyledText -> if (visible && child.sourcePath != null) block.addText(child, node.style.whiteSpace)
                    is StyledElement -> walk(child)
                }
            }
        }
        if (blockLevel || cell) flush()
        if (cell) cellStart = previousCell
    }

    fun flush() {
        checkCancellation()
        val value = block.text.toString()
        checkCancellation()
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
            text.append(value.substring(first, end))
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
        val copiedImages = images.toList()
        checkCancellation()
        val runBytes = copiedRuns.sumOf { checkCancellation(); 56L + it.path.size * 4L }
        val elementBytes = copiedElements.keys.sumOf { checkCancellation(); 40L + it.size * 4L }
        val imageBytes = copiedImages.sumOf { checkCancellation(); 32L + it.size * 4L }
        val linkBytes = linksByPath.values.sumOf {
            checkCancellation()
            96L + it.sourcePath.size * 4L +
                (it.label.length.toLong() + (it.href?.length ?: 0) + (it.inlineNote?.length ?: 0)) * 2L
        }
        checkCancellation()
        return CoordinateData(value, copiedRuns, copiedElements, copiedImages, linksByPath,
            128L + value.length * 2L + runBytes + elementBytes + imageBytes + linkBytes)
    }
}

/** 非重叠正文串配以可重叠来源；折叠空白的各 DOM 来源不重复增加文本长度。 */
private class CoordinateBlock(private val checkCancellation: () -> Unit) {
    val text = StringBuilder()
    val runs = mutableListOf<CoordinateRun>()
    val elements = mutableMapOf<List<Int>, Int>()
    private val pending = mutableListOf<CoordinateRun>()

    fun addText(node: StyledText, mode: CssWhiteSpace) {
        val path = checkNotNull(node.sourcePath)
        val preserve = mode == CssWhiteSpace.Pre || mode == CssWhiteSpace.PreWrap
        var index = 0
        while (index < node.text.length) {
            checkCancellation()
            val raw = node.text[index]
            val end = index + if (raw == '\r' && node.text.getOrNull(index + 1) == '\n') 2 else 1
            val char = if (raw == '\r' || raw == '\u000C') '\n' else raw
            when {
                char == '\n' && (preserve || mode == CssWhiteSpace.PreLine) -> { emitSpace(); if (text.isNotEmpty()) append('\n', path, index, end) }
                !preserve && char in " \t\n" -> queueSpace(path, index, end)
                else -> { emitSpace(); append(char, path, index, end) }
            }
            index = end
        }
        checkCancellation()
    }

    fun breakAt(path: List<Int>?) {
        checkCancellation()
        pending.clear()
        checkCancellation()
        if (path != null && text.isNotEmpty()) append('\n', path, null, null)
    }

    fun imageAt(path: List<Int>, blockLevel: Boolean) {
        checkCancellation()
        pending.clear()
        checkCancellation()
        elements.getOrPut(path) { text.length }
        if (!blockLevel) append('\uFFFC', path, null, null)
    }

    private fun queueSpace(path: List<Int>, start: Int, end: Int) {
        if (text.isEmpty() || text.last() == '\n') return
        val previous = pending.lastOrNull()
        if (previous != null && previous.path == path && previous.until == start) pending[pending.lastIndex] = previous.copy(until = end)
        else pending += CoordinateRun(text.length, text.length + 1, path, start, end)
    }

    private fun emitSpace() {
        if (pending.isEmpty()) return
        if (text.isNotEmpty() && text.last() != '\n' && text.last() != ' ') {
            for (run in pending) {
                checkCancellation()
                runs += run.copy(start = text.length, end = text.length + 1)
            }
            text.append(' ')
        }
        checkCancellation()
        pending.clear()
        checkCancellation()
    }

    private fun append(char: Char, path: List<Int>, from: Int?, until: Int?) {
        val previous = runs.lastOrNull()
        if (from != null && until == from + 1 && previous != null && previous.path == path &&
            previous.end == text.length && previous.until == from && previous.end - previous.start == from - checkNotNull(previous.from)) {
            runs[runs.lastIndex] = previous.copy(end = previous.end + 1, until = until)
        } else runs += CoordinateRun(text.length, text.length + 1, path, from, until)
        text.append(char)
    }
}

private fun StyledElement.isImageLeaf(): Boolean = tag == "img" || tag == "image" ||
    tag == "object" && !attributes["data"].isNullOrBlank()

/** 与正式原文入口一致：语义定义、同章注释目标和最内层回链定义块不进入原文比例。 */
private fun noteDefinitions(
    chapter: EpubChapter, links: Collection<EpubLink>, checkCancellation: () -> Unit,
): Set<List<Int>> {
    val hidden = mutableSetOf<List<Int>>()
    val targets = mutableSetOf<String>()
    checkCancellation()
    for (link in links) {
        checkCancellation()
        if (link.kind != EpubLinkKind.Footnote && link.kind != EpubLinkKind.Endnote) continue
        val target = link.href?.let { resolveEpubDocumentReference(chapter.path, it) }
        checkCancellation()
        if (target?.path == chapter.path) target.fragment?.let(targets::add)
    }
    val ancestors = mutableListOf<Pair<EpubElement, List<Int>>>()
    fun visit(node: EpubElement, path: List<Int>): Boolean {
        checkCancellation()
        val definition = node.isNoteDefinition()
        checkCancellation()
        if (definition) { hidden += path; return false }
        ancestors += node to path
        var backlink = false
        node.children.forEachIndexed { index, child ->
            checkCancellation()
            if (child is EpubElement) backlink = visit(child, path + index) || backlink
        }
        ancestors.removeAt(ancestors.lastIndex)
        val target = node.attributes["id"] in targets || node.attributes["xml:id"] in targets
        if (target || backlink && node.tag in definitionContainers) {
            hidden += if (node.tag in definitionContainers) path else
                ancestors.lastOrNull { checkCancellation(); it.first.tag in definitionContainers }?.second ?: path
            return false
        }
        val isBacklink = node.isBacklink()
        checkCancellation()
        return isBacklink || backlink
    }
    visit(chapter.root, emptyList())
    checkCancellation()
    return hidden
}

private fun EpubElement.isNoteDefinition(): Boolean {
    if (tag in setOf("a", "img", "image", "span", "sup", "sub")) return false
    val type = attributes["epub:type"].orEmpty().lowercase()
    val role = attributes["role"].orEmpty().lowercase()
    val classes = attributes["class"].orEmpty().lowercase().split(space)
    if (type.split(space).contains("footnotes") || type.contains("endnotes") || type in setOf("footnote", "endnote", "rearnote") ||
        role in setOf("doc-footnote", "doc-endnote", "doc-endnotes") || classes.any { it in definitionClasses }) return true
    val noteId = noteLikeId.matches(attributes["id"].orEmpty().trim().lowercase())
    return tag == "aside" && (noteId || classes.any { it == "footnote" || it == "endnote" }) ||
        tag in setOf("li", "dd", "div", "section") && noteId && classes.any { "footnote" in it || "endnote" in it }
}

private fun EpubElement.isBacklink(): Boolean = "backlink" in attributes["epub:type"].orEmpty().lowercase() ||
    attributes["role"].orEmpty().lowercase() == "doc-backlink" || attributes["class"].orEmpty().lowercase().split(space)
        .any { it == "duokan-footnote-back" || it == "footnote-backref" }

private val space = Regex("\\s+")
private val noteLikeId = Regex("^(?:fn|redfn|n|note|footnote|endnote|rearnote)[\\s._:-]*\\d+(?:[\\s._:-]*\\d+)*$")
private val ignoredTags = setOf("head", "script", "style", "noscript", "rt", "rtc", "rp")
private val definitionContainers = setOf("article", "aside", "blockquote", "dd", "div", "dl", "dt", "figcaption", "figure",
    "li", "ol", "p", "section", "td", "th", "ul")
private val definitionClasses = setOf("duokan-footnote-content", "duokan-footnote-item", "reeden-footnote-content",
    "reeden-footnote-item", "qqreader-footnote", "zhangyue-footnote", "epub-footnote", "footnotes", "endnotes")
