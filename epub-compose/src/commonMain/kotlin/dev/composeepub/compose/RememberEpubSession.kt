package dev.composeepub.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubPosition
import dev.composeepub.engine.EpubSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import okio.Path

/**
 * 组件进入组合时打开文件，换书或离开组合时关闭。加载期间返回 null，打开失败返回失败结果。
 * [initialPosition] 只在开书时读取，保存位置引起的重组不会重新开书。
 */
@Composable
fun rememberEpubSession(
    engine: EpubEngine,
    file: Path,
    initialPosition: EpubPosition? = null,
    contentRevision: String? = null,
    onPositionChanged: (EpubPosition) -> Unit = {},
): Result<EpubSession>? = key(engine, file, contentRevision) {
    // 旧纸面卸载时仍会提交最后的滚动位置，回调只能在同一会话内更新。
    val notify by rememberUpdatedState(onPositionChanged)
    var state by remember { mutableStateOf<Result<EpubSession>?>(null) }
    LaunchedEffect(Unit) {
        try {
            engine.withBook(file, initialPosition, contentRevision, { notify(it) }) { session ->
                state = Result.success(session)
                awaitCancellation()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            state = Result.failure(error)
        }
    }
    state
}
