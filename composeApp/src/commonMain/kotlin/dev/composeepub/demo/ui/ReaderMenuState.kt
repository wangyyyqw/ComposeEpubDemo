package dev.composeepub.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.composeepub.demo.epub.EpubTocEntry
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderTocRow
import dev.composeepub.demo.navigation.readerTocRows

internal enum class ReaderMenuLayer { Reading, Menu, Contents, Settings, Bookmarks, Search }

/** 浮层、目录展开与滑杆预览；不持有分页任务，不在拖动过程中提交阅读位置。 */
internal class ReaderMenuState(entries: List<EpubTocEntry>) {
    private val rows = readerTocRows(entries)
    private val branches = rows.filter { it.entry.children.isNotEmpty() }.mapTo(mutableSetOf()) { it.path }
    var layer by mutableStateOf(ReaderMenuLayer.Reading)
        private set
    var settingsSection by mutableStateOf(ReaderSettingsSection.Typography)
        private set
    var expanded by mutableStateOf<Set<List<Int>>>(emptySet())
        private set
    var locateVersion by mutableIntStateOf(0)
        private set
    var seekPreview by mutableStateOf<Double?>(null)
        private set
    var navigationPending by mutableStateOf(false)
        private set

    val visibleRows: List<ReaderTocRow> get() = rows.filter { row ->
        (1 until row.path.size).all { row.path.take(it) in expanded }
    }

    fun open() { layer = ReaderMenuLayer.Menu }

    fun showSettings() = openSettings(ReaderSettingsSection.Controls)
    fun showTheme() = openSettings(ReaderSettingsSection.Theme)
    fun showTypography() = openSettings(ReaderSettingsSection.Typography)

    private fun openSettings(section: ReaderSettingsSection) {
        seekPreview = null
        settingsSection = section
        layer = ReaderMenuLayer.Settings
    }

    fun showBookmarks() {
        seekPreview = null
        layer = ReaderMenuLayer.Bookmarks
    }

    fun showSearch() {
        seekPreview = null
        layer = ReaderMenuLayer.Search
    }

    fun showContents(activePath: List<Int>?) {
        layer = ReaderMenuLayer.Contents
        locate(activePath)
    }

    /** 返回一次只关闭一层；正文返回由宿主处理。 */
    fun back(): Boolean {
        seekPreview = null
        layer = when (layer) {
            ReaderMenuLayer.Contents, ReaderMenuLayer.Settings, ReaderMenuLayer.Bookmarks, ReaderMenuLayer.Search -> ReaderMenuLayer.Menu
            ReaderMenuLayer.Menu -> ReaderMenuLayer.Reading
            ReaderMenuLayer.Reading -> return false
        }
        return true
    }

    fun toggle(path: List<Int>) {
        if (path in branches) expanded = if (path in expanded) expanded - setOf(path) else expanded + setOf(path)
    }

    fun expandAll() { expanded = branches.toSet() }
    fun collapseAll() { expanded = emptySet() }

    fun locate(path: List<Int>?) {
        if (path == null || rows.none { it.path == path }) return
        expanded = expanded + (1..path.size).map { path.take(it) }.filter { it in branches }
        locateVersion++
    }

    fun previewSeek(value: Double) { seekPreview = value.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) }

    /** 松手才发一次意图；百分比失效或事件重复时不发起导航。 */
    fun finishSeek(currentPercent: Double?, seek: (Double) -> Unit) {
        val value = seekPreview
        seekPreview = null
        if (currentPercent.isValidReadingPercent() && value != null) seek(value)
    }

    fun beginNavigation() {
        seekPreview = null
        navigationPending = true
    }

    fun cancelPendingNavigation() { navigationPending = false }

    fun settleNavigation(state: ReaderNavigationState) {
        if (!navigationPending || state is ReaderNavigationState.Loading) return
        navigationPending = false
        if (state == ReaderNavigationState.Idle) layer = ReaderMenuLayer.Reading
    }
}

internal fun Double?.isValidReadingPercent(): Boolean = this != null && isFinite() && this in 0.0..1.0
