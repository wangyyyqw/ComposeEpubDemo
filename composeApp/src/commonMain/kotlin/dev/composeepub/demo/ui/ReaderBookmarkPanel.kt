package dev.composeepub.demo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.composeepub.demo.library.ReaderBookmark

internal sealed interface ReaderBookmarkPanelState {
    data object Loading : ReaderBookmarkPanelState
    data class Failed(val message: String) : ReaderBookmarkPanelState
    data class Ready(
        val bookmarks: List<ReaderBookmark>,
        val pendingIds: Set<String> = emptySet(),
        val error: String? = null,
    ) : ReaderBookmarkPanelState
}

/** 宿主负责串行存储和真实 CFI 导航；只有保存成功后才替换面板列表。 */
internal data class ReaderBookmarkPanelActions(
    val select: (ReaderBookmark) -> Unit,
    val remove: (ReaderBookmark) -> Unit,
    val retry: () -> Unit,
    val close: () -> Unit,
)

/** 纯输入面板，不持有书库、会话或异步任务，不改变正文可用尺寸。 */
@Composable
internal fun ReaderBookmarkPanel(
    state: ReaderBookmarkPanelState,
    actions: ReaderBookmarkPanelActions,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Surface(modifier.fillMaxWidth().pointerInput(Unit) { detectTapGestures {} }
        .semantics { paneTitle = "书签" }, tonalElevation = 3.dp) {
        Column {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("书签", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = actions.close) { Text("关闭") }
            }
            HorizontalDivider()
            when (state) {
                ReaderBookmarkPanelState.Loading -> ReaderNotice("正在读取书签…", Modifier.padding(24.dp))
                is ReaderBookmarkPanelState.Failed -> BookmarkFailure(state.message, actions.retry, enabled)
                is ReaderBookmarkPanelState.Ready -> BookmarkList(state, actions, enabled)
            }
        }
    }
}

@Composable
private fun BookmarkList(state: ReaderBookmarkPanelState.Ready, actions: ReaderBookmarkPanelActions, enabled: Boolean) {
    state.error?.let { BookmarkFailure(it, actions.retry, enabled) }
    if (state.bookmarks.isEmpty()) {
        ReaderNotice("暂无书签", Modifier.padding(24.dp))
        return
    }
    LazyColumn {
        items(state.bookmarks, key = { it.id }) { bookmark ->
            val available = enabled && bookmark.id !in state.pendingIds
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable(enabled = available) { actions.select(bookmark) }
                    .padding(vertical = 12.dp, horizontal = 4.dp)) {
                    Text(bookmark.label.ifBlank { "未命名书签" }, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium)
                    Text("第 ${bookmark.chapterIndex + 1} 章", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { actions.remove(bookmark) }, enabled = available,
                    modifier = Modifier.semantics { contentDescription = "删除书签：${bookmark.label.ifBlank { "未命名书签" }}" }) {
                    Text(if (bookmark.id in state.pendingIds) "处理中…" else "删除")
                }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun BookmarkFailure(message: String, retry: () -> Unit, enabled: Boolean) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = retry, enabled = enabled) { Text("重试") }
    }
}
