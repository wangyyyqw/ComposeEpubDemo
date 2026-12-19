package dev.composeepub.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.composeepub.demo.position.ReaderPageHint
import dev.composeepub.demo.position.ReaderPosition

/** 已提交阅读位置、待恢复锚点和进度通知的唯一状态所有者。 */
internal class ReaderPositionTracker(
    initialChapter: Int,
    initialCfi: String?,
    initialPageHint: ReaderPageHint?,
    private val contentRevision: String?,
    private val onPositionChanged: (String) -> Unit,
    private val onReadingPositionChanged: (ReaderPosition) -> Unit,
) {
    var chapterIndex by mutableIntStateOf(initialChapter)
    var pageIndex by mutableIntStateOf(0)
    var anchorCfi by mutableStateOf<String?>(null)
    var pendingCfi: String? = initialCfi
    var pendingPageHint: ReaderPageHint? = initialPageHint
    var anchorInitialized = false
    var positionReady by mutableStateOf(false)
    var readingDirection = 1
    var readingPercent: Double? by mutableStateOf(null)
        private set
    private var confirmedPosition: ReaderPosition? = null
    private var notifiedPosition: ReaderPosition? = null

    val currentPosition: ReaderPosition? get() = confirmedPosition

    fun updateProgress(percent: Double?) {
        readingPercent = percent
    }

    fun capture(
        readingLayoutMode: ReadingLayoutMode,
        navigationVersion: Int,
        confirmedScroll: ReaderScrollViewport?,
        chapterLayoutFingerprint: (Int) -> String?,
    ): ReaderPosition? {
        val cfi = anchorCfi ?: return null
        val hint = contentRevision?.let { revision ->
            if (readingLayoutMode == ReadingLayoutMode.Paged) ReaderPageHint(pageIndex, revision)
            else confirmedScroll?.takeIf { it.navigationVersion == navigationVersion }?.let { viewport ->
                ReaderPageHint(viewport.pageIndex, revision, chapterLayoutFingerprint(viewport.chapterIndex), viewport.offset)
            }
        }
        return ReaderPosition(cfi, hint).also { confirmedPosition = it }
    }

    /** 先通知旧式 CFI 回调，再仅在完整位置变化时通知宿主；失败导航不会调用这里。 */
    fun confirm(notifyLegacy: Boolean, position: ReaderPosition?) {
        if (position == null) return
        if (notifyLegacy) onPositionChanged(position.cfi)
        if (position != notifiedPosition) {
            notifiedPosition = position
            onReadingPositionChanged(position)
        }
    }
}
