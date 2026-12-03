package dev.composeepub.demo.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val EdgeResistance = 0.16f

internal class PageTurn(private val reader: ReaderSession, private val scope: CoroutineScope) {
    var offset by mutableFloatStateOf(0f)
        private set

    private var pending by mutableStateOf<PageTarget?>(null)
    private var showError by mutableStateOf(false)
    private var motion: Job? = null
    private var dragging = false
    private var dragOffset = 0f

    val target: PageTarget? get() = reader.adjacent(directionOf(offset))
    val error: Boolean get() = showError || target?.let(reader::failed) == true
    val waiting: Boolean get() = (target ?: pending)?.let { reader.pageAt(it) == null && !reader.failed(it) } == true

    fun startDrag() {
        if (reader.currentPage == null) return
        interrupt()
        dragging = true
        val adjacent = target
        dragOffset = if (adjacent == null) offset / EdgeResistance else offset
        adjacent?.let(reader::prepareTarget)
    }

    fun dragBy(delta: Float) {
        if (!dragging) return
        val previous = target
        dragOffset = (dragOffset + delta).coerceIn(-1f, 1f)
        val adjacent = reader.adjacent(directionOf(dragOffset))
        offset = if (adjacent == null) dragOffset * EdgeResistance else dragOffset
        if (adjacent != null && adjacent != previous) reader.prepareTarget(adjacent)
    }

    fun endDrag(commit: Boolean) {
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
        if (reader.currentPage == null) return false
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
        offset = 0f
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
        pending = adjacent
        motion = scope.launch {
            if (reader.pageAt(adjacent) == null && !reader.failed(adjacent)) {
                // 保留当前页的可读部分，等候目标页排版完成。
                slideTo(-direction * 0.28f)
                snapshotFlow { reader.pageAt(adjacent) != null || reader.failed(adjacent) }.first { it }
            }
            if (reader.failed(adjacent)) {
                pending = null
                showError = true
                slideTo(0f)
            } else {
                slideTo(-direction.toFloat())
                ensureActive()
                reader.commit(adjacent)
                offset = 0f
                pending = null
            }
        }
    }

    private suspend fun slideTo(destination: Float) {
        if (offset == destination) return
        animate(offset, destination, animationSpec = tween(durationMillis = 190)) { value, _ -> offset = value }
    }
}

private fun directionOf(offset: Float): Int = when {
    offset < 0f -> 1
    offset > 0f -> -1
    else -> 0
}
