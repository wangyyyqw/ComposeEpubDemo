package dev.epubflux.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.epubflux.library.BookEntry
import dev.epubflux.library.ShelfStack
import dev.epubflux.library.ShelfTag
import dev.epubflux.library.stackBooksByTags

internal data class ShelfStackViewContext(
    val groupId: String?,
    val query: String,
    val stackingEnabled: Boolean,
    val selectionActive: Boolean,
)

internal data class ShelfStackNavigation(
    val context: ShelfStackViewContext,
    val expandedTagId: String? = null,
) {
    fun enter(tagId: String) = copy(expandedTagId = tagId)
    fun back() = copy(expandedTagId = null)
    fun forContext(next: ShelfStackViewContext) = if (context == next) this else ShelfStackNavigation(next)
    fun expandedStack(stacks: List<ShelfStack>): ShelfStack? = expandedTagId?.let { id -> stacks.firstOrNull { it.tag?.id == id } }
}

internal fun shelfStacksForVisibleBooks(
    visibleBooks: List<BookEntry>,
    tags: List<ShelfTag>,
    stackingEnabled: Boolean,
    selectionActive: Boolean,
): List<ShelfStack> = if (stackingEnabled && !selectionActive) {
    stackBooksByTags(visibleBooks, tags)
} else {
    visibleBooks.map { ShelfStack(listOf(it)) }
}

@Composable
internal fun ShelfStackCard(stack: ShelfStack, state: BookshelfState, onOpen: (String) -> Unit) {
    val tag = checkNotNull(stack.tag)
    Column(
        Modifier.fillMaxWidth().clickable(enabled = state.loading == null, role = Role.Button,
            onClickLabel = "展开标签${tag.name}中的${stack.books.size}本书", onClick = { onOpen(tag.id) }),
    ) {
        ShelfCoverFrame {
            Column(Modifier.fillMaxSize().padding(4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                stack.books.take(4).chunked(2).forEach { pair ->
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        pair.forEach { book ->
                            Box(Modifier.weight(1f)) { ShelfCover(book, state.covers[book.id]) }
                        }
                        if (pair.size == 1) Box(Modifier.weight(1f))
                    }
                }
            }
        }
        ShelfCaption("${tag.name} · ${stack.books.size}")
    }
}

@Composable
internal fun ShelfStackRow(stack: ShelfStack, state: BookshelfState, onOpen: (String) -> Unit) {
    val tag = checkNotNull(stack.tag)
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth().clickable(
            enabled = state.loading == null,
            role = Role.Button,
            onClickLabel = "展开标签${tag.name}中的${stack.books.size}本书",
            onClick = { onOpen(tag.id) },
        ).semantics { contentDescription = "标签${tag.name}，${stack.books.size}本书" },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ShelfStackCovers(stack.books, state.covers)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(tag.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Text("${stack.books.size} 本书", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ShelfStackCovers(books: List<BookEntry>, covers: Map<String, androidx.compose.ui.graphics.ImageBitmap>) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        books.take(3).forEach { book ->
            Box(Modifier.width(36.dp).height(56.dp).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                covers[book.id]?.let { Image(it, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
            }
        }
    }
}

@Composable
internal fun ShelfStackPageHeader(stack: ShelfStack, enabled: Boolean, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onBack, enabled = enabled) { Text("返回书架") }
        Column(Modifier.weight(1f)) {
            Text(stack.tag?.name.orEmpty(), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${stack.books.size} 本书", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
