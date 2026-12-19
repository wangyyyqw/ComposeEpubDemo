package dev.composeepub.compose

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.ui.PageTurn
import dev.composeepub.demo.ui.ReaderPaper
import dev.composeepub.demo.ui.ReaderPaperInteraction
import dev.composeepub.demo.ui.ReaderPreferences
import dev.composeepub.demo.ui.ReaderScrollPaper
import dev.composeepub.engine.EpubSession
import dev.composeepub.demo.ui.ReadingLayoutMode

@Composable
fun rememberReaderPageTurn(reader: EpubSession): PageTurn {
    val scope = rememberCoroutineScope()
    return remember(reader, scope) { PageTurn(reader, scope) }
}

/** 只绘制阅读区域。宿主控制菜单、界面尺寸和阅读进度的持久化。 */
@Composable
fun EpubReader(
    reader: EpubSession,
    modifier: Modifier = Modifier,
    preferences: ReaderPreferences = ReaderPreferences(),
    turn: PageTurn = rememberReaderPageTurn(reader),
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
    val measurer = remember(reader, reader.fontResolver) {
        TextMeasurer(reader.fontResolver, Density(1f, 1f), LayoutDirection.Ltr)
    }
    when (preferences.readingLayoutMode) {
        ReadingLayoutMode.Paged -> ReaderPaper(reader, turn, modifier, preferences, interaction, contentInsets, measurer)
        ReadingLayoutMode.ContinuousScroll -> ReaderScrollPaper(
            reader, modifier.windowInsetsPadding(contentInsets), preferences, interaction, measurer = measurer,
        )
    }
}
