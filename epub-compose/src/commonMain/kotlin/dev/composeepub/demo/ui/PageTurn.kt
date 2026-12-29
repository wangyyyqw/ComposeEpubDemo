package dev.composeepub.demo.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import kotlin.math.roundToInt
import kotlin.math.sign

private const val EdgeResistance = 0.16f
private const val ColdTurnLimit = .08f
private const val TapMillis = 150
private const val QueuedMillis = 95
private const val MinDragMillis = 72

/** 速度以每秒页宽计。反向甩回可以撤销长拖，短促轻扫无需拖过四分之一页。 */
internal fun acceptsCoverDrag(distance: Float, velocity: Float): Boolean {
    val speed = velocity * distance.sign
    return distance != 0f && speed > -.8f && (speed >= .8f || abs(distance) >= .24f)
}

internal fun coverSettleMillis(remaining: Float, speed: Float): Int {
    val duration = MinDragMillis + (TapMillis - MinDragMillis) * remaining
    val travel = if (speed > 0f) remaining * 1000f / speed else duration
    return minOf(duration, travel).roundToInt().coerceIn(MinDragMillis, TapMillis)
}

class PageTurn(private val reader: ReaderSession, private val scope: CoroutineScope) {
    // 逻辑页序不变，手指位移、速度和纸面移动共用同一方向。
    internal val horizontalSign: Float get() = if (reader.readsFromRight) -1f else 1f
    private var pageOffset by mutableFloatStateOf(0f)
    private var navigationVersion by mutableIntStateOf(reader.navigationVersion)
    // 菜单导航立即令旧位移不可见，不依赖下一帧 LaunchedEffect 才停止绘制旧纸面。
    val offset: Float get() = if (currentNavigation) pageOffset else 0f

    private var pending by mutableStateOf<PageTarget?>(null)
    private var awaitingForward by mutableStateOf(false)
    private var showError by mutableStateOf(false)
    private var motion: Job? = null
    private val queuedDirections = ArrayDeque<Int>()
    private var dragging by mutableStateOf(false)
    private var dragOffset = 0f
    private var prepared: PageTarget? = null
    private var catchUp = 1f
    internal var layerDirection by mutableIntStateOf(1)
        private set

    private val currentNavigation: Boolean get() = reader.isActive && navigationVersion == reader.navigationVersion &&
        reader.navigationState !is ReaderNavigationState.Loading && reader.currentPage != null
    val target: PageTarget? get() = if (currentNavigation) reader.adjacent(directionOf(offset)) else null
    private val requested: PageTarget? get() = if (dragging) target else pending
    val error: Boolean get() = currentNavigation && (showError || requested?.let(reader::failed) == true)
    val waiting: Boolean get() = currentNavigation && (awaitingForward ||
        requested?.let { reader.pageAt(it) == null && !reader.failed(it) } == true)

    fun startDrag() {
        if (!canTurn()) return
        interrupt()
        dragging = true
        val adjacent = target
        dragOffset = if (adjacent == null) offset / EdgeResistance else offset
        trackTarget(adjacent)
    }

    fun dragBy(delta: Float) {
        if (!currentNavigation) { reset(); return }
        if (!dragging) return
        dragOffset = (dragOffset + delta).coerceIn(-1f, 1f)
        val direction = directionOf(dragOffset)
        val adjacent = reader.adjacent(direction)
        if (direction != 0) layerDirection = direction
        if (adjacent != prepared) trackTarget(adjacent)
        pageOffset = if (adjacent == null) dragOffset * EdgeResistance else trackedOffset()
    }

    private fun trackedOffset(): Float {
        if (catchUp == 1f) return dragOffset
        val preview = dragOffset.coerceIn(-ColdTurnLimit, ColdTurnLimit)
        return preview + (dragOffset - preview) * catchUp
    }

    /** 保留手指的真实位移用于松手判断。目标在拖动中到达时，平滑追上最新触点。 */
    private fun trackTarget(adjacent: PageTarget?) {
        motion?.cancel()
        prepare(adjacent)
        catchUp = 1f
        if (adjacent == null || reader.pageAt(adjacent) != null) return
        catchUp = 0f
        val version = navigationVersion
        motion = scope.launch {
            awaitTarget(adjacent)
            checkVersion(version)
            if (reader.failed(adjacent)) return@launch
            animate(0f, 1f, animationSpec = tween(MinDragMillis, easing = EaseOutCubic)) { fraction, _ ->
                checkVersion(version)
                catchUp = fraction
                pageOffset = trackedOffset()
            }
        }
    }

    private fun prepare(next: PageTarget?) {
        if (prepared == next) return
        val previous = prepared
        prepared = next
        if (next != null) reader.prepareTarget(next)
        else if (previous != null && currentNavigation && previous.chapterIndex != reader.currentChapterIndex) {
            val page = reader.currentChapterPageNumber ?: return
            reader.prepareTarget(PageTarget(reader.currentChapterIndex, page - 1))
        }
    }

    fun endDrag(commit: Boolean) = releaseDrag(commit, 0f)

    internal fun releaseDrag(commit: Boolean, velocity: Float) {
        if (!currentNavigation) { reset(); return }
        if (!dragging) return
        dragging = false
        val direction = directionOf(dragOffset)
        val adjacent = reader.adjacent(direction)
        if (commit && acceptsCoverDrag(dragOffset, velocity) &&
            (adjacent != null || direction > 0 && reader.currentChapterPending)) {
            if (adjacent == null) pageOffset = 0f
            moveTo(adjacent, direction, velocity)
        } else {
            restore(velocity)
        }
    }

    fun navigate(direction: Int): Boolean {
        if (!canTurn()) return false
        // 已就绪的翻页动画按输入顺序处理，未发布邻页时仍只保留一次前进意图。
        if (pending?.let(reader::pageAt) != null) {
            queuedDirections.addLast(direction)
            return true
        }
        val adjacent = reader.adjacent(direction)
        if (dragging || (awaitingForward && direction > 0) || (adjacent != null && adjacent == pending)) return true
        if (adjacent == null) {
            if (direction > 0 && reader.currentChapterPending) moveTo(null, direction)
            else if (awaitingForward || pending != null || offset != 0f) restore()
        } else {
            moveTo(adjacent, direction)
        }
        return true
    }

    fun reset() {
        interrupt()
        prepare(null)
        dragging = false
        pageOffset = 0f
        layerDirection = 1
        navigationVersion = reader.navigationVersion
    }

    // 宿主可能在下一帧重组前已对新页面发出输入，迟到的导航通知只清理旧版本。
    internal fun resetIfNavigationChanged() {
        if (navigationVersion != reader.navigationVersion) reset()
    }

    private fun canTurn(): Boolean {
        resetIfNavigationChanged()
        return currentNavigation
    }

    private fun interrupt() {
        motion?.cancel()
        queuedDirections.clear()
        pending = null
        awaitingForward = false
        showError = false
    }

    private fun restore(velocity: Float = 0f) {
        interrupt()
        if (prepared?.let(reader::pageAt) == null || offset == 0f) prepare(null)
        if (offset != 0f) motion = scope.launch {
            slideTo(0f, velocity)
            prepare(null)
        }
    }

    private fun moveTo(adjacent: PageTarget?, direction: Int, velocity: Float? = null) {
        interrupt()
        prepare(adjacent)
        val version = navigationVersion
        layerDirection = direction
        pending = adjacent
        awaitingForward = adjacent == null
        motion = scope.launch {
            var step = direction
            var speed = velocity
            while (settleTurn(step, version, speed)) {
                speed = null
                step = queuedDirections.removeFirstOrNull() ?: return@launch
                // 上一页提交后再取邻页，反向和跨章输入都以新的当前位置为准。
                val next = reader.adjacent(step)
                if (next == null && !(step > 0 && reader.currentChapterPending)) break
                prepare(next)
                layerDirection = step
                pending = next
                awaitingForward = next == null
            }
            queuedDirections.clear()
        }
    }

    private suspend fun CoroutineScope.settleTurn(direction: Int, version: Int, velocity: Float?): Boolean {
        checkVersion(version)
        val target = pending ?: awaitForward(direction, version)
        awaitingForward = false
        pending = target
        if (target != null) awaitTarget(target)
        checkVersion(version)
        if (target == null || reader.failed(target)) {
            pending = null
            showError = target != null
            slideTo(0f, 0f)
            prepare(null)
            return false
        }
        slideTo(-direction.toFloat(), velocity)
        ensureActive()
        checkVersion(version)
        reader.commit(target)
        prepared = null
        pageOffset = 0f
        pending = null
        return true
    }

    private suspend fun awaitTarget(target: PageTarget) {
        if (reader.pageAt(target) != null || reader.failed(target)) return
        snapshotFlow { reader.pageAt(target) != null || reader.failed(target) || !currentNavigation }.first { it }
    }

    private suspend fun awaitForward(direction: Int, version: Int): PageTarget? {
        // 临时末页只保留一次前进意图，真实邻页发布前不构造目标。
        snapshotFlow { !currentNavigation || reader.adjacent(direction) != null || !reader.currentChapterPending }.first { it }
        checkVersion(version)
        return reader.adjacent(direction)?.also(::prepare)
    }

    private suspend fun slideTo(destination: Float, velocity: Float?) {
        val version = navigationVersion
        checkVersion(version)
        val start = offset
        if (start == destination) return
        val distance = abs(destination - start)
        val speed = (velocity ?: 0f) * (destination - start).sign
        val duration = when {
            queuedDirections.isNotEmpty() -> QueuedMillis
            velocity == null -> TapMillis
            else -> coverSettleMillis(distance, speed)
        }
        // 沿松手速度接续到静止，避免收尾先停再加速。连续点击只缩短动画，不跳过页码。
        val slope = (speed * duration / (distance * 1000f)).coerceIn(0f, 3f)
        val easing = if (velocity != null && speed <= 0f) EaseOutCubic
            else CubicBezierEasing(1f / 3f, slope / 3f, 2f / 3f, 1f)
        animate(start, destination, animationSpec = tween(duration, easing = easing)) { value, _ ->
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
