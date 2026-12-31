package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.resolveBlockMargins
import dev.composeepub.demo.css.resolveBoxWidth

/** 内表每片是外格内不可再切的排版单元，重复表头只参与绘制。 */
internal data class NestedTablePart(
    val piece: TablePiece,
    override val rect: Rect,
    override val sourceText: String,
    val starts: Boolean = true,
    val ends: Boolean = true,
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
        val background = readerPaintBackground(content.parentBackground, content.cell.style.backgroundColor)
        val lines = mutableListOf<TableCellLine>()
        var index = 0
        while (index < blocks.size) {
            checkCancellation()
            val block = blocks[index]
            if (block.innerContainer != null) {
                val end = index + block.innerParagraphs
                val limit = blocks.getOrNull(end)?.paragraph?.firstOffset ?: content.endOffset
                if (!addTable(blocks.subList(index, end), limit, background)) return null
                index = end
                continue
            }
            val start = index
            while (index < blocks.size && blocks[index].innerContainer == null) index++
            val text = content.copy(paragraphs = blocks.subList(start, index))
            val layout = measureTableCellContent(text, width, paragraphs, checkCancellation, maxLineHeight = height)
            lines += layout.lines.map { it.translated(Offset(0f, top)) }
            top += layout.height
        }
        return TableCellContentLayout(top, lines, nested)
    }

    private fun addTable(blocks: List<TableCellParagraph>, limit: Int, background: UInt?): Boolean {
        val block = blocks.first()
        val node = checkNotNull(block.innerContainer)
        val style = node.style
        val available = style.resolveBoxWidth(width).coerceAtMost(width)
        if (available <= 0f) return false
        val box = FlowBox(0f, available, height, false, readerPaintBackground(background, style.backgroundColor))
        val table = if (style.display == CssDisplay.Flex || style.display == CssDisplay.Grid) {
            FlexLayout(paragraphs, images, checkCancellation, height.toInt())
                .measureCell(node, box, blocks, limit, width) ?: return false
        } else TableLayout(paragraphs, images, checkCancellation, height.toInt())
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

/** 外格可能在任意一条旁行后断开，每次只取当前格片实际容得下的内容。 */
internal class NestedCellFlow(
    private val cell: MeasuredTableCell,
    private val height: Float,
    private val checkCancellation: () -> Unit,
) {
    private var index = 0
    private var inner: TablePageFlow? = null
    private var consumed = 0
    val pending = StringBuilder()
    val done get() = index == cell.parts.size
    val remainingHeight: Float get() {
        if (done) return 0f
        val current = cell.parts[index].rect
        return cell.parts.last().rect.bottom - current.bottom + (inner?.remainingHeight ?: current.height)
    }

    fun take(rect: Rect, from: Float, room: Float, fullPage: Boolean): MeasuredTableCell {
        val tables = mutableListOf<NestedTablePart>()
        val lines = mutableListOf<TableCellLine>()
        var available = room
        val whole = from == rect.top && room + cell.verticalInset >= rect.height - .01f
        var y = from + if (whole) cell.parts.first().rect.top - cell.rect.top else cell.contentTop
        while (!done) {
            checkCancellation()
            val part = cell.parts[index]
            val fresh = available >= height - .01f || fullPage && tables.isEmpty() && lines.isEmpty()
            val visible = when (part) {
                is TableCellLine -> if (fresh || part.rect.height <= available + .01f) part else break
                is NestedTablePart -> takeTable(part, available, fresh) ?: break
            }
            // 整页只能放下一个内行时，先让出外格上下内边距，避免把文字挤到页外。
            if (fresh && visible.rect.height > available) {
                y = from + ((room + cell.verticalInset - visible.rect.height) / 2).coerceAtLeast(0f)
            }
            val shift = Offset(0f, y - visible.rect.top)
            when (visible) {
                is TableCellLine -> lines += visible.translated(shift)
                is NestedTablePart -> tables += visible.translated(shift)
            }
            pending.append(visible.sourceText)
            if (inner != null) break
            index++
            available -= visible.rect.height
            y += visible.rect.height
        }
        return cell.copy(rect = rect, lines = lines, nested = tables)
    }

    private fun takeTable(part: NestedTablePart, room: Float, fresh: Boolean): NestedTablePart? {
        val flow = inner ?: TablePageFlow(part.piece.table, height, checkCancellation)
        val starts = inner == null
        val piece = flow.take(room, fresh) { 0f } ?: return null
        val source = if (flow.done) part.sourceText.substring(consumed) else piece.cellSource()
        consumed = if (flow.done) 0 else consumed + source.length
        inner = flow.takeUnless { it.done }
        val rect = part.rect.copy(bottom = part.rect.top + piece.height)
        return NestedTablePart(piece.forPainting(), rect, source, starts, flow.done)
    }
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
