package dev.composeepub.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubPosition
import dev.composeepub.engine.EpubReadingRequest

/**
 * 直接嵌入阅读区域。文件改变或离开组合时自动关闭旧会话。
 * 同一本书的 initialCfi 只在打开时使用，保存新位置引起的重组不会重新开书。
 */
@Composable
fun EpubReader(
    engine: EpubEngine,
    request: EpubReadingRequest,
    modifier: Modifier = Modifier,
    onCfiChanged: (String) -> Unit = {},
    showError: @Composable (Throwable) -> Unit,
) {
    val result = rememberEpubSession(engine, request.file, request.initialCfi?.let { EpubPosition(it) }) {
        onCfiChanged(it.cfi)
    } ?: return
    val session = result.getOrNull()
    if (session != null) EpubReader(session, modifier)
    else showError(checkNotNull(result.exceptionOrNull()))
}
