package dev.epubflux.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.epubflux.library.BookEntry
import dev.epubflux.library.projectShelf

/** 选择只在本次书架交互中存在；切组、搜索不丢弃人工选择。 */
internal data class ShelfSelection(val active: Boolean = false, val ids: Set<String> = emptySet()) {
    fun toggleMode(): ShelfSelection = if (active) ShelfSelection() else copy(active = true)

    fun toggle(id: String): ShelfSelection = copy(active = true, ids = if (id in ids) ids - id else ids + id)

    fun toggleAll(visible: List<BookEntry>): ShelfSelection {
        if (visible.isEmpty()) return this
        val visibleIds = visible.map { it.id }.toSet()
        return copy(active = true, ids = if (ids.containsAll(visibleIds)) emptySet() else visibleIds)
    }

    fun retain(books: List<BookEntry>): ShelfSelection {
        val validIds = books.filter { it.removedAt == null }.map { it.id }.toSet()
        return if (validIds.isEmpty()) ShelfSelection() else copy(ids = ids.intersect(validIds))
    }
}

internal class ShelfSelectionActions(
    val onToggleMode: () -> Unit,
    val onSelectAll: () -> Unit,
    val onRemove: (() -> Unit) -> Unit,
)

@Composable
internal fun ShelfSelectionControls(state: BookshelfState, actions: ShelfSelectionActions, groups: ShelfGroupActions) {
    if (!state.selection.active) return
    var creating by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val visible = projectShelf(state.books, state.preferences, state.query, state.activeGroupId)
    val all = visible.isNotEmpty() && visible.all { it.id in state.selection.ids }
    val enabled = state.loading == null
    val selected = enabled && state.selection.ids.isNotEmpty()
    Row(Modifier.fillMaxWidth().semantics { contentDescription = "已选择 ${state.selection.ids.size} 本书" }) {
        TextButton(onClick = actions.onSelectAll, enabled = enabled && visible.isNotEmpty(),
            contentPadding = PaddingValues(horizontal = 2.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
            Text(if (all) "取消全选" else "全选")
        }
        TextButton(onClick = { creating = true }, enabled = selected,
            contentPadding = PaddingValues(horizontal = 2.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
            Text("新建分组")
        }
        TextButton(onClick = { moving = true }, enabled = selected, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("移组") }
        TextButton(onClick = { removing = true }, enabled = selected, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("移除") }
    }
    if (creating) ShelfCreateGroupDialog(state, state.selection.ids, groups) { creating = false }
    if (moving) ShelfBooksGroupDialog(state, state.selection.ids, groups) { moving = false }
    if (removing) RemoveBooksDialog(state, actions) { removing = false }
}

@Composable
private fun RemoveBooksDialog(state: BookshelfState, actions: ShelfSelectionActions, onClose: () -> Unit) {
    val enabled = state.loading == null
    AlertDialog(
        onDismissRequest = { if (enabled) onClose() },
        title = { Text("移除选中的 ${state.selection.ids.size} 本书？") },
        confirmButton = { TextButton(onClick = { actions.onRemove(onClose) }, enabled = enabled) { Text("移除") } },
        dismissButton = { TextButton(onClick = onClose, enabled = enabled) { Text("取消") } },
        text = {
            Column {
                Text("将从书架移除并删除原书文件，保留封面和阅读进度。重新导入同一文件可恢复。")
                state.error?.let { ReaderNotice(it) }
            }
        },
    )
}
