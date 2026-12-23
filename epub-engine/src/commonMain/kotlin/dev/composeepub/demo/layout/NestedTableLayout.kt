package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.resolveBlockMargins
import dev.composeepub.demo.css.resolveBoxWidth

/** 内表每片是外格内不可再切的排版单元，重复表头只参与绘制。 */
internal data class NestedTablePart(
    val piece: TablePiece,
    override val rect: Rect,
    override val sourceText: String,
) : CellPart {
    fun translated(delta: Offset) = copy(rect = rect.translate(delta))
}

internal class NestedTableLayout(
    private val paragraphs: ParagraphLayout,
    private val images: ChapterImages,
    private val checkCancellation: () -> Unit,
    private val height: Float,
    private val width: Float,
) {
    private val nested = mutableListOf<NestedTablePart>()
    private var top = 0f

    fun measure(content: TableCellContent): TableCellContentLayout? {
        if (height < 1f) return null
        val blocks = content.paragraphs
        val lines = mutableListOf<TableCellLine>()
        var index = 0
        while (index < blocks.size) {
            checkCancellation()
            val block = blocks[index]
            if (block.innerTable != null) {
                val end = index + block.innerParagraphs
                val limit = blocks.getOrNull(end)?.paragraph?.firstOffset ?: content.endOffset
                if (!addTable(block, limit)) return null
                index = end
                continue
            }
            val start = index
            while (index < blocks.size && blocks[index].innerTable == null) index++
            val text = content.copy(paragraphs = blocks.subList(start, index))
            val layout = measureTableCellContent(text, width, paragraphs, checkCancellation, maxLineHeight = height)
            lines += layout.lines.map { it.translated(Offset(0f, top)) }
            top += layout.height
        }
        return TableCellContentLayout(top, lines, nested)
    }

    private fun addTable(block: TableCellParagraph, limit: Int): Boolean {
        val node = checkNotNull(block.innerTable)
        val style = node.style
        val available = style.resolveBoxWidth(width).coerceAtMost(width)
        if (available <= 0f) return false
        val box = FlowBox(0f, available, height, false)
        val table = TableLayout(paragraphs, images, checkCancellation, height.toInt())
            .measure(node, box, block.paragraph.firstOffset)
        if (table.cells.isEmpty() || table.width > width + .01f) return false
        val left = style.resolveBlockMargins(width, table.width, false).left.resolve(width)
        val separator = if (limit == table.endOffset + 1) "\n" else ""
        if (table.endOffset + separator.length != limit) return false
        val rect = Rect(left, top, left + table.width, top + table.height)
        val whole = TablePiece(table, 0, table.rows.size, 0f, null)
        nested += NestedTablePart(whole, rect, whole.cellSource() + separator)
        top = rect.bottom
        return true
    }
}

/** 实际页尾余高在外格落页时才确定，首片扣掉前文，后续片重新预留重复表头。 */
internal fun MeasuredTableCell.paginateNested(
    room: Float, height: Float, checkCancellation: () -> Unit,
): MeasuredTableCell {
    val fragments = mutableListOf<NestedTablePart>()
    val text = mutableListOf<TableCellLine>()
    var delta = 0f
    var remaining = room
    for (part in parts) {
        checkCancellation()
        if (part is TableCellLine) {
            text += part.translated(Offset(0f, delta))
            if (part.rect.height > remaining) remaining = height
            remaining -= part.rect.height
            continue
        }
        part as NestedTablePart
        val table = part.piece.table
        val flow = TablePageFlow(table, height, checkCancellation)
        var y = part.rect.top + delta
        var cursor = 0
        while (!flow.done) {
            val piece = flow.take(remaining, remaining == height) { 0f }
            if (piece == null) {
                remaining = height
                continue
            }
            val source = if (flow.done) part.sourceText.substring(cursor) else piece.cellSource()
            cursor += source.length
            val rect = part.rect.copy(top = y, bottom = y + piece.height)
            fragments += NestedTablePart(piece.forPainting(), rect, source)
            y = rect.bottom
            remaining = if (flow.done) remaining - piece.height else height
        }
        delta = y - part.rect.bottom
    }
    return copy(lines = text, nested = fragments)
}

private fun TablePiece.cellSource(): String = source ?: buildString {
    table.caption?.lines?.forEach { append(it.sourceText) }
    for (cell in table.cells) if (cell.row in startRow until endRow) {
        cell.parts.forEach { append(it.sourceText) }
    }
}

private fun TablePiece.forPainting(): TablePiece {
    val visible = table.cells.filter { cell ->
        cell.row < endRow && (cell.row + cell.rowspan > startRow || cell.row < table.headerRowCount)
    }
    return TablePiece(table.copy(cells = visible), startRow, endRow, headerOffset, source = "")
}
