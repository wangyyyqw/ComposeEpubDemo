package dev.composeepub.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.navigation.ReaderTocRow
import dev.composeepub.demo.navigation.readerTocRows
import kotlin.math.roundToInt

private data class ReaderMenuActions(
    val navigate: (ReaderNavigationTarget) -> Unit,
    val back: () -> Unit,
    val leave: () -> Unit,
    val cancelNavigation: () -> Unit,
)

internal data class ReaderSettingsUi(
    val preferences: ReaderPreferences,
    val onChange: (ReaderPreferences) -> Unit,
    val saving: Boolean = false,
    val error: String? = null,
)

/** 宿主只需转交返回注册器；菜单覆盖同一张纸面，不参与正文尺寸和分页计算。 */
@Composable
internal fun ReadingScreenWithMenu(
    reader: ReaderSession,
    leave: () -> Unit,
    settings: ReaderSettingsUi,
    onBack: (@Composable (enabled: Boolean, action: () -> Unit) -> Unit)? = null,
    bookmarks: ReaderBookmarkController? = null,
    search: ReaderSearchController? = null,
) = ReaderAppearanceTheme(settings.preferences.appearance) {
    val scope = rememberCoroutineScope()
    val turn = remember(reader, scope) { PageTurn(reader, scope) }
    val menu = remember(reader) { ReaderMenuState(reader.toc) }
    val focus = remember(reader) { FocusRequester() }
    val actions = menuActions(reader, menu, turn, leave, search)
    onBack?.invoke(true, actions.back)
    LaunchedEffect(reader.navigationVersion) { turn.reset() }
    LaunchedEffect(reader.navigationState, menu.navigationPending) { menu.settleNavigation(reader.navigationState) }
    LaunchedEffect(menu.layer) {
        if (menu.layer == ReaderMenuLayer.Reading) focus.requestFocus()
        if (menu.layer != ReaderMenuLayer.Search) search?.dismiss()
    }
    Box(
        Modifier.widthIn(max = 744.dp).fillMaxSize().padding(12.dp)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (event.key == Key.Escape) { actions.back(); true }
                else if (menu.layer != ReaderMenuLayer.Reading) false
                else when (event.key) {
                    Key.DirectionLeft, Key.PageUp -> turn.navigate(-1)
                    Key.DirectionRight, Key.PageDown -> turn.navigate(1)
                    else -> false
                }
            }.focusRequester(focus).focusable(),
    ) {
        ReaderPaper(reader, turn, Modifier.fillMaxSize(), settings.preferences,
            ReaderPaperInteraction(menu::open, menu.layer == ReaderMenuLayer.Reading && reader.navigationState !is ReaderNavigationState.Loading))
        ReaderMenu(reader, menu, actions, settings, bookmarks, search)
    }
}

private fun menuActions(reader: ReaderSession, menu: ReaderMenuState, turn: PageTurn, leave: () -> Unit,
    search: ReaderSearchController?): ReaderMenuActions {
    val cancel = { search?.dismiss(); menu.cancelPendingNavigation(); reader.cancelNavigation() }
    return ReaderMenuActions(
        navigate = { target ->
            if (reader.navigationState !is ReaderNavigationState.Loading) {
                turn.reset()
                menu.beginNavigation()
                reader.navigate(target)
            }
        },
        back = { cancel(); turn.reset(); if (!menu.back()) leave() },
        leave = { cancel(); turn.reset(); leave() },
        cancelNavigation = cancel,
    )
}

@Composable
private fun ReaderMenu(reader: ReaderSession, menu: ReaderMenuState, actions: ReaderMenuActions, settings: ReaderSettingsUi,
    bookmarks: ReaderBookmarkController?, search: ReaderSearchController?) {
    if (menu.layer != ReaderMenuLayer.Reading) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.12f)).clickable(onClick = actions.back))
        when (menu.layer) {
            ReaderMenuLayer.Menu -> Box(Modifier.fillMaxSize().semantics { paneTitle = "阅读菜单" }) {
                MenuHeader(reader.title, actions, Modifier.align(Alignment.TopCenter))
                MenuControls(reader, menu, actions, Modifier.align(Alignment.BottomCenter), bookmarks, search)
            }
            ReaderMenuLayer.Contents -> ReaderContents(reader, menu, actions, bookmarks != null)
            ReaderMenuLayer.Settings -> ReaderSettings(settings, actions.back)
            ReaderMenuLayer.Bookmarks -> bookmarks?.let { ReaderBookmarks(it, reader, actions) }
            ReaderMenuLayer.Search -> search?.let { ReaderSearch(it, reader, actions) }
            ReaderMenuLayer.Reading -> Unit
        }
    }
    if (reader.navigationState is ReaderNavigationState.Loading) NavigationLoading(actions.cancelNavigation)
}

@Composable
private fun MenuHeader(title: String, actions: ReaderMenuActions, modifier: Modifier) {
    Surface(modifier.fillMaxWidth().blockPanelTaps(), tonalElevation = 3.dp) {
        Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = actions.leave) { Text("返回书架") }
            Text(title, Modifier.weight(1f).padding(horizontal = 4.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = actions.back) { Text("关闭") }
        }
    }
}

@Composable
private fun MenuControls(reader: ReaderSession, menu: ReaderMenuState, actions: ReaderMenuActions, modifier: Modifier,
    bookmarks: ReaderBookmarkController?, search: ReaderSearchController?) {
    val rows = remember(reader) { readerTocRows(reader.toc) }
    val title = rows.firstOrNull { it.path == reader.activeTocPath }?.entry?.title ?: "第 ${reader.currentChapterIndex + 1} 章"
    val percent = reader.readingPercent.takeIf { it.isValidReadingPercent() }
    Surface(modifier.fillMaxWidth().blockPanelTaps(), tonalElevation = 3.dp) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            NavigationFailure(reader.navigationState, actions)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium)
                Text(percentLabel(menu.seekPreview ?: percent), Modifier.padding(start = 12.dp),
                    style = MaterialTheme.typography.labelLarge)
            }
            Slider(
                value = (menu.seekPreview ?: percent ?: 0.0).toFloat(),
                onValueChange = { menu.previewSeek(it.toDouble()) },
                onValueChangeFinished = { menu.finishSeek(reader.readingPercent) { actions.navigate(ReaderNavigationTarget.Progress(it)) } },
                enabled = percent != null,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { actions.navigate(ReaderNavigationTarget.Chapter(reader.currentChapterIndex - 1)) },
                    enabled = reader.currentChapterIndex > 0) { Text("上一章") }
                TextButton(onClick = { actions.navigate(ReaderNavigationTarget.Chapter(reader.currentChapterIndex + 1)) },
                    enabled = reader.currentChapterIndex + 1 < reader.chapterCount) { Text("下一章") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(onClick = { menu.showContents(reader.activeTocPath) }) { Text("目录") }
                TextButton(onClick = menu::showBookmarks, enabled = bookmarks != null) { Text("书签") }
                TextButton(onClick = menu::showSearch, enabled = search != null) { Text("搜索") }
                TextButton(onClick = menu::showSettings) { Text("排版") }
            }
            bookmarks?.let { BookmarkControls(it) }
        }
    }
}

@Composable
private fun ReaderSearch(controller: ReaderSearchController, reader: ReaderSession, actions: ReaderMenuActions) {
    Column(Modifier.fillMaxSize().blockPanelTaps()) {
        NavigationFailure(reader.navigationState, actions)
        ReaderSearchPanel(controller.state, ReaderSearchPanelActions(
            changeInput = controller::changeInput, submit = controller::submit,
            select = { hit -> controller.select(hit) { actions.navigate(ReaderNavigationTarget.Cfi(it)) } },
            retry = controller::retry, close = actions.back,
        ), Modifier.weight(1f), enabled = reader.navigationState !is ReaderNavigationState.Loading)
    }
}

@Composable
private fun BookmarkControls(controller: ReaderBookmarkController) {
    val count = controller.currentPageBookmarks.size
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = controller::toggleCurrentPage, enabled = controller.canToggle) {
            Text(if (count == 0) "添加本页书签" else "取消本页书签${if (count > 1) "（$count）" else ""}")
        }
        if (controller.busy) ReaderNotice("正在处理书签…", Modifier.weight(1f))
    }
    controller.error?.let { message ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(message, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = controller::retry, enabled = !controller.busy) { Text("重试") }
        }
    }
}

@Composable
private fun ReaderBookmarks(controller: ReaderBookmarkController, reader: ReaderSession, actions: ReaderMenuActions) {
    Column(Modifier.fillMaxSize().blockPanelTaps()) {
        NavigationFailure(reader.navigationState, actions)
        ReaderBookmarkPanel(controller.state,
            ReaderBookmarkPanelActions(
                select = { actions.navigate(ReaderNavigationTarget.Cfi(it.cfi)) },
                remove = controller::remove,
                retry = controller::retry,
                close = actions.back,
            ), Modifier.weight(1f), enabled = !controller.busy && reader.navigationState !is ReaderNavigationState.Loading)
    }
}

@Composable
private fun ReaderSettings(settings: ReaderSettingsUi, back: () -> Unit) {
    Surface(Modifier.fillMaxSize().blockPanelTaps().semantics { paneTitle = "排版设置" }, tonalElevation = 3.dp) {
        Column {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (settings.saving) ReaderNotice("正在保存排版…", Modifier.weight(1f))
                else Box(Modifier.weight(1f))
                TextButton(onClick = back) { Text("返回菜单") }
            }
            ReaderSettingsPanel(settings.preferences, settings.onChange, Modifier.weight(1f),
                enabled = !settings.saving, error = settings.error)
        }
    }
}

@Composable
private fun ReaderContents(reader: ReaderSession, menu: ReaderMenuState, actions: ReaderMenuActions, hasBookmarks: Boolean) {
    val list = rememberLazyListState()
    val rows = menu.visibleRows
    val active = reader.activeTocPath
    LaunchedEffect(menu.locateVersion, active) {
        val index = rows.indexOfFirst { it.path == active }
        if (index >= 0) list.scrollToItem(index)
    }
    Surface(Modifier.fillMaxSize().blockPanelTaps().semantics { paneTitle = "目录" }, tonalElevation = 3.dp) {
        Column {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("目录", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = menu::showBookmarks, enabled = hasBookmarks) { Text("书签") }
                TextButton(onClick = actions.back) { Text("返回菜单") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(onClick = menu::expandAll) { Text("全部展开") }
                TextButton(onClick = menu::collapseAll) { Text("全部收起") }
                TextButton(onClick = { menu.locate(active) }, enabled = active != null) { Text("定位当前") }
            }
            NavigationFailure(reader.navigationState, actions)
            HorizontalDivider()
            if (rows.isEmpty()) ReaderNotice("暂无目录", Modifier.fillMaxWidth().padding(24.dp))
            LazyColumn(Modifier.weight(1f), state = list) {
                items(rows, key = { it.path.joinToString("/") }) { row ->
                    ReaderTocItem(row, menu, actions, row.path == active)
                }
            }
        }
    }
}

@Composable
private fun ReaderTocItem(row: ReaderTocRow, menu: ReaderMenuState, actions: ReaderMenuActions, active: Boolean) {
    val target = row.entry.target
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .background(if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .padding(start = (row.depth.coerceAtMost(8) * 14).dp).semantics { selected = active },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (row.entry.children.isNotEmpty()) {
            TextButton(onClick = { menu.toggle(row.path) }) { Text(if (row.path in menu.expanded) "收起" else "展开") }
        }
        TextButton(
            onClick = { target?.let { actions.navigate(ReaderNavigationTarget.Document(it)) } ?: menu.toggle(row.path) },
            modifier = Modifier.weight(1f), enabled = target != null || row.entry.children.isNotEmpty(),
        ) {
            Text(row.entry.title, Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurface,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun NavigationFailure(state: ReaderNavigationState, actions: ReaderMenuActions) {
    if (state !is ReaderNavigationState.Failed) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        ReaderNotice("跳转失败，已保留原位置。")
        Row {
            TextButton(onClick = { actions.navigate(state.target) }) { Text("重试") }
            TextButton(onClick = actions.cancelNavigation) { Text("关闭提示") }
        }
    }
}

@Composable
private fun NavigationLoading(cancel: () -> Unit) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)).consumeReaderTouches(),
        contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            ReaderNotice("正在跳转…")
            TextButton(onClick = cancel) { Text("取消跳转") }
        }
    }
}

private fun percentLabel(value: Double?): String = if (value.isValidReadingPercent()) "${(checkNotNull(value) * 100).roundToInt()}%" else "进度不可用"

private fun Modifier.blockPanelTaps(): Modifier = pointerInput(Unit) { detectTapGestures { } }
