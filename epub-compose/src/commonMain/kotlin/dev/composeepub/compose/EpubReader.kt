package dev.composeepub.compose

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.ui.PageTurn
import dev.composeepub.demo.ui.PageTurnMode
import dev.composeepub.demo.ui.ReaderPaper
import dev.composeepub.demo.ui.ReaderPaperInteraction
import dev.composeepub.demo.ui.ReaderPreferences
import dev.composeepub.demo.ui.ReaderScrollPaper
import dev.composeepub.engine.EpubSession
import dev.composeepub.demo.ui.ReadingLayoutMode

@Composable
fun rememberReaderPageTurn(reader: EpubSession, mode: PageTurnMode): PageTurn {
    val scope = rememberCoroutineScope()
    val turn = remember(reader, scope) { PageTurn(reader, scope) }
    SideEffect { turn.mode = mode }
    return turn
}

/** 只绘制阅读区域。宿主控制菜单、界面尺寸和阅读进度的持久化。 */
@Composable
fun EpubReader(
    reader: EpubSession,
    modifier: Modifier = Modifier,
    preferences: ReaderPreferences = ReaderPreferences(),
    turn: PageTurn = rememberReaderPageTurn(reader, preferences.effectivePageTurnMode),
    enabled: Boolean = true,
    onOpenMenu: () -> Unit = {},
) = EpubReader(reader, WindowInsets(0, 0, 0, 0), modifier, preferences, turn, enabled, onOpenMenu)

/** 分页模式允许全屏图延伸到安全区，连续滚动仍按原有内容区域裁剪。 */
@Composable
fun EpubReader(
    reader: EpubSession,
    contentInsets: WindowInsets,
    modifier: Modifier,
    preferences: ReaderPreferences,
    turn: PageTurn,
    enabled: Boolean,
    onOpenMenu: () -> Unit,
) {
    LaunchedEffect(reader, reader.navigationVersion) { turn.resetIfNavigationChanged() }
    LaunchedEffect(reader, preferences.readingLayoutMode) {
        reader.setReadingLayoutMode(preferences.readingLayoutMode)
    }
    val interaction = ReaderPaperInteraction(onOpenMenu, enabled && reader.navigationState !is ReaderNavigationState.Loading)
    when (preferences.readingLayoutMode) {
        ReadingLayoutMode.Paged -> ReaderPaper(reader, turn, modifier, preferences, interaction, contentInsets)
        ReadingLayoutMode.ContinuousScroll -> ReaderScrollPaper(
            reader, modifier.windowInsetsPadding(contentInsets), preferences, interaction,
        )
    }
}
