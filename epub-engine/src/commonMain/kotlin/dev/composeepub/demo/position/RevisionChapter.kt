package dev.composeepub.demo.position

import dev.composeepub.demo.css.DEFAULT_FONT_SIZE
import dev.composeepub.demo.css.DEFAULT_LINE_HEIGHT
import dev.composeepub.demo.css.prepareChapterStylesWithCancellation
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.findFragmentPath
import kotlin.math.roundToInt

internal class RevisionAnchor(
    val chapter: RevisionChapter,
    val start: Int,
    val end: Int?,
    val point: DocumentPoint,
) {
    val text get() = chapter.text
    val ratio get() = if (text.isEmpty()) 0.0 else start.toDouble() / text.length
}

/** 复用阅读坐标过滤隐藏文本、注释定义和生成内容；不把章节 DOM 留在全书索引里。 */
internal class RevisionChapter(
    private val document: EpubChapter,
    private val coordinates: ChapterTextCoordinates,
    private val checkCancellation: () -> Unit,
) {
    val path = document.path
    val cfi = ChapterCfiIndex(document)
    val text = coordinates.text.replace('\u00a0', ' ').replace('\n', ' ').replace('\t', ' ')

    fun capture(value: String): RevisionAnchor? {
        val range = cfi.resolveRange(value)
        val point = range?.start ?: cfi.resolve(value) ?: return null
        val start = offset(point) ?: return null
        val end = if (range == null) null else offset(range.end)?.takeIf { it > start } ?: return null
        return RevisionAnchor(this, start, end, point)
    }

    private fun offset(point: DocumentPoint): Int? {
        val value = cfi.pointAt(point.sourcePath, point.offset) ?: return null
        val ratio = coordinates.ratioForCfi(value) ?: return null
        return (ratio * text.length).roundToInt().takeIf { text.isBoundary(it) }
    }

    fun cfiAt(ratio: Double): String? = coordinates.cfiForRatio(ratio)

    fun pointAt(offset: Int, end: Boolean): String? {
        if (text.isEmpty() || !text.isBoundary(offset)) return null
        // 半开区间尾落在相邻段落间时优先留在前一节点。
        if (end && offset > 0) {
            val before = (offset - 1).let { if (text.isBoundary(it)) it else it - 1 }
            val previous = cfiAt(before.toDouble() / text.length)?.let { cfi.resolve(it) }
            val local = previous?.offset
            if (local != null) {
                val last = previous.copy(offset = local + offset - before)
                if (this.offset(last) == offset) return cfi.pointAt(last.sourcePath, last.offset)
            }
        }
        val value = cfiAt(offset.toDouble() / text.length) ?: return null
        return value.takeIf { capture(it)?.start == offset }
    }

    /** 元素 ID 只产生候选；可见正文或原节点仍须一致，避免同路径下已改写的内容误关联。 */
    fun verifiedPoint(source: RevisionAnchor): String? {
        if (source.end != null) return null
        val point = source.point
        val parent = point.sourcePath.dropLast(if (point.offset == null) 0 else 1)
        val element = source.chapter.node(parent) as? EpubElement ?: return null
        val id = element.attributes["id"] ?: element.attributes["xml:id"]
        val path = if (id.isNullOrEmpty()) parent else document.root.findFragmentPath(id, checkCancellation)
        if (path.isEmpty() || node(path) != element) return null
        val target = if (point.offset == null) path else path + point.sourcePath.last()
        val value = cfi.pointAt(target, point.offset) ?: return null
        val captured = capture(value) ?: return null
        if (id.isNullOrEmpty() && (text != source.text || captured.start != source.start)) return null
        if (point.offset == null && !element.containsText()) return null
        return value
    }

    private fun node(path: List<Int>): EpubNode? {
        var node: EpubNode = document.root
        for (child in path) node = (node as? EpubElement)?.children?.getOrNull(child) ?: return null
        return node
    }

    fun inOneParagraph(from: Int, until: Int): Boolean {
        val start = pointAt(from, false)?.let { cfi.resolve(it) } ?: return false
        val end = pointAt(until, true)?.let { cfi.resolve(it, preferPrevious = true) } ?: return false
        return start.sourcePath.dropLast(1) == end.sourcePath.dropLast(1)
    }

    fun localQuoteLength(source: RevisionAnchor): Int {
        val node = node(source.point.sourcePath) as? EpubText ?: return 0
        val end = offset(source.point.copy(offset = node.text.length)) ?: return 0
        return end - source.start
    }
}

private fun EpubElement.containsText(): Boolean = children.any {
    when (it) {
        is EpubElement -> it.containsText()
        is EpubText -> it.text.isNotBlank()
    }
}

internal fun String.isBoundary(at: Int): Boolean =
    at in 0..length && (at == 0 || at == length || !this[at - 1].isHighSurrogate() || !this[at].isLowSurrogate())

internal fun EpubBook.revisionChapter(index: Int, checkCancellation: () -> Unit): RevisionChapter {
    val chapter = loadChapterWithCancellation(index, checkCancellation)
    val styled = prepareChapterStylesWithCancellation(
        chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT, null, ::readResource, checkCancellation,
    )
    val coordinates = ChapterTextCoordinates.prepareWithCancellation(chapter, styled.root, checkCancellation)
    return RevisionChapter(chapter, coordinates, checkCancellation)
}
