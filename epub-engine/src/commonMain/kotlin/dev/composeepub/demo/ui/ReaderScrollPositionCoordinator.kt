package dev.composeepub.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 聚合滚动视口确认、恢复和持久化通知；CFI 与导航代次仍由 ReaderSession 校验。 */
internal class ReaderScrollPositionCoordinator {
    internal data class DirtyPosition(val notificationCfi: String?)

    var staged: ReaderScrollViewport? by mutableStateOf(null)
        private set
    var confirmed: ReaderScrollViewport? = null
        private set
    var restore: ReaderScrollViewport? by mutableStateOf(null)
        private set
    var restorePending: Boolean = true
        private set

    private var dirty = false
    private var pendingNotification: String? = null
    private var snapshotProvider: (() -> ReaderScrollViewport?)? = null

    /** 用户滚动与程序恢复共用此提交；仅 Session 能先验证片段与导航版本。 */
    fun stage(viewport: ReaderScrollViewport) {
        restore = null
        stageViewport(viewport)
    }

    /** 确认偏移后再捕获 ReaderPosition，避免捕获到上一帧的偏移。 */
    inline fun confirm(viewport: ReaderScrollViewport, cfiChanged: Boolean, cfi: String, capture: () -> Boolean) {
        confirmed = viewport
        val positionChanged = capture()
        if (positionChanged || cfiChanged) dirty = true
        if (cfiChanged) pendingNotification = cfi
    }

    fun requestRestore(position: ReaderScrollViewport) {
        restore = position
        stageViewport(position)
        confirmed = position
    }

    private fun stageViewport(viewport: ReaderScrollViewport) {
        staged = viewport
        restorePending = false
    }

    fun resetRestoreState() {
        staged = null
        restore = null
        confirmed = null
        restorePending = true
    }

    fun beginNavigation(version: Int) {
        confirmed = confirmed?.copy(navigationVersion = version)
        staged = null
        restore = null
        restorePending = true
    }

    fun cancelRestore(version: Int) {
        confirmed = confirmed?.copy(navigationVersion = version)
        restore = null
    }

    fun clearRestore() {
        restore = null
    }

    fun clearConfirmed() {
        confirmed = null
    }

    fun rememberConfirmed(viewport: ReaderScrollViewport) {
        confirmed = viewport
    }

    fun registerSnapshotProvider(provider: () -> ReaderScrollViewport?) {
        snapshotProvider = provider
    }

    fun unregisterSnapshotProvider(provider: () -> ReaderScrollViewport?) {
        if (snapshotProvider === provider) snapshotProvider = null
    }

    fun latestSnapshot(): ReaderScrollViewport? = try {
        snapshotProvider?.invoke()
    } catch (_: Exception) {
        // 视图已解绑或暂时无法采样时保留最后确认快照，继续原保存链。
        null
    }

    fun takeDirtyPosition(): DirtyPosition? {
        if (!dirty) return null
        val result = DirtyPosition(pendingNotification)
        dirty = false
        pendingNotification = null
        return result
    }
}
