package dev.composeepub.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import dev.composeepub.demo.ui.ReaderPreferences
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubLayoutMode
import dev.composeepub.engine.EpubLocation
import dev.composeepub.engine.EpubLocationHint
import dev.composeepub.engine.EpubPageHint
import dev.composeepub.engine.EpubPosition
import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.EpubResumeRequest
import dev.composeepub.engine.EpubSession

/** 宿主可通过 book 读取目录、执行搜索和导航。组件负责实测排版及滚动位置。 */
class EpubReaderState internal constructor(internal val reader: EpubSession) {
    val book: EpubReadingSession = reader.reading
}

/** 组件沿用阅读器的字号、行高和段距范围。 */
class EpubReaderOptions(
    val fontSize: Float = 20f,
    val lineHeightMultiplier: Float = 1.6f,
    val paragraphSpacing: Float = ReaderPreferences.DefaultParagraphSpacing,
    val continuousScroll: Boolean = false,
) {
    internal val preferences = ReaderPreferences(
        fontSizePx = fontSize,
        lineHeightMultiplier = lineHeightMultiplier,
        paragraphSpacingPx = paragraphSpacing,
        readingLayoutMode = if (continuousScroll) EpubLayoutMode.ContinuousScroll else EpubLayoutMode.Paged,
    )
}

/** 加载时返回空值，换书或离开组合自动释放资源。 */
@Composable
fun rememberEpubReaderState(
    engine: EpubEngine,
    request: EpubReadingRequest,
    onCfiChanged: (String) -> Unit = {},
): Result<EpubReaderState>? {
    val result = rememberEpubSession(engine, request.file, request.initialCfi?.let { EpubPosition(it) }) {
        onCfiChanged(it.cfi)
    }
    return remember(result) { result?.map(::EpubReaderState) }
}

/** 仅在打开或文件版本改变时恢复完整位置。保存回调引起的重组不会重新打开文件。 */
@Composable
fun rememberEpubReaderStateWithLocation(
    engine: EpubEngine,
    request: EpubResumeRequest,
    onLocationChanged: (EpubLocation) -> Unit = {},
): Result<EpubReaderState>? {
    val initial = request.initialLocation?.let { position ->
        EpubPosition(position.cfi, position.pageHint?.let {
            EpubPageHint(it.pageIndex, it.contentRevision, it.layoutFingerprint, it.scrollOffset)
        })
    }
    val result = rememberEpubSession(engine, request.file, initial, request.contentRevision) { position ->
        onLocationChanged(EpubLocation(position.cfi, position.pageHint?.let {
            EpubLocationHint(it.pageIndex, it.contentRevision, it.layoutFingerprint, it.scrollOffset)
        }))
    }
    return remember(result) { result?.map(::EpubReaderState) }
}

@Composable
fun EpubReader(
    state: EpubReaderState,
    modifier: Modifier = Modifier,
    options: EpubReaderOptions = remember { EpubReaderOptions() },
    enabled: Boolean = true,
    onOpenMenu: () -> Unit = {},
) = EpubReader(state.reader, modifier, options.preferences, enabled = enabled, onOpenMenu = onOpenMenu)
