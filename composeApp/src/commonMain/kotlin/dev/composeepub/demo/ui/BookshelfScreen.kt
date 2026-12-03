package dev.composeepub.demo.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.composeepub.demo.library.BookEntry

internal data class BookshelfState(
    val books: List<BookEntry> = emptyList(),
    val covers: Map<String, ImageBitmap> = emptyMap(),
    val loading: String? = "正在载入书架…",
    val error: String? = null,
    val ready: Boolean = false,
)

@Composable
internal fun BookshelfScreen(
    state: BookshelfState,
    onImport: () -> Unit,
    onOpen: (BookEntry) -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        BookshelfHeader(state, onImport)
        state.loading?.let { message ->
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ReaderNotice(message, Modifier.weight(1f).padding(vertical = 8.dp))
                TextButton(onClick = onCancel) { Text("取消") }
            }
        }
        state.error?.let { ReaderNotice(it, Modifier.fillMaxWidth().padding(vertical = 12.dp)) }
        when {
            !state.ready && state.loading == null -> Button(onClick = onRetry) { Text("重新载入书架") }
            state.ready && state.books.isEmpty() -> EmptyBookshelf(Modifier.weight(1f))
            state.books.isNotEmpty() -> LazyVerticalGrid(
                columns = GridCells.Adaptive(144.dp),
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(state.books, key = { it.id }) { book ->
                    BookCard(book, state.covers[book.id], state.loading == null) { onOpen(book) }
                }
            }
        }
    }
}

@Composable
private fun BookshelfHeader(state: BookshelfState, onImport: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("书架", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            Text("${state.books.size} 本书", style = MaterialTheme.typography.bodySmall)
        }
        Button(onClick = onImport, enabled = state.ready && state.loading == null) { Text("导入 EPUB") }
    }
}

@Composable
private fun EmptyBookshelf(modifier: Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("书架还没有书", style = MaterialTheme.typography.titleMedium)
            ReaderNotice("导入 EPUB 后保存在此设备，退出后可继续阅读。")
        }
    }
}

@Composable
private fun BookCard(book: BookEntry, cover: ImageBitmap?, enabled: Boolean, onOpen: () -> Unit) {
    Card(
        onClick = onOpen,
        enabled = enabled,
        colors = CardDefaults.cardColors(containerColor = ReaderPaperColor),
        modifier = Modifier.semantics(mergeDescendants = true) {},
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(0.70f).background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (cover != null) Image(cover, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                else Text("无封面", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            Text(book.author.ifBlank { "作者未知" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if (book.cfi == null) "未开始" else "继续阅读", style = MaterialTheme.typography.labelMedium)
        }
    }
}
