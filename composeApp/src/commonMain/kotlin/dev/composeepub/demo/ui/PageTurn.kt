package dev.composeepub.demo.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import dev.composeepub.demo.navigation.ReaderNavigationState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val EdgeResistance = 0.16f

internal class PageTurn(private val reader: ReaderSession, private val scope: CoroutineScope) {
    private var pageOffset by mutableFloatStateOf(0f)
    private var navigationVersion = reader.navigationVersion
    // 菜单导航立即令旧位移不可见，不依赖下一帧 LaunchedEffect 才停止绘制旧纸面。
    val offset: Float get() = if (currentNavigation) pageOffset else 0f

    private var pending by mutableStateOf<PageTarget?>(null)
    private var showError by mutableStateOf(false)
    private var motion: Job? = null
    private var dragging = false
    private var dragOffset = 0f

    private val currentNavigation: Boolean get() = navigationVersion == reader.navigationVersion &&
        reader.navigationState !is ReaderNavigationState.Loading
    val target: PageTarget? get() = if (currentNavigation) reader.adjacent(directionOf(offset)) else null
    val error: Boolean get() = currentNavigation && (showError || target?.let(reader::failed) == true)
    val waiting: Boolean get() = currentNavigation && (target ?: pending)?.let { reader.pageAt(it) == null && !reader.failed(it) } == true

    fun startDrag() {
        if (!canTurn()) return
        interrupt()
        dragging = true
        val adjacent = target
        dragOffset = if (adjacent == null) offset / EdgeResistance else offset
        adjacent?.let(reader::prepareTarget)
    }

    fun dragBy(delta: Float) {
        if (!currentNavigation) { reset(); return }
        if (!dragging) return
        val previous = target
        dragOffset = (dragOffset + delta).coerceIn(-1f, 1f)
        val adjacent = reader.adjacent(directionOf(dragOffset))
        pageOffset = if (adjacent == null) dragOffset * EdgeResistance else dragOffset
        if (adjacent != null && adjacent != previous) reader.prepareTarget(adjacent)
    }

    fun endDrag(commit: Boolean) {
        if (!currentNavigation) { reset(); return }
        if (!dragging) return
        dragging = false
        val adjacent = target
        if (commit && adjacent != null && abs(offset) >= 0.24f) {
            moveTo(adjacent, directionOf(offset))
        } else {
            restore()
        }
    }

    fun navigate(direction: Int): Boolean {
        if (!canTurn()) return false
        val adjacent = reader.adjacent(direction)
        if (dragging || (adjacent != null && adjacent == pending)) return true
        if (adjacent == null) {
            if (pending != null || offset != 0f) restore()
        } else {
            reader.prepareTarget(adjacent)
            moveTo(adjacent, direction)
        }
        return true
    }

    fun reset() {
        interrupt()
        dragging = false
        pageOffset = 0f
        navigationVersion = reader.navigationVersion
    }

    private fun canTurn(): Boolean {
        if (navigationVersion != reader.navigationVersion) reset()
        return currentNavigation && reader.currentPage != null
    }

    private fun interrupt() {
        motion?.cancel()
        pending = null
        showError = false
    }

    private fun restore() {
        interrupt()
        motion = scope.launch { slideTo(0f) }
    }

    private fun moveTo(adjacent: PageTarget, direction: Int) {
        interrupt()
        val version = navigationVersion
        pending = adjacent
        motion = scope.launch {
            checkVersion(version)
            if (reader.pageAt(adjacent) == null && !reader.failed(adjacent)) {
                // 保留当前页的可读部分，等候目标页排版完成。
                slideTo(-direction * 0.28f)
                snapshotFlow { reader.pageAt(adjacent) != null || reader.failed(adjacent) || !currentNavigation }.first { it }
            }
            checkVersion(version)
            if (reader.failed(adjacent)) {
                pending = null
                showError = true
                slideTo(0f)
            } else {
                slideTo(-direction.toFloat())
                ensureActive()
                checkVersion(version)
                reader.commit(adjacent)
                pageOffset = 0f
                pending = null
            }
        }
    }

    private suspend fun slideTo(destination: Float) {
        val version = navigationVersion
        checkVersion(version)
        if (offset == destination) return
        animate(offset, destination, animationSpec = tween(durationMillis = 190)) { value, _ ->
            checkVersion(version)
            pageOffset = value
        }
    }

    private fun checkVersion(version: Int) {
        if (version != reader.navigationVersion || !currentNavigation) throw CancellationException("翻页已被菜单导航替换")
    }
}

private fun directionOf(offset: Float): Int = when {
    offset < 0f -> 1
    offset > 0f -> -1
    else -> 0
}
