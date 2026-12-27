package dev.composeepub.demo.ui

import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderSourceMarkerKind

/** 将已选中的可见页与偏移投影成显示行文字；不读取会话状态或改变来源位置。 */
internal object ReaderPageTextProjection {
    private data class DisplayLine(val order: Int, val bottom: Float, val line: ReaderLine?)

    fun lineTextAt(page: ReaderPage, offset: Float?, root: EpubElement): String {
        val candidates = displayLines(page, root)
        val hit = if (offset == null) candidates.firstOrNull() else {
            candidates.firstOrNull { offset + 0.01f < it.bottom } ?: candidates.lastOrNull()
        }
        val line = hit?.line ?: return ""
        line.originalDisplayText?.let { return it.text.trim() }
        val text = line.textLayout.layoutInput.text.text
        val start = line.layoutStart.coerceIn(0, text.length)
        return text.substring(start, line.layoutEnd.coerceIn(start, text.length)).trim()
    }

    private fun displayLines(page: ReaderPage, root: EpubElement): List<DisplayLine> = buildList {
        var previous: ReaderLine? = null
        var verticalBottom = 0f
        for (line in page.lines) {
            val vertical = line.writingMode != CssWritingMode.HorizontalTb
            val continued = vertical && previous?.textLayout === line.textLayout && previous?.rect?.top == line.rect.top
            // Flutter 按列的逻辑行序累计 height，不能按竖排物理 x/y 重新排序。
            verticalBottom = if (continued) verticalBottom + line.rect.height else line.rect.bottom
            add(DisplayLine(line.paintOrder, verticalBottom, line))
            previous = line
        }
        val tableSources = page.textSlices.flatMap { it.tableSources }.distinct()
        for (line in tableSources) {
            // caption 是独立文字块；格行几何不能代替表格外层空行的真实流终点。
            if (line.sourceRuns.any { root.hasCaptionAncestor(it.domPath) }) {
                add(DisplayLine(line.paintOrder, line.rect.bottom, line))
            }
        }
        for (line in page.tableFlowLines) add(DisplayLine(line.order, line.bottom, null))
        val inlineImages = (page.lines + tableSources).flatMap { it.sourceMarkers }
            .filter { it.kind == ReaderSourceMarkerKind.Image }.mapNotNull { it.domPath }.toSet()
        for (image in page.images) if (image.domPath !in inlineImages) {
            add(DisplayLine(image.paintOrder, image.rect.bottom, null))
        }
        for (gallery in page.galleries) add(DisplayLine(gallery.paintOrder, gallery.rect.bottom, null))
    }.sortedBy { it.order }

    private fun EpubElement.hasCaptionAncestor(path: List<Int>): Boolean {
        var element = this
        for (index in path) {
            element = element.children.getOrNull(index) as? EpubElement ?: return false
            if (element.tag == "caption") return true
        }
        return false
    }
}
