package dev.composeepub.demo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.composeepub.demo.library.BookEntry
import dev.composeepub.demo.library.ShelfTag

internal class ShelfTagActions(
    val onCreate: (String, (ShelfTag?, String?) -> Unit) -> Unit,
    val onRename: (String, String, (Boolean, String?) -> Unit) -> Unit,
    val onDelete: (String, (Boolean, String?) -> Unit) -> Unit,
    val onSetBookTags: (String, Set<String>, List<String>, (BookEntry?, String?) -> Unit) -> Unit,
)

internal data class ShelfTagDraft(
    val selectedIds: Set<String>,
    val newNames: List<String> = emptyList(),
) {
    fun toggle(id: String, selected: Boolean): ShelfTagDraft = copy(
        selectedIds = if (selected) selectedIds + id else selectedIds - id,
    )

    fun add(name: String, tags: List<ShelfTag>): ShelfTagDraft {
        val normalized = name.trim()
        if (normalized.isEmpty()) return this
        val existing = tags.firstOrNull { it.name == normalized }
        return if (existing != null) copy(selectedIds = selectedIds + existing.id)
        else if (normalized in newNames) this else copy(newNames = newNames + normalized)
    }

    fun removeNew(name: String): ShelfTagDraft = copy(newNames = newNames - name)

    fun cancel(book: BookEntry): ShelfTagDraft = ShelfTagDraft(book.tagIds)
}

@Composable
internal fun ShelfTagManagerDialog(state: BookshelfState, actions: ShelfTagActions, onClose: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<ShelfTag?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ShelfTag?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val enabled = state.loading == null && !busy
    val visible = state.tags.filter { it.name.contains(query.trim(), ignoreCase = true) }
    val counts = state.books.flatMap { it.tagIds }.groupingBy { it }.eachCount()

    AlertDialog(
        onDismissRequest = { if (enabled) onClose() },
        title = { Text("标签管理") },
        confirmButton = { TextButton(onClick = onClose, enabled = enabled) { Text("完成") } },
        dismissButton = { TextButton(onClick = { creating = true; error = null }, enabled = enabled) { Text("新建标签") } },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("共 ${state.tags.size} 个标签", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    enabled = enabled,
                    singleLine = true,
                    label = { Text("搜索标签") },
                    modifier = Modifier.fillMaxWidth(),
                )
                when {
                    state.tags.isEmpty() -> Text("暂无标签，可新建标签开始整理。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    visible.isEmpty() -> Text("没有匹配的标签。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> visible.forEach { tag ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(tag.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("${counts[tag.id] ?: 0} 本书", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { editing = tag; error = null }, enabled = enabled) { Text("重命名") }
                            TextButton(onClick = { deleting = tag; error = null }, enabled = enabled) { Text("删除") }
                        }
                    }
                }
                error?.let { ReaderNotice(it, Modifier.fillMaxWidth()) }
                if (busy) ReaderNotice("正在保存标签…", Modifier.fillMaxWidth())
            }
        },
    )

    if (creating || editing != null) {
        val tag = editing
        ShelfTagNameDialog(
            initialName = tag?.name.orEmpty(),
            title = if (tag == null) "新建标签" else "重命名标签",
            enabled = state.loading == null,
            onDismiss = { creating = false; editing = null },
        ) { name, finish ->
            busy = true
            error = null
            if (tag == null) actions.onCreate(name) { created, failure ->
                busy = false
                if (created != null) { creating = false; finish(null) }
                else { error = failure ?: "标签保存失败，请重试。"; finish(error) }
            } else actions.onRename(tag.id, name) { saved, failure ->
                busy = false
                if (saved) { editing = null; finish(null) } else { error = failure ?: "标签重命名失败，请重试。"; finish(error) }
            }
        }
    }
    deleting?.let { tag ->
        val count = counts[tag.id] ?: 0
        AlertDialog(
            onDismissRequest = { if (enabled) deleting = null },
            title = { Text("删除标签「${tag.name}」？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("将从全书库删除此标签，目前关联 $count 本书。书籍和阅读记录会保留。此操作无法撤销。")
                    error?.let { ReaderNotice(it) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    busy = true
                    error = null
                    actions.onDelete(tag.id) { deleted, failure ->
                        busy = false
                        if (deleted) deleting = null else error = failure ?: "标签删除失败，请重试。"
                    }
                }, enabled = enabled) { Text(if (busy) "删除中…" else "删除标签") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }, enabled = enabled) { Text("取消") } },
        )
    }
}

@Composable
private fun ShelfTagNameDialog(
    initialName: String,
    title: String,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, (String?) -> Unit) -> Unit,
) {
    var name by remember(title, initialName) { mutableStateOf(initialName) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (enabled && !saving) onDismiss() },
        title = { Text(title) },
        confirmButton = {
            TextButton(onClick = {
                saving = true
                onSave(name.trim()) { failure ->
                    saving = false
                    error = failure
                }
            }, enabled = enabled && !saving && name.isNotBlank()) { Text(if (saving) "保存中…" else "保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = enabled && !saving) { Text("取消") } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; error = null },
                    enabled = enabled && !saving,
                    singleLine = true,
                    label = { Text("标签名称") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(if (title == "新建标签") "同名标签会直接复用。" else "重命名会影响全书库中使用此标签的书籍。", style = MaterialTheme.typography.bodySmall)
                error?.let { ReaderNotice(it, Modifier.fillMaxWidth()) }
            }
        },
    )
}

@Composable
internal fun ShelfBookTagsDialog(state: BookshelfState, book: BookEntry, actions: ShelfTagActions, onClose: () -> Unit) {
    var draft by remember(book.id) { mutableStateOf(ShelfTagDraft(book.tagIds)) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val enabled = state.loading == null && !busy
    val normalized = query.trim()
    val existing = state.tags.firstOrNull { it.name == normalized }
    val alreadySelected = existing?.id?.let { it in draft.selectedIds } == true || normalized in draft.newNames
    val visible = state.tags.filter { it.name.contains(normalized, ignoreCase = true) }
    val dirty = draft.selectedIds != book.tagIds || draft.newNames.isNotEmpty()
    val cancel = { draft = draft.cancel(book); onClose() }

    AlertDialog(
        onDismissRequest = { if (enabled) cancel() },
        title = { Text("编辑《${book.title}》的标签", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        confirmButton = {
            TextButton(onClick = {
                busy = true
                error = null
                actions.onSetBookTags(book.id, draft.selectedIds, draft.newNames) { saved, failure ->
                    busy = false
                    if (saved != null) onClose() else error = failure ?: "标签保存失败，草稿已保留，请重试。"
                }
            }, enabled = enabled && dirty) { Text(if (busy) "保存中…" else "保存标签") }
        },
        dismissButton = { TextButton(onClick = cancel, enabled = enabled) { Text("取消") } },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("本书标签", style = MaterialTheme.typography.titleSmall)
                Text("已选 ${draft.selectedIds.size + draft.newNames.size} 个，点击已选标签可移除。", style = MaterialTheme.typography.bodySmall)
                if (draft.selectedIds.isEmpty() && draft.newNames.isEmpty()) {
                    Text("本书暂无标签。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                state.tags.filter { it.id in draft.selectedIds }.forEach { tag ->
                    FilterChip(
                        selected = true,
                        onClick = { draft = draft.toggle(tag.id, false) },
                        enabled = enabled,
                        label = { Text(tag.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
                draft.newNames.forEach { name ->
                    FilterChip(
                        selected = true,
                        onClick = { draft = draft.removeNew(name) },
                        enabled = enabled,
                        label = { Text("$name（新建）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
                Text("搜索或新建标签", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    enabled = enabled,
                    singleLine = true,
                    label = { Text("标签名称") },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (normalized.isNotEmpty()) {
                    TextButton(
                        onClick = { draft = draft.add(normalized, state.tags); query = ""; error = null },
                        enabled = enabled && !alreadySelected,
                    ) { Text(if (alreadySelected) "已添加到本书" else if (existing != null) "添加已有标签" else "创建并添加标签") }
                }
                when {
                    state.tags.isEmpty() && normalized.isEmpty() -> Text("暂无标签，输入名称即可创建。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    visible.isEmpty() && normalized.isNotEmpty() -> Text("没有匹配的标签，可创建并添加。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> visible.forEach { tag ->
                        val selected = tag.id in draft.selectedIds
                        FilterChip(
                            selected = selected,
                            onClick = { draft = draft.toggle(tag.id, !selected); error = null },
                            enabled = enabled,
                            label = { Text(tag.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
                error?.let { ReaderNotice(it, Modifier.fillMaxWidth()) }
                if (busy) ReaderNotice("正在保存标签…", Modifier.fillMaxWidth())
            }
        },
    )
}
