package dev.composeepub.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.composeepub.demo.ui.PageTurn

/** 一个控制器绑定一个阅读组件。宿主按钮、按键及自定义拖动与组件手势共用翻页队列。 */
class EpubPageTurnController internal constructor(
    internal val state: EpubReaderState,
    internal val turn: PageTurn,
) {
    internal var attached by mutableStateOf(false)
    val enabled: Boolean get() = attached && state.reader.isActive && !state.book.scrolling.enabled
    /** 以页宽为单位，向前为负，向后为正。 */
    val offset: Float get() = if (enabled) turn.offset else 0f
    val waiting: Boolean get() = enabled && turn.waiting
    val error: Boolean get() = enabled && turn.error

    /** 返回值表示是否接收输入，书首、书尾或等待目标页时不保证页号变化。 */
    fun next(): Boolean = enabled && turn.navigate(1)
    fun previous(): Boolean = enabled && turn.navigate(-1)

    fun startDrag() {
        if (enabled) turn.startDrag()
    }

    /** [delta] 为本次水平位移除以页宽，向左为负。 */
    fun dragBy(delta: Float) {
        if (enabled) turn.dragBy(delta)
    }

    /** 请求提交仍需达到组件的翻页阈值。传 false 时回弹。 */
    fun endDrag(commit: Boolean) {
        if (enabled) turn.endDrag(commit)
    }

    /** 立即取消拖动、动画和排队输入。 */
    fun reset() {
        if (attached) turn.reset()
    }
}

@Composable
fun rememberEpubPageTurn(state: EpubReaderState): EpubPageTurnController {
    val turn = rememberReaderPageTurn(state.reader)
    return remember(state, turn) { EpubPageTurnController(state, turn) }
}

/** 离开组合、禁用交互或切换为连续滚动时，取消尚未提交的翻页。 */
@Composable
fun EpubReader(
    controller: EpubPageTurnController,
    modifier: Modifier = Modifier,
    options: EpubReaderOptions = remember { EpubReaderOptions() },
    enabled: Boolean = true,
    onOpenMenu: () -> Unit = {},
) {
    DisposableEffect(controller, enabled, options.continuousScroll) {
        controller.attached = enabled && !options.continuousScroll
        onDispose {
            controller.reset()
            controller.attached = false
        }
    }
    EpubReader(controller.state.reader, modifier, options.preferences, controller.turn, enabled, onOpenMenu)
}
