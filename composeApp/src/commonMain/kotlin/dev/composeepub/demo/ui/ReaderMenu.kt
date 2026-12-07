package dev.composeepub.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.navigation.ReaderTocRow

private val MenuBlue = Color(0xFF1260E8)
private val ReaderMenuColors = lightColorScheme(
    primary = MenuBlue, onPrimary = Color.White,
    background = Color.White, surface = Color.White, surfaceTint = Color.White, onSurface = Color(0xFF303030),
    onSurfaceVariant = Color(0xFF686868), outlineVariant = Color(0xFFE5E5E8),
)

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
) = ReaderAppearanceTheme(settings.preferences.appearance, settings.preferences.inkMode) {
    val turn = rememberReaderPageTurn(reader, settings.preferences.effectivePageTurnMode)
    val menu = remember(reader) { ReaderMenuState(reader.toc) }
    val focus = remember(reader) { FocusRequester() }
    val actions = menuActions(reader, menu, turn, leave, search)
    val appearance = settings.preferences.appearance.resolve(isSystemInDarkTheme())
    ReaderSystemBars(menu.layer != ReaderMenuLayer.Reading, darkIcons = settings.preferences.inkMode || !appearance.isDark)
    onBack?.invoke(true, actions.back)
    LaunchedEffect(reader.navigationVersion) { turn.reset() }
    LaunchedEffect(reader, settings.preferences.readingLayoutMode) {
        reader.setReadingLayoutMode(settings.preferences.readingLayoutMode)
    }
    LaunchedEffect(reader.navigationState, menu.navigationPending) { menu.settleNavigation(reader.navigationState) }
    LaunchedEffect(menu.layer) {
        if (menu.layer == ReaderMenuLayer.Reading) focus.requestFocus()
        if (menu.layer != ReaderMenuLayer.Search) search?.dismiss()
    }
    Box(
        Modifier.fillMaxSize().background(if (settings.preferences.inkMode) Color.White else appearance.palette.background)
            .windowInsetsPadding(readerStableInsets())
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (event.key == Key.Escape) { actions.back(); true }
                else if (menu.layer != ReaderMenuLayer.Reading) false
                else if (settings.preferences.readingLayoutMode == ReadingLayoutMode.ContinuousScroll) false
                else when (event.key) {
                    Key.DirectionLeft, Key.PageUp -> turn.navigate(-1)
                    Key.DirectionRight, Key.PageDown -> turn.navigate(1)
                    else -> false
                }
            }.focusRequester(focus).focusable(),
    ) {
        val interaction = ReaderPaperInteraction(
            menu::open,
            menu.layer == ReaderMenuLayer.Reading && reader.navigationState !is ReaderNavigationState.Loading,
        )
        when (settings.preferences.readingLayoutMode) {
            ReadingLayoutMode.Paged -> ReaderPaper(reader, turn, Modifier.fillMaxSize(), settings.preferences, interaction)
            ReadingLayoutMode.ContinuousScroll -> ReaderScrollPaper(
                reader, Modifier.fillMaxSize(), settings.preferences, interaction,
            )
        }
        ReaderMenu(reader, menu, actions, settings, bookmarks, search)
    }
}

@Composable
internal fun rememberReaderPageTurn(reader: ReaderSession, mode: PageTurnMode): PageTurn {
    val scope = rememberCoroutineScope()
    val turn = remember(reader, scope) { PageTurn(reader, scope) }
    SideEffect { turn.mode = mode }
    return turn
}

/** 保留旧 Compose 调用的兼容映射；新偏好路径传递完整模式。 */
@Composable
internal fun rememberReaderPageTurn(reader: ReaderSession, noAnimationPageTurn: Boolean): PageTurn =
    rememberReaderPageTurn(reader, if (noAnimationPageTurn) PageTurnMode.None else PageTurnMode.SlideHorizontal)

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
        Box(Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() },
            indication = null, onClick = actions.back).semantics { contentDescription = "关闭阅读菜单" })
        MaterialTheme(colorScheme = if (settings.preferences.inkMode) ReaderInkColorScheme else ReaderMenuColors) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                if (menu.layer == ReaderMenuLayer.Menu) {
                    MenuControls(reader, menu, actions, settings,
                        Modifier.align(Alignment.BottomCenter)
                            .heightIn(min = (maxHeight * .25f).coerceIn(192.dp, 280.dp).coerceAtMost(maxHeight), max = maxHeight),
                        bookmarks, search)
                } else Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.75f).imePadding(),
                    color = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                    when (menu.layer) {
                        ReaderMenuLayer.Contents -> ReaderContents(reader, menu, actions, bookmarks != null)
                        ReaderMenuLayer.Settings -> ReaderSettings(settings, menu.settingsSection, actions.back)
                        ReaderMenuLayer.Bookmarks -> bookmarks?.let { ReaderBookmarks(it, reader, actions) }
                        ReaderMenuLayer.Search -> search?.let { ReaderSearch(it, reader, actions) }
                        ReaderMenuLayer.Menu, ReaderMenuLayer.Reading -> Unit
                    }
                }
            }
        }
    }
    if (reader.navigationState is ReaderNavigationState.Loading) NavigationLoading(actions.cancelNavigation)
}

@Composable
private fun MenuHeader(reader: ReaderSession, actions: ReaderMenuActions, menu: ReaderMenuState,
    settings: ReaderSettingsUi, bookmarks: ReaderBookmarkController?, search: ReaderSearchController?) {
    val systemDark = isSystemInDarkTheme()
    val dark = settings.preferences.appearance.resolve(systemDark).isDark
    val marked = bookmarks?.currentPageBookmarks?.isNotEmpty() == true
    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        ReaderMenuIcon(ReaderMenuIcons.Back, "返回书架", actions.leave)
        Text(reader.title, Modifier.weight(1f).padding(end = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleMedium)
        ReaderMenuIcon(if (dark) ReaderMenuIcons.Sun else ReaderMenuIcons.Moon,
            if (settings.preferences.inkMode) "墨水屏模式固定黑白" else if (dark) "切换日间" else "切换夜间", {
                settings.onChange(settings.preferences.withReaderAppearance(
                    settings.preferences.appearance.toggleNight(systemDark),
                ))
            }, enabled = !settings.saving && !settings.preferences.inkMode)
        ReaderMenuIcon(if (marked) ReaderMenuIcons.BookmarkAdded else ReaderMenuIcons.Bookmark,
            if (marked) "取消本页书签" else "添加本页书签", { bookmarks?.toggleCurrentPage() },
            enabled = bookmarks?.canToggle == true, active = marked)
        ReaderMenuIcon(ReaderMenuIcons.Search, "搜索", menu::showSearch, enabled = search != null)
    }
}

@Composable
private fun MenuControls(reader: ReaderSession, menu: ReaderMenuState, actions: ReaderMenuActions,
    settings: ReaderSettingsUi, modifier: Modifier,
    bookmarks: ReaderBookmarkController?, search: ReaderSearchController?) {
    Surface(modifier.fillMaxWidth().blockPanelTaps().semantics { paneTitle = "阅读菜单" },
        color = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
        Column(verticalArrangement = Arrangement.SpaceBetween) {
            MenuHeader(reader, actions, menu, settings, bookmarks, search)
            HorizontalDivider()
            NavigationFailure(reader.navigationState, actions)
            MenuProgress(reader, menu, actions)
            Row(Modifier.fillMaxWidth().heightIn(min = 72.dp), verticalAlignment = Alignment.CenterVertically) {
                ReaderMenuAction("目录", ReaderMenuIcons.Contents, { menu.showContents(reader.activeTocPath) }, Modifier.weight(1f))
                ReaderMenuAction("主题", ReaderMenuIcons.Theme, menu::showTheme, Modifier.weight(1f))
                ReaderMenuAction("排版", ReaderMenuIcons.Typography, menu::showTypography, Modifier.weight(1f))
                ReaderMenuAction("设置", ReaderMenuIcons.Settings, menu::showSettings, Modifier.weight(1f))
            }
            settings.error?.let { ReaderNotice(it, Modifier.fillMaxWidth().padding(12.dp)) }
            bookmarks?.error?.let { message ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(message, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = bookmarks::retry, enabled = !bookmarks.busy) { Text("重试") }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MenuProgress(reader: ReaderSession, menu: ReaderMenuState, actions: ReaderMenuActions) {
    val percent = reader.readingPercent.takeIf { it.isValidReadingPercent() }
    val value = (menu.seekPreview ?: percent ?: 0.0).toFloat()
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        ReaderMenuIcon(ReaderMenuIcons.PreviousChapter, "上一章",
            { actions.navigate(ReaderNavigationTarget.Chapter(reader.currentChapterIndex - 1)) }, reader.currentChapterIndex > 0)
        Slider(value = value, onValueChange = { menu.previewSeek(it.toDouble()) },
            onValueChangeFinished = { menu.finishSeek(reader.readingPercent) { actions.navigate(ReaderNavigationTarget.Progress(it)) } },
            enabled = percent != null,
            modifier = Modifier.weight(1f).semantics {
                contentDescription = "全书阅读进度"
                stateDescription = readerProgressLabel(menu.seekPreview ?: percent) ?: "进度暂不可用"
            },
            thumb = { Box(Modifier.size(18.dp).background(
                if (percent != null) colors.primary else colors.outlineVariant,
                CircleShape,
            )) },
            track = {
                Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                    drawLine(colors.outlineVariant, Offset(0f, center.y), Offset(size.width, center.y), size.height, StrokeCap.Round)
                    if (value > 0f) drawLine(colors.primary, Offset(0f, center.y), Offset(size.width * value, center.y), size.height, StrokeCap.Round)
                }
            })
        ReaderMenuIcon(ReaderMenuIcons.NextChapter, "下一章",
            { actions.navigate(ReaderNavigationTarget.Chapter(reader.currentChapterIndex + 1)) }, reader.currentChapterIndex + 1 < reader.chapterCount)
    }
}

@Composable
private fun ReaderMenuIcon(icon: ImageVector, label: String, action: () -> Unit, enabled: Boolean = true, active: Boolean = false) {
    IconButton(onClick = action, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Icon(icon, label, Modifier.size(23.dp), tint = when {
            !enabled -> Color(0xFFB5B5B5)
            active -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurface
        })
    }
}

@Composable
private fun ReaderMenuAction(label: String, icon: ImageVector, action: () -> Unit, modifier: Modifier) {
    Row(modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = action),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(23.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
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
        BookmarkControls(controller)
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
private fun ReaderSettings(settings: ReaderSettingsUi, section: ReaderSettingsSection, back: () -> Unit) {
    Surface(Modifier.fillMaxSize().blockPanelTaps().semantics { paneTitle = section.label }, tonalElevation = 0.dp) {
        Column {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(section.label, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                if (settings.saving) ReaderNotice("正在保存…")
                TextButton(onClick = back) { Text("返回菜单") }
            }
            ReaderSettingsPanel(settings.preferences, settings.onChange, Modifier.weight(1f),
                enabled = !settings.saving, error = settings.error, section = section)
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

private fun Modifier.blockPanelTaps(): Modifier = pointerInput(Unit) { detectTapGestures { } }
