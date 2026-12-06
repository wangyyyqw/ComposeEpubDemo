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

internal data class PageTurnPaintGeometry(
    val currentShift: Float,
    val adjacentShift: Float,
    val adjacentOnTop: Boolean,
    val edgeShadowX: Float? = null,
    val stackMaskAlpha: Float = 0f,
)

/** 将逻辑进度转换为纸面位置、层级与堆叠罩灰；Cover 前进露出底页，后退由目标页盖入。 */
internal fun pageTurnPaintGeometry(mode: PageTurnMode, offset: Float, width: Float): PageTurnPaintGeometry {
    if (mode == PageTurnMode.CoverStack) {
        val progress = abs(offset)
        if (offset < 0f) return PageTurnPaintGeometry(
            currentShift = offset * width,
            adjacentShift = 0.08f * (1f - progress) * width,
            adjacentOnTop = false,
            edgeShadowX = (1f + offset) * width,
            stackMaskAlpha = 0.22f * progress,
        )
        if (offset > 0f) return PageTurnPaintGeometry(
            currentShift = 0.08f * progress * width,
            adjacentShift = -(1f - progress) * width,
            adjacentOnTop = true,
            edgeShadowX = offset * width,
            stackMaskAlpha = 0.22f * (1f - progress),
        )
    }
    if (mode == PageTurnMode.Cover) {
        if (offset < 0f) return PageTurnPaintGeometry(
            currentShift = offset * width,
            adjacentShift = 0f,
            adjacentOnTop = false,
            edgeShadowX = (1f + offset) * width,
        )
        if (offset > 0f) return PageTurnPaintGeometry(
            currentShift = 0f,
            adjacentShift = (offset - 1f) * width,
            adjacentOnTop = true,
            edgeShadowX = offset * width,
        )
    }
    val shift = offset * width
    val step = if (shift < 0f) width else -width
    return PageTurnPaintGeometry(shift, shift + step, adjacentOnTop = true)
}

internal class PageTurn(private val reader: ReaderSession, private val scope: CoroutineScope) {
    private var selectedMode by mutableStateOf(PageTurnMode.Cover)
    var mode: PageTurnMode
        get() = selectedMode
        set(value) {
            if (selectedMode != value) {
                selectedMode = value
                reset()
            }
        }
    var noAnimationPageTurn: Boolean
        get() = mode == PageTurnMode.None
        set(value) { mode = if (value) PageTurnMode.None else PageTurnMode.SlideHorizontal }
    private var pageOffset by mutableFloatStateOf(0f)
    private var navigationVersion = reader.navigationVersion
    // 菜单导航立即令旧位移不可见，不依赖下一帧 LaunchedEffect 才停止绘制旧纸面。
    val offset: Float get() = if (currentNavigation) pageOffset else 0f

    private var pending by mutableStateOf<PageTarget?>(null)
    private var awaitingForward by mutableStateOf(false)
    private var showError by mutableStateOf(false)
    private var motion: Job? = null
    private var dragging = false
    private var dragOffset = 0f

    private val currentNavigation: Boolean get() = navigationVersion == reader.navigationVersion &&
        reader.navigationState !is ReaderNavigationState.Loading && reader.currentPage != null
    val target: PageTarget? get() = if (currentNavigation) reader.adjacent(directionOf(offset)) else null
    val error: Boolean get() = currentNavigation && (showError || target?.let(reader::failed) == true)
    val waiting: Boolean get() = currentNavigation && (awaitingForward ||
        (target ?: pending)?.let { reader.pageAt(it) == null && !reader.failed(it) } == true)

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
        if (dragging || (awaitingForward && direction > 0) || (adjacent != null && adjacent == pending)) return true
        if (adjacent == null) {
            if (direction > 0 && reader.currentChapterPending) moveTo(null, direction)
            else if (awaitingForward || pending != null || offset != 0f) restore()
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
        return currentNavigation
    }

    private fun interrupt() {
        motion?.cancel()
        pending = null
        awaitingForward = false
        showError = false
    }

    private fun restore() {
        interrupt()
        if (mode == PageTurnMode.None) pageOffset = 0f else motion = scope.launch { slideTo(0f) }
    }

    private fun moveTo(adjacent: PageTarget?, direction: Int) {
        interrupt()
        val version = navigationVersion
        pending = adjacent
        awaitingForward = adjacent == null
        motion = scope.launch {
            checkVersion(version)
            val target = adjacent ?: awaitForward(direction, version)
            awaitingForward = false
            pending = target
            if (target == null) {
                if (mode == PageTurnMode.None) pageOffset = 0f else slideTo(0f)
                return@launch
            }
            if (reader.pageAt(target) == null && !reader.failed(target)) {
                // 保留当前页的可读部分，等候目标页排版完成。
                if (mode == PageTurnMode.SlideHorizontal) slideTo(-direction * 0.28f)
                snapshotFlow { reader.pageAt(target) != null || reader.failed(target) || !currentNavigation }.first { it }
            }
            checkVersion(version)
            if (reader.failed(target)) {
                pending = null
                showError = true
                if (mode == PageTurnMode.None) pageOffset = 0f else slideTo(0f)
            } else {
                if (mode != PageTurnMode.None) slideTo(-direction.toFloat())
                ensureActive()
                checkVersion(version)
                reader.commit(target)
                pageOffset = 0f
                pending = null
            }
        }
    }

    private suspend fun awaitForward(direction: Int, version: Int): PageTarget? {
        // 临时末页只保留一次前进意图，真实邻页发布前不构造目标。
        if (mode == PageTurnMode.SlideHorizontal) slideTo(-direction * 0.28f)
        snapshotFlow { !currentNavigation || reader.adjacent(direction) != null || !reader.currentChapterPending }.first { it }
        checkVersion(version)
        return reader.adjacent(direction)?.also(reader::prepareTarget)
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
