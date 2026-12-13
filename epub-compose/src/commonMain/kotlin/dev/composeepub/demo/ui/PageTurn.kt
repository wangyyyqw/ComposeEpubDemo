package dev.composeepub.demo.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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

private const val EdgeResistance = 0.16f
private const val PageTurnSettleDurationMillis = 190
private const val ContinuationSettleDurationMillis = 620

private val PageTurnMode.usesCurlGeometry: Boolean
    get() = this == PageTurnMode.SimulationBessel || this == PageTurnMode.Simulation3d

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

class PageTurn(private val reader: ReaderSession, private val scope: CoroutineScope) {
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
    private var paperSize by mutableStateOf(Size.Zero)
    private var besselTouch by mutableStateOf<Offset?>(null)
    private var besselDown by mutableStateOf<Offset?>(null)
    private var besselTop by mutableStateOf(false)
    private var besselHorizontal by mutableStateOf(true)
    private var besselDirection by mutableIntStateOf(1)
    private var navigationVersion = reader.navigationVersion
    // 菜单导航立即令旧位移不可见，不依赖下一帧 LaunchedEffect 才停止绘制旧纸面。
    val offset: Float get() = if (currentNavigation) pageOffset else 0f

    private var pending by mutableStateOf<PageTarget?>(null)
    private var awaitingForward by mutableStateOf(false)
    private var showError by mutableStateOf(false)
    private var motion: Job? = null
    private val queuedDirections = ArrayDeque<Int>()
    private var dragging = false
    private var dragOffset = 0f

    private val currentNavigation: Boolean get() = reader.isActive && navigationVersion == reader.navigationVersion &&
        reader.navigationState !is ReaderNavigationState.Loading && reader.currentPage != null
    val target: PageTarget? get() = if (currentNavigation) reader.adjacent(directionOf(offset)) else null
    val error: Boolean get() = currentNavigation && (showError || target?.let(reader::failed) == true)
    val waiting: Boolean get() = currentNavigation && (awaitingForward ||
        (target ?: pending)?.let { reader.pageAt(it) == null && !reader.failed(it) } == true)

    val besselMirrored: Boolean get() = besselDirection < 0
    val curlMirrored: Boolean get() = besselMirrored

    fun updatePaperSize(size: Size) {
        if (paperSize != size) paperSize = size
    }

    internal fun besselGeometry(size: Size): PageTurnBesselGeometry? {
        if (mode != PageTurnMode.SimulationBessel) return null
        val point = besselTouch ?: return null
        val canonical = if (besselMirrored) Offset(size.width - point.x, point.y) else point
        return PageTurnBesselGeometry.resolve(size, canonical, besselTop, besselHorizontal)
    }

    internal fun curl3dGeometry(size: Size): PageTurnCurl3dGeometry? {
        if (mode != PageTurnMode.Simulation3d) return null
        val point = besselTouch ?: return null
        val canonicalX = if (besselMirrored) size.width - point.x else point.x
        val touch = Offset(canonicalX, if (besselHorizontal) size.height / 2f else point.y)
        val grabY = if (besselHorizontal) size.height / 2f else if (besselTop) 0f else size.height
        return PageTurnCurl3dGeometry.resolve(size, Offset(size.width, grabY), touch)
    }

    fun startDrag(position: Offset? = null, size: Size? = null) {
        if (!canTurn()) return
        interrupt()
        dragging = true
        if (mode.usesCurlGeometry) {
            if (size != null) paperSize = size
            val down = position ?: besselDown ?: Offset(paperSize.width, paperSize.height / 2f)
            besselDirection = if (offset > 0f) -1 else 1
            besselDown = down
            besselTouch = down
            besselTop = down.y < paperSize.height / 2f
            besselHorizontal = kotlin.math.abs(down.y - paperSize.height / 2f) <= paperSize.height / 40f
        }
        val adjacent = target
        dragOffset = if (adjacent == null) offset / EdgeResistance else offset
        adjacent?.let(reader::prepareTarget)
    }

    fun dragBy(delta: Float, position: Offset? = null) {
        if (!currentNavigation) { reset(); return }
        if (!dragging) return
        val previous = target
        dragOffset = (dragOffset + delta).coerceIn(-1f, 1f)
        if (mode.usesCurlGeometry) {
            if (dragOffset != 0f) besselDirection = if (dragOffset < 0f) 1 else -1
            if (position != null) besselTouch = position
        }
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
        // 已就绪的翻页动画按输入顺序处理，未发布邻页时仍只保留一次前进意图。
        if (pending?.let(reader::pageAt) != null) {
            if (mode != PageTurnMode.Simulation3d) queuedDirections.addLast(direction)
            return true
        }
        val adjacent = reader.adjacent(direction)
        if (dragging || (awaitingForward && direction > 0) || (adjacent != null && adjacent == pending)) return true
        prepareBesselNavigation(direction)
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
        besselTouch = null
        besselDown = null
        navigationVersion = reader.navigationVersion
    }

    private fun prepareBesselNavigation(direction: Int) {
        if (!mode.usesCurlGeometry || paperSize == Size.Zero) return
        besselDirection = if (direction < 0) -1 else 1
        val x = if (direction < 0) 0f else paperSize.width
        val point = Offset(x, paperSize.height / 2f)
        besselDown = point
        besselTouch = point
        besselTop = false
        besselHorizontal = true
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
            var step = direction
            while (settleTurn(step, version)) {
                step = queuedDirections.removeFirstOrNull() ?: return@launch
                // 上一页提交后再取邻页，反向和跨章输入都以新的当前位置为准。
                val next = reader.adjacent(step)
                if (next == null && !(step > 0 && reader.currentChapterPending)) break
                prepareBesselNavigation(step)
                next?.let(reader::prepareTarget)
                pending = next
                awaitingForward = next == null
            }
            queuedDirections.clear()
        }
    }

    private suspend fun CoroutineScope.settleTurn(direction: Int, version: Int): Boolean {
        checkVersion(version)
        val target = pending ?: awaitForward(direction, version)
        awaitingForward = false
        pending = target
        if (target != null && reader.pageAt(target) == null && !reader.failed(target)) {
            // 保留当前页的可读部分，等候目标页排版完成。
            if (mode == PageTurnMode.SlideHorizontal) slideTo(-direction * 0.28f)
            snapshotFlow { reader.pageAt(target) != null || reader.failed(target) || !currentNavigation }.first { it }
        }
        checkVersion(version)
        if (target == null || reader.failed(target)) {
            pending = null
            showError = target != null
            if (mode == PageTurnMode.None) pageOffset = 0f else slideTo(0f)
            return false
        }
        if (mode != PageTurnMode.None) slideTo(-direction.toFloat())
        ensureActive()
        checkVersion(version)
        reader.commit(target)
        pageOffset = 0f
        besselTouch = null
        besselDown = null
        pending = null
        return true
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
        val startOffset = offset
        val startTouch = besselTouch
        val endTouch = if (mode.usesCurlGeometry && startTouch != null) {
            if (destination == 0f) besselDown ?: startTouch else Offset(
                if (destination < 0f) -paperSize.width else 2f * paperSize.width,
                besselDown?.y ?: startTouch.y,
            )
        } else null
        val continuation = mode == PageTurnMode.Continuation
        val durationMillis = if (continuation) {
            (ContinuationSettleDurationMillis * abs(destination - startOffset))
                .roundToInt().coerceIn(120, ContinuationSettleDurationMillis)
        } else {
            PageTurnSettleDurationMillis
        }
        val animationSpec: AnimationSpec<Float> = if (continuation) {
            tween(durationMillis = durationMillis, easing = androidx.compose.animation.core.LinearEasing)
        } else {
            tween(durationMillis = durationMillis)
        }
        animate(offset, destination, animationSpec = animationSpec) { value, _ ->
            checkVersion(version)
            pageOffset = value
            if (startTouch != null && endTouch != null && destination != startOffset) {
                val fraction = ((value - startOffset) / (destination - startOffset)).coerceIn(0f, 1f)
                besselTouch = Offset(
                    startTouch.x + (endTouch.x - startTouch.x) * fraction,
                    startTouch.y + (endTouch.y - startTouch.y) * fraction,
                )
            }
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
