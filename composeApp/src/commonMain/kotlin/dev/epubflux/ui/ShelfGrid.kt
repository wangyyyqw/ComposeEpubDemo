package dev.epubflux.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.epubflux.library.BookEntry

@Composable
internal fun ShelfGrid(state: LazyGridState, content: LazyGridScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = state,
            columns = GridCells.Fixed((maxWidth / 116.dp).toInt().coerceAtLeast(3)),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
internal fun BookCard(book: BookEntry, state: BookshelfState, actions: BookshelfActions, onDetails: (BookEntry) -> Unit) {
    val selecting = state.selection.active
    val selected = book.id in state.selection.ids
    val enabled = state.loading == null
    Column(
        Modifier.combinedClickable(
            enabled = enabled, role = if (selecting) Role.Checkbox else Role.Button,
            onClick = { actions.onOpen(book) },
            onLongClickLabel = if (selecting) null else "查看书籍概览",
            onLongClick = if (selecting) null else ({ onDetails(book) }),
        ).semantics(mergeDescendants = true) {
            if (!state.preferences.showTitles) contentDescription = book.title
            if (selecting) toggleableState = ToggleableState(selected)
        },
    ) {
        ShelfCoverFrame {
            ShelfCover(book, state.covers[book.id])
            if (selecting) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (selected) 0.25f else 0.08f))
                    .padding(6.dp), contentAlignment = Alignment.TopEnd) {
                    Checkbox(selected, onCheckedChange = null, enabled = enabled,
                        modifier = Modifier.size(20.dp).background(Color.White, RoundedCornerShape(3.dp)))
                }
            }
        }
        if (state.preferences.showTitles) ShelfCaption(book.title)
    }
}

@Composable
internal fun ShelfCoverFrame(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().aspectRatio(0.68f).shadow(2.dp, RoundedCornerShape(4.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) { content() }
}

@Composable
internal fun ShelfCaption(title: String) {
    Text(title, Modifier.fillMaxWidth().padding(top = 5.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Medium,
        fontSize = 13.sp, lineHeight = 19.sp,
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
}

private val clothColors = listOf(Color(0xFF245564), Color(0xFF774439), Color(0xFF34435A), Color(0xFF495D4D))

@Composable
internal fun ShelfCover(book: BookEntry, cover: ImageBitmap?) {
    if (cover != null) {
        Image(cover, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        return
    }
    val cloth = clothColors[book.id.hashCode().mod(clothColors.size)]
    Box(Modifier.fillMaxSize().background(cloth), contentAlignment = Alignment.Center) {
        Box(Modifier.align(Alignment.CenterStart).padding(start = 5.dp).fillMaxHeight().width(1.dp)
            .background(Color.White.copy(alpha = 0.25f)))
        Column(Modifier.padding(horizontal = 10.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(book.title, fontFamily = FontFamily.Serif, color = Color.White, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (book.author.isNotBlank()) Text(book.author, color = Color.White.copy(alpha = 0.8f),
                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
