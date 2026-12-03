package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.composeepub.demo.css.CssWritingMode

// 尺寸的 width 和 height 分别表示行内轴、块轴上的长度。
internal data class ProbeCellSize(val base: List<Size>, val ruby: Size?) {
    val advance: Float = maxOf(base.sumOf { it.width.toDouble() }.toFloat(), ruby?.width ?: 0f)
    val thickness: Float = base.maxOf { it.height }
}

internal data class ProbeCellPosition(val base: List<Rect>, val ruby: Rect?)
internal data class WritingProbePlacement(val size: Size, val cells: List<ProbeCellPosition>)

internal fun placeWritingProbe(
    cells: List<ProbeCellSize>,
    mode: CssWritingMode,
    inlineLimit: Float,
    minimumLine: Float,
): WritingProbePlacement {
    val lines = breakProbeLines(cells, inlineLimit, minimumLine)
    val blockSize = lines.sumOf { (it.thickness + it.rubyGutter).toDouble() }.toFloat()
    val axis = ProbeAxes(mode, blockSize)
    var blockOffset = 0f
    val positions = buildList {
        for (line in lines) {
            var inlineOffset = 0f
            for (cell in line.cells) {
                add(axis.placeCell(cell, line, inlineOffset, blockOffset))
                inlineOffset += cell.advance
            }
            blockOffset += line.thickness + line.rubyGutter
        }
    }
    val inlineSize = lines.maxOfOrNull { it.used } ?: 0f
    return WritingProbePlacement(axis.size(inlineSize), positions)
}

private class ProbeLine(minimumLine: Float) {
    val cells = mutableListOf<ProbeCellSize>()
    var used = 0f
        private set
    var thickness = minimumLine
        private set
    var rubyGutter = 0f
        private set

    fun add(cell: ProbeCellSize) {
        cells += cell
        used += cell.advance
        thickness = maxOf(thickness, cell.thickness)
        rubyGutter = maxOf(rubyGutter, cell.ruby?.height ?: 0f)
    }
}

private fun breakProbeLines(cells: List<ProbeCellSize>, limit: Float, minimum: Float): List<ProbeLine> = buildList {
    var line = ProbeLine(minimum)
    for (cell in cells) {
        if (line.cells.isNotEmpty() && line.used + cell.advance > limit) {
            add(line)
            line = ProbeLine(minimum)
        }
        line.add(cell)
    }
    if (line.cells.isNotEmpty()) add(line)
}

private class ProbeAxes(private val mode: CssWritingMode, private val blockSize: Float) {
    fun size(inlineSize: Float): Size =
        if (mode == CssWritingMode.HorizontalTb) Size(inlineSize, blockSize) else Size(blockSize, inlineSize)

    fun placeCell(cell: ProbeCellSize, line: ProbeLine, inline: Float, block: Float): ProbeCellPosition {
        val over = mode != CssWritingMode.VerticalLr
        val baseBlock = block + if (over) line.rubyGutter else 0f
        val baseAdvance = cell.base.sumOf { it.width.toDouble() }.toFloat()
        var cursor = inline + (cell.advance - baseAdvance) / 2f
        val base = cell.base.map {
            rect(cursor, baseBlock + (line.thickness - it.height) / 2f, it).also { cursor += it.width }
        }
        val ruby = cell.ruby?.let {
            val rubyInline = inline + (cell.advance - it.width) / 2f
            val rubyBlock = if (over) baseBlock - it.height else baseBlock + line.thickness
            rect(rubyInline, rubyBlock, it)
        }
        return ProbeCellPosition(base, ruby)
    }

    private fun rect(inline: Float, block: Float, size: Size): Rect = when (mode) {
        CssWritingMode.HorizontalTb -> Rect(inline, block, inline + size.width, block + size.height)
        CssWritingMode.VerticalLr -> Rect(block, inline, block + size.height, inline + size.width)
        CssWritingMode.VerticalRl -> Rect(blockSize - block - size.height, inline, blockSize - block, inline + size.width)
    }
}
