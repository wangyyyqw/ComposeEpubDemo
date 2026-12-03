package dev.composeepub.demo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.composeepub.demo.search.ReaderSearchHit

internal data class ReaderSearchPanelActions(
    val changeInput: (String) -> Unit,
    val submit: () -> Unit,
    val select: (ReaderSearchHit) -> Unit,
    val retry: () -> Unit,
    val close: () -> Unit,
)

/** 只消费累计命中与回调；不会把扫描偏移用作显示或导航坐标。 */
@Composable
internal fun ReaderSearchPanel(state: ReaderSearchState, actions: ReaderSearchPanelActions,
    modifier: Modifier = Modifier, enabled: Boolean = true) {
    var collapsed by remember(state.query) { mutableStateOf<Set<Int>>(emptySet()) }
    val groups = remember(state.progress.results) { state.progress.results.groupBy { it.chapterIndex } }
    Surface(modifier.fillMaxSize().semantics { paneTitle = "全文搜索" }, tonalElevation = 3.dp) {
        Column {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("全文搜索", Modifier.padding(vertical = 14.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = actions.close) { Text("返回菜单") }
            }
            OutlinedTextField(state.input, actions.changeInput, Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                label = { Text("搜索原文") }, singleLine = true, enabled = enabled,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { actions.submit() }))
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { actions.changeInput("") }, enabled = enabled && state.input.isNotEmpty()) { Text("清空") }
                TextButton(onClick = actions.submit, enabled = enabled && state.input.trim().isNotEmpty()) { Text("搜索") }
            }
            SearchStatus(state, actions, enabled)
            HorizontalDivider()
            LazyColumn(Modifier.weight(1f)) {
                groups.forEach { (chapter, hits) ->
                    item(key = "chapter-$chapter") {
                        TextButton(onClick = { collapsed = if (chapter in collapsed) collapsed - chapter else collapsed + chapter },
                            modifier = Modifier.fillMaxWidth()) {
                            Text("${if (chapter in collapsed) "展开" else "收起"} · ${hits.first().chapterTitle}（${hits.size}）",
                                Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (chapter !in collapsed) items(hits, key = { "${it.chapterIndex}:${it.charOffset}" }) { hit ->
                        SearchHitRow(hit, state.resolving == hit, enabled && state.resolving == null, actions.select)
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchStatus(state: ReaderSearchState, actions: ReaderSearchPanelActions, enabled: Boolean) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        when {
            state.query.isEmpty() -> ReaderNotice("输入关键词搜索全书原文。")
            state.searching && state.progress.total == 0 -> ReaderNotice("正在准备搜索…")
            else -> {
                ReaderNotice("${if (state.searching) "正在扫描" else "已扫描"} ${state.progress.scanned}/${state.progress.total} 章 · ${state.progress.results.size} 处结果")
                if (!state.searching && state.error == null && state.progress.results.isEmpty()) ReaderNotice("未找到匹配原文。")
            }
        }
        if (state.resolving != null) ReaderNotice("正在核验原文位置…")
        state.error?.let { message ->
            Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = actions.retry, enabled = enabled && state.resolving == null) { Text("重试") }
        }
    }
}

@Composable
private fun SearchHitRow(hit: ReaderSearchHit, resolving: Boolean, enabled: Boolean, select: (ReaderSearchHit) -> Unit) {
    val context = remember(hit) { buildAnnotatedString {
        val start = hit.contextMatchStart
        val end = start + hit.query.length
        append(hit.context.substring(0, start).replace(Regex("\\s+"), " "))
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(hit.context.substring(start, end)) }
        append(hit.context.substring(end).replace(Regex("\\s+"), " "))
    } }
    Column(Modifier.fillMaxWidth().clickable(enabled = enabled) { select(hit) }.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(context, style = MaterialTheme.typography.bodyMedium)
        if (resolving) Text("正在定位…", style = MaterialTheme.typography.labelSmall)
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
}
