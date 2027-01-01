package dev.epubflux.navigation

import dev.epubflux.epub.EpubChapter
import dev.epubflux.epub.EpubTocEntry
import dev.epubflux.position.ChapterCfiIndex
import dev.epubflux.position.DocumentPoint
import dev.epubflux.position.sourceOrder

/** 目录树的稳定零基路径；只保留原目录引用，不复制章节正文。 */
data class ReaderTocRow(val path: List<Int>, val entry: EpubTocEntry) {
    val depth: Int get() = path.size - 1
}

fun readerTocRows(entries: List<EpubTocEntry>): List<ReaderTocRow> = buildList {
    fun append(nodes: List<EpubTocEntry>, parent: List<Int>) {
        nodes.forEachIndexed { index, entry ->
            val path = parent + index
            add(ReaderTocRow(path, entry))
            append(entry.children, path)
        }
    }
    append(entries, emptyList())
}

/** 随当前 Ready 章节存活的目录定位投影，不为目录打开其他章或持有全书 DOM。 */
internal class ChapterTocIndex(chapter: EpubChapter, entries: List<EpubTocEntry>, chapterIndex: Int) {
    private val cfi = ChapterCfiIndex(chapter)
    private val anchors = readerTocRows(entries).mapNotNull { row ->
        val target = row.entry.target?.takeIf { it.chapterIndex == chapterIndex && it.path == chapter.path }
            ?: return@mapNotNull null
        val point = cfi.cfiForFragment(target.fragment)?.let(cfi::resolve) ?: return@mapNotNull null
        row.path to point
    }

    /** 取不晚于当前位置的最后一个实际原文点；同点取目录深度优先顺序的后项。 */
    fun activePath(value: String?): List<Int>? {
        val current = value?.let { cfi.resolve(it) ?: cfi.resolveRange(it)?.start }
            ?: return anchors.firstOrNull()?.first
        var active: Pair<List<Int>, DocumentPoint>? = null
        for (anchor in anchors) {
            if (anchor.second.sourceOrder(current) > 0) continue
            if (active == null || anchor.second.sourceOrder(active.second) >= 0) active = anchor
        }
        return (active ?: anchors.firstOrNull())?.first
    }
}
