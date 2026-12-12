package dev.composeepub.demo.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.composeepub.demo.library.BookEntry
import dev.composeepub.demo.library.ShelfGroup
import dev.composeepub.demo.library.ShelfPreferences
import dev.composeepub.demo.library.ShelfSort
import dev.composeepub.demo.library.ShelfStack
import dev.composeepub.demo.library.ShelfTag
import dev.composeepub.demo.library.TxtChapterPreview
import dev.composeepub.demo.library.TxtChapterRule
import dev.composeepub.demo.library.projectShelf

internal data class BookExportMessage(val bookId: String, val text: String)

internal data class BookshelfState(
    val books: List<BookEntry> = emptyList(),
    val covers: Map<String, ImageBitmap> = emptyMap(),
    val loading: String? = "正在载入书架…",
    val error: String? = null,
    val ready: Boolean = false,
    val preferences: ShelfPreferences = ShelfPreferences(),
    val query: String = "",
    val groups: List<ShelfGroup> = emptyList(),
    val activeGroupId: String? = null,
    val selection: ShelfSelection = ShelfSelection(),
    val pendingRemovalCount: Int = 0,
    val importSummary: String? = null,
    val bookExportingId: String? = null,
    val bookExportMessage: BookExportMessage? = null,
    val txtImportPreview: TxtImportPreview? = null,
    val tags: List<ShelfTag> = emptyList(),
    val txtRules: List<TxtChapterRule> = emptyList(),
    val txtRuleError: String? = null,
)

internal data class TxtImportPreview(
    val displayName: String,
    val chapters: TxtChapterPreview,
    val confirming: Boolean = false,
)

internal class BookshelfActions(
    val onImport: () -> Unit,
    val onExport: (BookEntry) -> Unit,
    val onOpen: (BookEntry) -> Unit,
    val onUpdateMetadata: (String, String, String, (BookEntry?, String?) -> Unit) -> Unit,
    val onRetry: () -> Unit,
    val onCancel: () -> Unit,
    val onConfirmTxtPreview: () -> Unit,
    val onCancelTxtPreview: () -> Unit,
    val onPreferencesChange: ((ShelfPreferences) -> ShelfPreferences) -> Unit,
    val txtRules: TxtRuleActions,
)

@Composable
internal fun BookshelfScreen(
    state: BookshelfState,
    actions: BookshelfActions,
    onQueryChange: (String) -> Unit,
    groups: ShelfGroupActions,
    selection: ShelfSelectionActions,
    tags: ShelfTagActions,
    onBack: (@Composable (enabled: Boolean, action: () -> Unit) -> Unit)? = null,
) {
    var settings by remember { mutableStateOf(false) }
    var managingTags by remember { mutableStateOf(false) }
    var managingTxtRules by remember { mutableStateOf(false) }
    var previewingTxtRules by remember { mutableStateOf<BookEntry?>(null) }
    var moving by remember { mutableStateOf<BookEntry?>(null) }
    var details by remember { mutableStateOf<BookEntry?>(null) }
    val stackContext = ShelfStackViewContext(state.activeGroupId, state.query, state.preferences.tagStacking, state.selection.active)
    var rememberedStackNavigation by remember { mutableStateOf(ShelfStackNavigation(stackContext)) }
    val stackNavigation = rememberedStackNavigation.forContext(stackContext)
    SideEffect { rememberedStackNavigation = stackNavigation }
    val visible = remember(state.books, state.preferences, state.query, state.activeGroupId) {
        projectShelf(state.books, state.preferences, state.query, state.activeGroupId)
    }
    val stacks = remember(visible, state.tags, stackContext.stackingEnabled, stackContext.selectionActive) {
        shelfStacksForVisibleBooks(visible, state.tags, stackContext.stackingEnabled, stackContext.selectionActive)
    }
    val expandedStackExists = stackNavigation.expandedStack(stacks) != null
    onBack?.invoke(expandedStackExists || state.loading != null || state.selection.active) {
        if (state.loading != null || state.selection.active) actions.onCancel()
        else if (expandedStackExists) rememberedStackNavigation = stackNavigation.back()
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        BookshelfHeader(state, actions.onImport)
        ShelfSearch(state.query, state.ready && state.loading == null, onQueryChange)
        ShelfToolbar(state, actions.onPreferencesChange, { settings = true }, { managingTags = true }, { managingTxtRules = true }, selection.onToggleMode)
        ShelfGroupControls(state, groups)
        ShelfOperation(state, actions)
        Box(Modifier.weight(1f)) {
            ShelfBooks(state, visible, stacks, stackNavigation.expandedTagId, actions, { moving = it }, { details = it },
                onOpenStack = { rememberedStackNavigation = stackNavigation.enter(it) },
                onBackFromStack = { rememberedStackNavigation = stackNavigation.back() },
                onClear = { onQueryChange("") })
        }
        ShelfSelectionControls(state, selection, groups)
    }
    if (managingTags) ShelfTagManagerDialog(state, tags) { managingTags = false }
    if (managingTxtRules) TxtRuleManagerDialog(state, actions.txtRules) { managingTxtRules = false }
    previewingTxtRules?.let { book ->
        TxtRulePreviewDialog(book, state, actions.txtRules) { previewingTxtRules = null }
    }
    if (settings) ShelfSettings(state, actions.onPreferencesChange) { settings = false }
    state.txtImportPreview?.let { TxtImportPreviewDialog(it, actions.onConfirmTxtPreview, actions.onCancelTxtPreview) }
    moving?.let { ShelfBookGroupDialog(state, it, groups) { moving = null } }
    details?.let { original ->
        val book = state.books.firstOrNull { it.id == original.id } ?: original
        BookDetailDialog(book, state, tags, state.covers[book.id], { details = null }, actions.onUpdateMetadata, actions.onExport,
            onPreviewTxtRules = { details = null; previewingTxtRules = book }) { updated ->
            details = updated
        }
    }
}

@Composable
private fun TxtImportPreviewDialog(preview: TxtImportPreview, onConfirm: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = { if (!preview.confirming) onCancel() },
        title = { Text("TXT 章节预览", style = MaterialTheme.typography.titleLarge) },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !preview.confirming, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (preview.confirming) "准备中…" else "确认导入")
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, enabled = !preview.confirming, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(preview.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("共 ${preview.chapters.chapterCount} 章", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (preview.confirming) "正在准备导入…" else "按当前默认规则预览。确认后会重新读取并转换 TXT，较大文件需要一些时间。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    itemsIndexed(preview.chapters.titles, key = { index, _ -> index }) { index, title ->
                        Text("${index + 1}. $title", Modifier.fillMaxWidth().padding(vertical = 5.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
    )
}

@Composable
private fun ShelfSearch(query: String, enabled: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        enabled = enabled,
        singleLine = true,
        label = { Text("搜索书名或作者") },
        modifier = Modifier.fillMaxWidth(),
        trailingIcon = {
            if (query.isNotEmpty()) TextButton(onClick = { onChange("") }, enabled = enabled) { Text("清除") }
        },
    )
}

@Composable
private fun ShelfToolbar(
    state: BookshelfState,
    onChange: ((ShelfPreferences) -> ShelfPreferences) -> Unit,
    onSettings: () -> Unit,
    onTags: () -> Unit,
    onTxtRules: () -> Unit,
    onSelect: () -> Unit,
) {
    val enabled = state.ready && state.loading == null
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onSettings, enabled = enabled) { Text("书架设置") }
            TextButton(onClick = onTags, enabled = enabled) { Text("标签管理") }
            TextButton(onClick = onTxtRules, enabled = enabled) { Text("TXT 规则") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onSelect, enabled = enabled && state.books.isNotEmpty()) { Text(if (state.selection.active) "退出多选" else "多选") }
            TextButton(onClick = { onChange { it.copy(grid = !it.grid) } }, enabled = enabled) {
                Text(if (state.preferences.grid) "列表视图" else "宫格视图")
            }
        }
    }
}

@Composable
private fun ShelfOperation(state: BookshelfState, actions: BookshelfActions) {
    state.loading?.let { message ->
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ReaderNotice(message, Modifier.weight(1f).padding(vertical = 8.dp))
            TextButton(onClick = actions.onCancel) { Text("取消") }
        }
    }
    state.error?.let { ReaderNotice(it, Modifier.fillMaxWidth().padding(vertical = 12.dp)) }
    state.importSummary?.let { summary ->
        ReaderNotice(
            summary,
            Modifier.fillMaxWidth().heightIn(max = 144.dp).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
        )
    }
    if (state.pendingRemovalCount > 0) ReaderNotice("${state.pendingRemovalCount} 本已移除书籍的原书文件暂未清理，下次启动会重试。")
    if (!state.ready && state.loading == null) Button(onClick = actions.onRetry) { Text("重新载入书架") }
}

@Composable
private fun ShelfBooks(
    state: BookshelfState,
    visible: List<BookEntry>,
    stacks: List<ShelfStack>,
    expandedTagId: String?,
    actions: BookshelfActions,
    onGroup: (BookEntry) -> Unit,
    onDetails: (BookEntry) -> Unit,
    onOpenStack: (String) -> Unit,
    onBackFromStack: () -> Unit,
    onClear: () -> Unit,
) {
    val expandedStack = expandedTagId?.let { id -> stacks.firstOrNull { it.tag?.id == id } }
    when {
        expandedStack != null -> Column(Modifier.fillMaxSize()) {
            ShelfStackPageHeader(expandedStack, state.loading == null, onBackFromStack)
            if (state.preferences.grid) LazyVerticalGrid(
                columns = GridCells.Adaptive(144.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) { items(expandedStack.books, key = { it.id }) { BookCard(it, state, actions, onGroup, onDetails) } }
            else LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { items(expandedStack.books, key = { it.id }) { BookRow(it, state, actions, onGroup, onDetails) } }
        }
        state.ready && state.books.isEmpty() && state.groups.isEmpty() -> EmptyBookshelf(Modifier.fillMaxSize())
        visible.isEmpty() && state.ready -> NoMatchingBooks(state.query, onClear)
        state.preferences.grid -> LazyVerticalGrid(
            columns = GridCells.Adaptive(144.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(stacks, key = { it.tag?.let { tag -> "tag:${tag.id}" } ?: "book:${it.books.single().id}" }) { stack ->
                if (stack.tag == null) BookCard(stack.books.single(), state, actions, onGroup, onDetails)
                else ShelfStackCard(stack, state, onOpenStack)
            }
        }
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(stacks, key = { it.tag?.let { tag -> "tag:${tag.id}" } ?: "book:${it.books.single().id}" }) { stack ->
                if (stack.tag == null) BookRow(stack.books.single(), state, actions, onGroup, onDetails)
                else ShelfStackRow(stack, state, onOpenStack)
            }
        }
    }
}

@Composable
private fun NoMatchingBooks(query: String, onClear: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (query.isBlank()) "此分组还没有书" else "没有匹配的书籍", style = MaterialTheme.typography.titleMedium)
            ReaderNotice(if (query.isBlank()) "可从其他分组将书籍移入这里。" else "请尝试其他书名或作者。")
            if (query.isNotEmpty()) TextButton(onClick = onClear) { Text("清除搜索") }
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
        Button(onClick = onImport, enabled = state.ready && state.loading == null) { Text("导入 EPUB / TXT") }
    }
}

@Composable
private fun EmptyBookshelf(modifier: Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("书架还没有书", style = MaterialTheme.typography.titleMedium)
            ReaderNotice("导入 EPUB 或 TXT 后保存在此设备，退出后可继续阅读。")
        }
    }
}

@Composable
private fun BookCard(
    book: BookEntry,
    state: BookshelfState,
    actions: BookshelfActions,
    onGroup: (BookEntry) -> Unit,
    onDetails: (BookEntry) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = ReaderPaperColor),
        modifier = Modifier.combinedClickable(
            onClick = { actions.onOpen(book) },
            onLongClick = { if (!state.selection.active) onDetails(book) },
            onLongClickLabel = "查看书籍概览",
            enabled = state.loading == null,
        ).semantics(mergeDescendants = true) {
            if (!state.preferences.showTitles) contentDescription = "${book.title}，${book.author.ifBlank { "作者未知" }}"
        },
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BookCover(state.covers[book.id], Modifier.fillMaxWidth().aspectRatio(0.70f))
            if (state.preferences.showTitles) BookDetails(book)
            if (state.selection.active) BookSelection(book, state, actions) else Row {
                PinButton(book, state, actions, Modifier.weight(1f))
                BookGroupButton(book, state, Modifier.weight(1f), onGroup)
            }
        }
    }
}

@Composable
private fun BookRow(
    book: BookEntry,
    state: BookshelfState,
    actions: BookshelfActions,
    onGroup: (BookEntry) -> Unit,
    onDetails: (BookEntry) -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = ReaderPaperColor), modifier = Modifier.combinedClickable(
        onClick = { actions.onOpen(book) },
        onLongClick = { if (!state.selection.active) onDetails(book) },
        onLongClickLabel = "查看书籍概览",
        enabled = state.loading == null,
    )) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BookCover(state.covers[book.id], Modifier.width(64.dp).height(92.dp))
            Box(Modifier.weight(1f)) { BookDetails(book) }
            if (state.selection.active) BookSelection(book, state, actions) else Column {
                PinButton(book, state, actions)
                BookGroupButton(book, state, Modifier, onGroup)
            }
        }
    }
}

@Composable
private fun BookDetailDialog(
    book: BookEntry,
    state: BookshelfState,
    tags: ShelfTagActions,
    cover: ImageBitmap?,
    onDismiss: () -> Unit,
    onSave: (String, String, String, (BookEntry?, String?) -> Unit) -> Unit,
    onExport: (BookEntry) -> Unit,
    onPreviewTxtRules: () -> Unit,
    onBookUpdated: (BookEntry) -> Unit,
) {
    var editing by remember(book.id) { mutableStateOf(false) }
    var editingTags by remember(book.id) { mutableStateOf(false) }
    var draft by remember(book.id) { mutableStateOf(BookMetadataDraft(book.title, book.author)) }
    var saving by remember(book.id) { mutableStateOf(false) }
    var error by remember(book.id) { mutableStateOf<String?>(null) }
    val enabled = !saving && state.loading == null

    AlertDialog(
        onDismissRequest = { if (enabled) onDismiss() },
        title = { Text("书籍概览") },
        confirmButton = {
            if (editing) {
                Row {
                    TextButton(onClick = {
                        draft = draft.cancel(book)
                        error = null
                        editing = false
                    }, enabled = enabled) { Text("取消编辑") }
                    TextButton(onClick = {
                        if (draft.title.isBlank()) {
                            error = "书名不能为空。"
                        } else {
                            saving = true
                            error = null
                            onSave(book.id, draft.title, draft.author) { updated, failure ->
                                saving = false
                                if (updated != null) {
                                    onBookUpdated(updated)
                                    editing = false
                                } else {
                                    error = failure ?: "书籍信息保存失败，旧信息已保留。"
                                }
                            }
                        }
                    }, enabled = enabled) { Text(if (saving) "保存中…" else "保存") }
                }
            } else {
                Row {
                    TextButton(onClick = onDismiss, enabled = enabled) { Text("关闭") }
                    TextButton(onClick = {
                        draft = BookMetadataDraft(book.title, book.author)
                        error = null
                        editing = true
                    }, enabled = enabled) { Text("编辑信息") }
                }
            }
        },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BookCover(cover, Modifier.width(88.dp).height(124.dp))
                if (editing) {
                    OutlinedTextField(
                        value = draft.title,
                        onValueChange = { draft = draft.copy(title = it); error = null },
                        label = { Text("书名") },
                        singleLine = true,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = draft.author,
                        onValueChange = { draft = draft.copy(author = it); error = null },
                        label = { Text("作者（可留空）") },
                        singleLine = true,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text(book.title, style = MaterialTheme.typography.titleMedium)
                    Text(book.author.ifBlank { "佚名" }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ShelfBookExportControls(
                        book = book,
                        enabled = enabled,
                        exporting = state.bookExportingId == book.id,
                        message = state.bookExportMessage?.takeIf { it.bookId == book.id }?.text,
                        onExport = { onExport(book) },
                    )
                }
                if (!editing) {
                    TextButton(onClick = onPreviewTxtRules, enabled = enabled) { Text("预览 TXT 规则") }
                    Text("标签", style = MaterialTheme.typography.titleSmall)
                    val names = state.tags.filter { it.id in book.tagIds }.map { it.name }
                    Text(if (names.isEmpty()) "尚未添加标签" else names.joinToString("、"),
                        style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { editingTags = true }, enabled = enabled) { Text("编辑标签") }
                }
                error?.let { ReaderNotice(it, Modifier.fillMaxWidth()) }
            }
        },
    )
    if (editingTags) ShelfBookTagsDialog(state, book, tags) { editingTags = false }
}

internal data class BookMetadataDraft(val title: String, val author: String) {
    fun cancel(book: BookEntry): BookMetadataDraft = copy(title = book.title, author = book.author)
}

@Composable
private fun BookSelection(book: BookEntry, state: BookshelfState, actions: BookshelfActions) {
    Checkbox(checked = book.id in state.selection.ids, onCheckedChange = { actions.onOpen(book) }, enabled = state.loading == null,
        modifier = Modifier.semantics { contentDescription = "选择《${book.title}》" })
}

@Composable
private fun BookCover(cover: ImageBitmap?, modifier: Modifier) {
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (cover != null) Image(cover, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else Text("无封面", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun BookDetails(book: BookEntry) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
        Text(book.author.ifBlank { "作者未知" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(if (book.cfi == null) "未开始" else "继续阅读", style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun PinButton(book: BookEntry, state: BookshelfState, actions: BookshelfActions, modifier: Modifier = Modifier) {
    val label = if (book.id in state.preferences.pinnedIds) "取消置顶" else "置顶"
    TextButton(onClick = { actions.onPreferencesChange { it.togglePinned(book.id) } }, enabled = state.loading == null,
        modifier = modifier.semantics { contentDescription = "$label《${book.title}》" }) { Text(label) }
}

@Composable
private fun BookGroupButton(book: BookEntry, state: BookshelfState, modifier: Modifier, onGroup: (BookEntry) -> Unit) {
    TextButton(onClick = { onGroup(book) }, enabled = state.loading == null,
        modifier = modifier.semantics { contentDescription = "移动《${book.title}》到分组" }) { Text("分组") }
}

@Composable
private fun ShelfSettings(state: BookshelfState, onChange: ((ShelfPreferences) -> ShelfPreferences) -> Unit, onClose: () -> Unit) {
    val enabled = state.loading == null
    val preferences = state.preferences
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("书架设置") },
        confirmButton = { TextButton(onClick = onClose) { Text("完成") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("书架排序", style = MaterialTheme.typography.titleSmall)
                Column(Modifier.selectableGroup()) {
                    ShelfSort.entries.forEach { sort ->
                        SortOption(sort, preferences.sort == sort, enabled) { onChange { it.copy(sort = sort) } }
                    }
                }
                ToggleOption("新书排在最前", preferences.newBooksFirst, enabled && preferences.sort != ShelfSort.Title,
                    { value -> onChange { it.copy(newBooksFirst = value) } },
                    if (preferences.sort == ShelfSort.Title) "按书名排序时不调整新书位置" else null)
                ToggleOption("显示书名", preferences.showTitles, enabled,
                    { value -> onChange { it.copy(showTitles = value) } }, "仅影响宫格视图")
                ToggleOption("标签叠加", preferences.tagStacking, enabled,
                    { value -> onChange { it.copy(tagStacking = value) } }, "同一标签下至少有两本书时显示为可展开书堆；多选时仍逐本显示")
                state.error?.let { ReaderNotice(it) }
            }
        },
    )
}

@Composable
private fun SortOption(sort: ShelfSort, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(sort.label)
    }
}

@Composable
private fun ToggleOption(title: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit, description: String? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title)
            description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
