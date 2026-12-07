package dev.composeepub.demo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.composeepub.demo.library.BookEntry
import dev.composeepub.demo.library.TxtChapterRule
import dev.composeepub.demo.library.TxtRuleHeading
import dev.composeepub.demo.library.TxtRulePreview
import kotlin.random.Random

internal class TxtRuleActions(
    val onSave: (TxtChapterRule, (TxtChapterRule?, String?) -> Unit) -> Unit,
    val onDelete: (String, (Boolean, String?) -> Unit) -> Unit,
    val onSetAutoEnabled: (String, Boolean, (Boolean, String?) -> Unit) -> Unit,
    val onPreview: (String, String, (TxtRulePreview?, String?) -> Unit) -> Unit,
)

@Composable
internal fun TxtRuleManagerDialog(state: BookshelfState, actions: TxtRuleActions, onClose: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var editorSeed by remember { mutableStateOf<TxtChapterRule?>(null) }
    var deleting by remember { mutableStateOf<TxtChapterRule?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val enabled = state.loading == null && !busy
    val parentEnabled = enabled && editorSeed == null && deleting == null
    val visible = state.txtRules.filter { it.name.contains(query.trim(), ignoreCase = true) }

    AlertDialog(
        onDismissRequest = { if (parentEnabled) onClose() },
        title = { Text("TXT 规则管理") },
        confirmButton = { TextButton(onClick = onClose, enabled = parentEnabled) { Text("完成") } },
        dismissButton = {
            TextButton(
                onClick = {
                    editorSeed = newTxtRule()
                    error = null
                },
                enabled = parentEnabled,
            ) { Text("新建规则") }
        },
        text = {
            Column(
                Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("共 ${state.txtRules.size} 条规则", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    enabled = parentEnabled,
                    singleLine = true,
                    label = { Text("搜索规则") },
                    modifier = Modifier.fillMaxWidth(),
                )
                when {
                    state.txtRules.isEmpty() -> Text(
                        "暂无规则，可新建一条用于预览 TXT 目录。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    visible.isEmpty() -> Text("没有匹配的规则。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> visible.forEach { rule ->
                        TxtRuleRow(
                            rule = rule,
                            enabled = parentEnabled,
                            onEdit = { editorSeed = rule; error = null },
                            onDelete = { deleting = rule; error = null },
                            onAutoEnabled = { checked ->
                                busy = true
                                error = null
                                actions.onSetAutoEnabled(rule.id, checked) { success, failure ->
                                    busy = false
                                    if (!success) error = failure ?: "自动规则设置失败，请重试。"
                                }
                            },
                        )
                    }
                }
                if (editorSeed == null && deleting == null) {
                    (error ?: state.txtRuleError)?.let { ReaderNotice(it, Modifier.fillMaxWidth()) }
                }
                if (busy) ReaderNotice("正在处理规则…", Modifier.fillMaxWidth())
            }
        },
    )

    editorSeed?.let { seed ->
        TxtRuleEditorDialog(
            initialRule = seed,
            enabled = state.loading == null && !busy,
            busy = busy,
            error = error,
            onChange = { error = null },
            onDismiss = { if (!busy && state.loading == null) editorSeed = null },
            onSave = { rule ->
                busy = true
                error = null
                actions.onSave(rule) { saved, failure ->
                    busy = false
                    if (saved != null) {
                        editorSeed = null
                        error = null
                    } else {
                        error = failure ?: "规则保存失败，草稿已保留，请重试。"
                    }
                }
            },
        )
    }

    deleting?.let { rule ->
        AlertDialog(
            onDismissRequest = { if (enabled) deleting = null },
            title = { Text("删除规则「${rule.name}」？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("只删除这条规则，不会修改书籍或阅读进度。此操作无法撤销。")
                    error?.let { ReaderNotice(it, Modifier.fillMaxWidth()) }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        busy = true
                        error = null
                        actions.onDelete(rule.id) { success, failure ->
                            busy = false
                            if (success) deleting = null
                            else error = failure ?: "规则删除失败，请重试。"
                        }
                    },
                    enabled = enabled,
                ) { Text(if (busy) "删除中…" else "删除规则") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }, enabled = enabled) { Text("取消") } },
        )
    }
}

@Composable
private fun TxtRuleRow(
    rule: TxtChapterRule,
    enabled: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onAutoEnabled: (Boolean) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(rule.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "章：${rule.pattern} · ${if (rule.volumePattern.isNullOrBlank()) "无分卷正则" else "含分卷正则"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(checked = rule.autoEnabled, onCheckedChange = onAutoEnabled, enabled = enabled)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onEdit, enabled = enabled) { Text("编辑") }
            TextButton(onClick = onDelete, enabled = enabled) { Text("删除") }
        }
    }
}

@Composable
private fun TxtRuleEditorDialog(
    initialRule: TxtChapterRule,
    enabled: Boolean,
    busy: Boolean,
    error: String?,
    onChange: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (TxtChapterRule) -> Unit,
) {
    var name by remember(initialRule) { mutableStateOf(initialRule.name) }
    var pattern by remember(initialRule) { mutableStateOf(initialRule.pattern) }
    var volumePattern by remember(initialRule) { mutableStateOf(initialRule.volumePattern.orEmpty()) }
    var caseSensitive by remember(initialRule) { mutableStateOf(initialRule.caseSensitive) }
    val canSave = enabled && name.isNotBlank() && pattern.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialRule.name.isBlank()) "新建 TXT 规则" else "编辑 TXT 规则") },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        initialRule.copy(
                            name = name.trim(),
                            pattern = pattern,
                            volumePattern = volumePattern.trim().ifBlank { null },
                            caseSensitive = caseSensitive,
                        ),
                    )
                },
                enabled = canSave,
            ) { Text(if (busy) "保存中…" else "保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = enabled) { Text("取消") } },
        text = {
            Column(
                Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; onChange() },
                    enabled = enabled,
                    singleLine = true,
                    label = { Text("规则名称") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = pattern,
                    onValueChange = { pattern = it; onChange() },
                    enabled = enabled,
                    singleLine = true,
                    label = { Text("章节正则") },
                    supportingText = { Text("匹配完整原始行") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = volumePattern,
                    onValueChange = { volumePattern = it; onChange() },
                    enabled = enabled,
                    singleLine = true,
                    label = { Text("分卷正则（可选）") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("区分大小写", Modifier.weight(1f))
                    Switch(
                        checked = caseSensitive,
                        onCheckedChange = { caseSensitive = it; onChange() },
                        enabled = enabled,
                    )
                }
                Text(
                    "自动开关只保存规则状态；预览需在预览窗口中显式运行。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                error?.let { ReaderNotice(it, Modifier.fillMaxWidth()) }
                if (busy) ReaderNotice("正在保存规则…", Modifier.fillMaxWidth())
            }
        },
    )
}

@Composable
internal fun TxtRulePreviewDialog(
    book: BookEntry,
    state: BookshelfState,
    actions: TxtRuleActions,
    onClose: () -> Unit,
) {
    var selectedId by remember(book.id) { mutableStateOf(state.txtRules.firstOrNull()?.id) }
    var busy by remember(book.id) { mutableStateOf(false) }
    var preview by remember(book.id) { mutableStateOf<TxtRulePreview?>(null) }
    var error by remember(book.id) { mutableStateOf<String?>(null) }
    val selectedRule = state.txtRules.firstOrNull { it.id == selectedId }
    val enabled = state.loading == null && !busy

    LaunchedEffect(state.txtRules) {
        if (selectedId == null || state.txtRules.none { it.id == selectedId }) {
            selectedId = state.txtRules.firstOrNull()?.id
            preview = null
            error = null
        }
    }

    AlertDialog(
        onDismissRequest = { if (enabled) onClose() },
        title = { Text("预览《${book.title}》的 TXT 规则", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        confirmButton = { TextButton(onClick = onClose, enabled = enabled) { Text("关闭") } },
        text = {
            Column(
                Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.txtRules.isEmpty()) {
                    Text("暂无 TXT 规则，请先新建规则。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text("选择规则", style = MaterialTheme.typography.titleSmall)
                    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        state.txtRules.forEach { rule ->
                            val selected = rule.id == selectedId
                            Row(
                                Modifier.fillMaxWidth().selectable(
                                    selected = selected,
                                    enabled = enabled,
                                    role = Role.RadioButton,
                                    onClick = {
                                        selectedId = rule.id
                                        preview = null
                                        error = null
                                    },
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = selected, onClick = null, enabled = enabled)
                                Column(Modifier.padding(vertical = 4.dp)) {
                                    Text(rule.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        if (rule.autoEnabled) "自动开关已开启" else "自动开关已关闭",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    Button(
                        onClick = {
                            val ruleId = selectedId ?: return@Button
                            busy = true
                            preview = null
                            error = null
                            actions.onPreview(book.id, ruleId) { result, failure ->
                                busy = false
                                if (result != null) preview = result
                                else error = failure ?: "规则预览失败，请重试。"
                            }
                        },
                        enabled = enabled && selectedRule != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (busy) "预览中…" else "运行预览") }
                }
                (error ?: state.txtRuleError)?.let { ReaderNotice(it, Modifier.fillMaxWidth()) }
                if (busy) ReaderNotice("正在读取已提取的正文…", Modifier.fillMaxWidth())
                preview?.let { TxtRulePreviewResult(it) }
            }
        },
    )
}

@Composable
private fun TxtRulePreviewResult(preview: TxtRulePreview) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("命中 ${preview.chapterCount} 章 · ${preview.volumeCount} 卷", style = MaterialTheme.typography.titleSmall)
        if (preview.noMatches) {
            Text("没有匹配的章节或分卷标题。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            preview.headings.forEach { heading -> TxtRuleHeadingRow(heading) }
        }
    }
}

@Composable
private fun TxtRuleHeadingRow(heading: TxtRuleHeading) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            if (heading.isVolume) "卷" else "章",
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelLarge,
        )
        Column(Modifier.padding(start = 8.dp).weight(1f)) {
            Text(heading.title)
            Text(
                "正文块 ${heading.textIndex + 1} · 第 ${heading.lineIndex + 1} 行",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun newTxtRule(): TxtChapterRule = TxtChapterRule(
    id = "txt-rule-${Random.nextLong().toULong().toString(16)}",
    name = "",
    pattern = "",
)
