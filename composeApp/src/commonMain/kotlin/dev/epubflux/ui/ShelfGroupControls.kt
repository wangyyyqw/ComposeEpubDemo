package dev.epubflux.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.epubflux.library.BookEntry
import dev.epubflux.library.ShelfGroup
import dev.epubflux.library.orderedShelfGroups
import dev.epubflux.library.shelfGroupIds

internal class ShelfGroupActions(
    val onSelect: (String?) -> Unit,
    val onSave: (String?, String, Set<String>, () -> Unit) -> Unit,
    val onDelete: (String, () -> Unit) -> Unit,
    val onMoveBooks: (Set<String>, String?, () -> Unit) -> Unit,
    val onReorder: (List<String>) -> Unit,
)

private data class GroupNameRequest(val group: ShelfGroup? = null, val bookIds: Set<String> = emptySet())

@Composable
internal fun ShelfGroupControls(
    state: BookshelfState,
    actions: ShelfGroupActions,
    onSettings: () -> Unit,
    onTags: () -> Unit,
    onTxtRules: () -> Unit,
) {
    var managing by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    val names = remember(state.groups) { state.groups.associate { it.id to it.name } }
    val current = names[state.activeGroupId] ?: "默认"
    val enabled = state.ready && state.loading == null
    Box {
        Row(
            Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clickable(enabled, "切换分组或管理书架", Role.Button) { expanded = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(current, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.primary, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.bodyMedium)
            Icon(ShelfChevron, null, Modifier.padding(start = 3.dp).size(14.dp), tint = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            fun choose(action: () -> Unit) {
                expanded = false
                action()
            }
            DropdownMenuItem(text = { Text("书架设置") }, onClick = { choose(onSettings) })
            DropdownMenuItem(text = { Text("管理分组") }, onClick = { choose { managing = true } })
            DropdownMenuItem(text = { Text("标签管理") }, onClick = { choose(onTags) })
            DropdownMenuItem(text = { Text("TXT 规则") }, onClick = { choose(onTxtRules) })
            if (state.groups.isNotEmpty()) {
                HorizontalDivider()
                shelfGroupIds(state.books, state.groups, state.preferences.groupOrder).forEach { id ->
                    DropdownMenuItem(text = { Text(names[id] ?: "默认") }, enabled = id != state.activeGroupId,
                        onClick = { choose { actions.onSelect(id) } })
                }
            }
        }
    }
    if (managing) GroupManagerDialog(state, actions) { managing = false }
}

@Composable
private fun GroupManagerDialog(state: BookshelfState, actions: ShelfGroupActions, onClose: () -> Unit) {
    var editing by remember { mutableStateOf<GroupNameRequest?>(null) }
    var deleting by remember { mutableStateOf<ShelfGroup?>(null) }
    val enabled = state.loading == null
    AlertDialog(
        onDismissRequest = { if (enabled) onClose() },
        title = { Text("管理分组") },
        confirmButton = { TextButton(onClick = onClose, enabled = enabled) { Text("完成") } },
        dismissButton = { TextButton(onClick = { editing = GroupNameRequest() }, enabled = enabled) { Text("新建分组") } },
        text = { GroupManagerList(state, actions, { editing = GroupNameRequest(it) }, { deleting = it }) },
    )
    editing?.let { GroupNameDialog(state, it, actions, { editing = null }) }
    deleting?.let { DeleteGroupDialog(state, it, actions) { deleting = null } }
}

@Composable
private fun GroupManagerList(state: BookshelfState, actions: ShelfGroupActions, onRename: (ShelfGroup) -> Unit, onDelete: (ShelfGroup) -> Unit) {
    val ordered = orderedShelfGroups(state.groups, state.preferences.groupOrder)
    val enabled = state.loading == null
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (ordered.isEmpty()) Text("尚无自定义分组，可先新建分组，再将书籍移入。")
        ordered.forEachIndexed { index, group ->
            Column(Modifier.fillMaxWidth()) {
                Text(group.name, style = MaterialTheme.typography.titleSmall)
                Text("${state.books.count { it.groupId == group.id }} 本书", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth()) {
                    TextButton(onClick = { actions.onReorder(reorderedGroups(ordered, index, -1)) }, enabled = enabled && index > 0,
                        modifier = Modifier.weight(1f).semantics { contentDescription = "上移分组${group.name}" }) { Text("上移") }
                    TextButton(onClick = { actions.onReorder(reorderedGroups(ordered, index, 1)) }, enabled = enabled && index < ordered.lastIndex,
                        modifier = Modifier.weight(1f).semantics { contentDescription = "下移分组${group.name}" }) { Text("下移") }
                    TextButton(onClick = { onRename(group) }, enabled = enabled, modifier = Modifier.weight(1f)) { Text("重命名") }
                    TextButton(onClick = { onDelete(group) }, enabled = enabled, modifier = Modifier.weight(1f)) { Text("删除") }
                }
            }
        }
        state.error?.let { ReaderNotice(it) }
    }
}

private fun reorderedGroups(groups: List<ShelfGroup>, index: Int, offset: Int): List<String> =
    groups.map { it.id }.toMutableList().apply { add(index + offset, removeAt(index)) }

@Composable
private fun GroupNameDialog(state: BookshelfState, request: GroupNameRequest, actions: ShelfGroupActions, onClose: () -> Unit, onSaved: () -> Unit = onClose) {
    var name by remember(request) { mutableStateOf(request.group?.name.orEmpty()) }
    val enabled = state.loading == null
    AlertDialog(
        onDismissRequest = { if (enabled) onClose() },
        title = { Text(if (request.group == null) "新建分组" else "重命名分组") },
        confirmButton = {
            TextButton(onClick = { actions.onSave(request.group?.id, name, request.bookIds, onSaved) }, enabled = enabled && name.isNotBlank()) {
                Text(if (request.bookIds.isEmpty()) "保存" else "创建并移入")
            }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = enabled) { Text("取消") } },
        text = {
            Column {
                OutlinedTextField(value = name, onValueChange = { name = it }, enabled = enabled, singleLine = true,
                    label = { Text("分组名称") }, modifier = Modifier.fillMaxWidth())
                state.error?.let { ReaderNotice(it) }
            }
        },
    )
}

@Composable
private fun DeleteGroupDialog(state: BookshelfState, group: ShelfGroup, actions: ShelfGroupActions, onClose: () -> Unit) {
    val enabled = state.loading == null
    AlertDialog(
        onDismissRequest = { if (enabled) onClose() },
        title = { Text("删除分组「${group.name}」？") },
        confirmButton = { TextButton(onClick = { actions.onDelete(group.id, onClose) }, enabled = enabled) { Text("删除分组") } },
        dismissButton = { TextButton(onClick = onClose, enabled = enabled) { Text("取消") } },
        text = {
            Column {
                Text("只删除分组，书籍会移回「默认」分组，原书、封面和阅读进度保留。")
                state.error?.let { ReaderNotice(it) }
            }
        },
    )
}

@Composable
internal fun ShelfBookGroupDialog(state: BookshelfState, book: BookEntry, actions: ShelfGroupActions, onClose: () -> Unit) {
    ShelfBooksGroupDialog(state, setOf(book.id), actions, onClose)
}

@Composable
internal fun ShelfCreateGroupDialog(state: BookshelfState, ids: Set<String>, actions: ShelfGroupActions, onClose: () -> Unit) {
    GroupNameDialog(state, GroupNameRequest(bookIds = ids), actions, onClose)
}

@Composable
internal fun ShelfBooksGroupDialog(state: BookshelfState, ids: Set<String>, actions: ShelfGroupActions, onClose: () -> Unit) {
    var creating by remember { mutableStateOf(false) }
    val enabled = state.loading == null
    AlertDialog(
        onDismissRequest = { if (enabled) onClose() },
        title = { Text(if (ids.size == 1) "移动《${state.books.firstOrNull { it.id in ids }?.title.orEmpty()}》" else "移动 ${ids.size} 本书") },
        confirmButton = { TextButton(onClick = onClose, enabled = enabled) { Text("取消") } },
        dismissButton = { TextButton(onClick = { creating = true }, enabled = enabled) { Text("新建分组") } },
        text = { BookGroupOptions(state, ids, actions, onClose) },
    )
    if (creating) GroupNameDialog(state, GroupNameRequest(bookIds = ids), actions,
        onClose = { creating = false }, onSaved = { creating = false; onClose() })
}

@Composable
private fun BookGroupOptions(state: BookshelfState, ids: Set<String>, actions: ShelfGroupActions, onClose: () -> Unit) {
    val enabled = state.loading == null
    val current = state.books.filter { it.id in ids }.map { it.groupId }.distinct()
    val groups = orderedShelfGroups(state.groups, state.preferences.groupOrder)
    val names = groups.associate { it.id to it.name }
    Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
        (listOf<String?>(null) + groups.map { it.id }).forEach { id ->
            val selected = current.size == 1 && current.single() == id
            Row(Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton,
                onClick = { actions.onMoveBooks(ids, id, onClose) }).padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = selected, onClick = null, enabled = enabled)
                Text(names[id] ?: "默认")
            }
        }
        state.error?.let { ReaderNotice(it) }
    }
}
