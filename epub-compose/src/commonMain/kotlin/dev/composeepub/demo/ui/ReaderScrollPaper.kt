package dev.composeepub.demo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderStickyGroup
import dev.composeepub.demo.layout.drawReaderStickyGroup
import dev.composeepub.engine.hitTestGalleryPage
import dev.composeepub.demo.layout.ReaderPaintPalette
import dev.composeepub.demo.navigation.ReaderNavigationState
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 连续模式只把稳定切片放入 LazyColumn；每个切片的高度来自 CSS extent，而不是分页视口高度。
 * LazyColumn 仅负责回收，正文绘制和分页模式共用 ReaderPage 的真实载荷。
 */
@Composable
internal fun ReaderScrollPaper(
    reader: ReaderSession,
    modifier: Modifier,
    preferences: ReaderPreferences,
    interaction: ReaderPaperInteraction,
    list: LazyListState = rememberLazyListState(),
    measurer: androidx.compose.ui.text.TextMeasurer? = null,
    probe: ReaderScrollPaperProbe? = null,
) {
    ReaderDeviceControls(preferences.keepScreenOn, volumeKeyPaging = false) { }
    if (probe != null) androidx.compose.runtime.SideEffect { probe.paperCompositionCommits++ }
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var paperSize by remember { mutableStateOf(IntSize.Zero) }
    var restoreInFlight by remember(reader) { mutableStateOf<ReaderScrollViewport?>(null) }
    val geometry = readerPaperGeometry(
        paperSize, density.density, preferences.margins,
        continuousCornerInfo(preferences.cornerInfo), preferences.showDeviceStatus,
    )
    val style = remember(preferences.fontSizePx, preferences.lineHeightMultiplier, preferences.paragraphSpacingPx) {
        preferences.readerStyle()
    }
    // 读取组合中的恢复状态作为 effect key；导航已就绪但 pages 未变化时也必须滚到新锚点。
    val restorePosition = reader.scrollRestorePosition
    val activeMeasurer = measurer ?: remember(reader) {
        androidx.compose.ui.text.TextMeasurer(
            reader.fontResolver,
            androidx.compose.ui.unit.Density(1f, 1f),
            androidx.compose.ui.unit.LayoutDirection.Ltr,
        )
    }
    val pages by remember(reader) { derivedStateOf { reader.scrollPages } }
    val window = remember(pages) { ScrollPaperWindow(pages) }
    val galleries = remember(pages, interaction.enabled) { ReaderGallerySelection() }
    val latestWindow = rememberUpdatedState(window)
    val windowVersion = reader.navigationVersion
    val palette = preferences.readerPalette(isSystemInDarkTheme())
    val paints = remember(reader, windowVersion, palette) { PaperPaintCache(palette) }
    val layers = rememberPaperLayers(reader, paints)
    // 撤销邻章保护或切章会立即检查共享预算，不能等待预绘协程下一次收到窗口。
    val beforeChapterBudget = rememberUpdatedState {
        window.visibleRange(list.layoutInfo.visibleItemsInfo)?.let { range ->
            evictOffscreenPaperLayers(window, range, galleries.takeIf { interaction.enabled }, layers)
        }
    }
    val scrollLayoutState = remember(list) { derivedStateOf { list.layoutInfo } }
    val sticky = remember(reader, window, scrollLayoutState, density.density) {
        // 无吸顶内容时，滚动不需要遍历章节或跟踪视口偏移。
        val hasSticky = window.pages.any { it.segment.content.stickyGroups.isNotEmpty() }
        derivedStateOf {
            if (hasSticky) stickyPlacements(reader, window.pages, scrollLayoutState.value, density.density)
            else emptyList()
        }
    }
    val showSticky by remember(sticky) { derivedStateOf { sticky.value.isNotEmpty() } }
    val footnotes = remember(reader, scope) { ScrollFootnoteController(reader, scope) }
    // 允许采样手势结束后的惯性，禁用交互或恢复位置后须等新的用户位移。
    var userScrollVersion by remember(reader, interaction.enabled) { mutableStateOf<Int?>(null) }
    val recordUserConsumption = rememberUpdatedState {
        if (interaction.enabled && windowVersion == reader.navigationVersion && restoreInFlight == null &&
            reader.scrollRestorePosition == null && reader.navigationState !is ReaderNavigationState.Loading
        ) userScrollVersion = windowVersion
    }
    val userScroll = remember(reader) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && consumed.y != 0f) recordUserConsumption.value()
                return Offset.Zero
            }
        }
    }
    val latestViewport = rememberUpdatedState<() -> ReaderScrollViewport?> {
        if (windowVersion != reader.navigationVersion || userScrollVersion != windowVersion ||
            restoreInFlight != null || reader.scrollRestorePosition != null ||
            reader.currentPage == null || reader.navigationState is ReaderNavigationState.Loading
        ) null else currentScrollViewport(window, list, density.density, windowVersion)
    }
    val provider = remember(reader) { { latestViewport.value() } }
    DisposableEffect(footnotes) { onDispose { footnotes.dismiss() } }
    DisposableEffect(reader, provider) {
        reader.registerViewportSnapshotProvider(provider)
        onDispose {
            reader.flushScrollPosition()
            reader.unregisterViewportSnapshotProvider(provider)
        }
    }

    // 滚动切片纵向首尾相接，左右出血仍按整张纸测量和绘制。
    val paper = Rect(-geometry.contentOrigin.x / density.density, 0f,
        (paperSize.width - geometry.contentOrigin.x) / density.density, geometry.viewport.height.toFloat())
    val dark = !preferences.inkMode && preferences.appearance.resolve(isSystemInDarkTheme()).isDark
    LaunchedEffect(reader, geometry.viewport, style, density.density, paper, dark) {
        if (geometry.viewport.width > 0 && geometry.viewport.height > 0) {
            reader.setEpubContentSize(geometry.viewport, activeMeasurer, style, density.density, paper, dark)
        }
    }
    LaunchedEffect(reader.navigationVersion) { footnotes.dismiss() }
    LaunchedEffect(list, interaction.enabled) {
        // 列表禁用只拦截新输入，松手后已启动的惯性仍会移动视口。
        if (!interaction.enabled && list.isScrollInProgress) list.stopScroll()
    }
    LaunchedEffect(reader, window, reader.navigationVersion, restorePosition, density.density) {
        val restore = restorePosition?.takeIf { it.navigationVersion == reader.navigationVersion }
        if (restore == null) {
            restoreInFlight = null
            return@LaunchedEffect
        }
        userScrollVersion = null
        val index = window.pages.indexOfFirst { it.chapterIndex == restore.chapterIndex && it.pageIndex == restore.pageIndex }
        if (index < 0) return@LaunchedEffect
        restoreInFlight = restore
        if (list.firstVisibleItemIndex != index ||
            kotlin.math.abs(list.firstVisibleItemScrollOffset / density.density - restore.offset) >= 1f
        ) list.scrollToItem(index, cssToPx(restore.offset, density.density))
        val actual = currentScrollViewport(window, list, density.density, restore.navigationVersion)
            ?: snapshotFlow { currentScrollViewport(window, list, density.density, restore.navigationVersion) }
                .filterNotNull().first()
        if (reader.acknowledgeScrollRestore(actual, restore)) {
            restoreInFlight = null
        }
    }
    LaunchedEffect(reader, windowVersion, density.density) {
        snapshotFlow { latestViewport.value() }.collectLatest { actual ->
            if (actual == null) return@collectLatest
            if (restoreInFlight != null || reader.scrollRestorePosition != null) return@collectLatest
            footnotes.dismiss()
            if (actual.chapterIndex != reader.currentChapterIndex) beforeChapterBudget.value()
            reader.stageScrollPosition(actual.chapterIndex, actual.pageIndex, actual.offset, actual.navigationVersion)
            delay(300)
            if (reader.navigationVersion == actual.navigationVersion) reader.flushScrollPosition()
        }
    }
    LaunchedEffect(reader, list, density.density) {
        snapshotFlow { scrollPreparationChapter(reader, list, latestWindow.value, density.density) }.collectLatest { chapter ->
            if (chapter == null) return@collectLatest
            beforeChapterBudget.value()
            if (chapter == reader.currentChapterIndex) reader.prepareTarget(PageTarget(chapter, 0))
            else reader.prepareScrollChapter(chapter)
        }
    }

    val tapHandler = rememberUpdatedState<(Offset) -> Unit> tap@{ position ->
        val point = position - geometry.contentOrigin
        val layout = list.layoutInfo
        val viewport = layout.viewportSize
        val stickyHit = sticky.value.firstNotNullOfOrNull { placement ->
            stickySourcePoint(placement, position, geometry.contentOrigin, density.density)?.let { local ->
                val source = placement.page.segment.content
                reader.hitTestNoteTap(source, placement.page.chapterIndex, local) {
                    reader.hitTestScrollPage(placement.page.chapterIndex, placement.page.pageIndex, it)
                }?.let { Triple(placement.page, source, it) }
            }
        }
        if (stickyHit != null) {
            footnotes.open(stickyHit.first, stickyHit.second, stickyHit.third, false, interaction.onOpenMenu)
            return@tap
        }
        val item = layout.visibleItemsInfo.firstOrNull {
            position.x >= 0f && position.x < viewport.width && point.y >= 0f && point.y < viewport.height &&
                point.y >= it.offset && point.y < it.offset + it.size
        }
        val page = item?.let { window.pageAt(it.index, it.key) ?: return@tap }
        val hit = if (item != null && page != null) {
            val local = Offset(point.x / density.density, (point.y - item.offset) / density.density)
            val content = galleries.displayed(page.segment.content)
            reader.hitTestNoteTap(content, page.chapterIndex, local) {
                if (content === page.segment.content) reader.hitTestScrollPage(page.chapterIndex, page.pageIndex, it)
                else reader.hitTestGalleryPage(content, it)
            }
        } else null
        val xFraction = if (paperSize.width > 0) position.x / paperSize.width else .5f
        val yFraction = if (paperSize.height > 0) position.y / paperSize.height else .5f
        val action = preferences.tapZones?.actionAt(xFraction, yFraction)
            ?: when (readerTapRegion(xFraction, yFraction, preferences.fullScreenTapNext)) {
                ReaderTapRegion.Previous -> ReaderTapAction.PreviousPage
                ReaderTapRegion.Next -> ReaderTapAction.NextPage
                ReaderTapRegion.Menu -> ReaderTapAction.Menu
            }
        if (hit != null && page != null) {
            footnotes.open(page, page.segment.content, hit, action == ReaderTapAction.Menu, interaction.onOpenMenu)
        } else if (action == ReaderTapAction.Menu) {
            footnotes.dismiss()
            interaction.onOpenMenu()
        }
    }
    Box(
        modifier.fillMaxSize().background(palette.background).onSizeChanged { paperSize = it }
            .scrollPaperTap(reader, interaction.enabled, tapHandler)
            .semantics {
                paneTitle = reader.title
                customActions = if (interaction.enabled) listOf(
                    CustomAccessibilityAction("打开阅读菜单") { interaction.onOpenMenu(); true },
                ) else emptyList()
            },
    ) {
        ScrollPaperList(
            reader = reader,
            window = window,
            userScrollEnabled = interaction.enabled,
            galleries = galleries.takeIf { interaction.enabled },
            list = list,
            layoutInfo = scrollLayoutState,
            palette = palette,
            originX = geometry.contentOrigin.x,
            sticky = sticky,
            paints = paints,
            layers = layers,
            probe = probe,
            modifier = Modifier.fillMaxSize()
                .nestedScroll(userScroll)
                .padding(top = (geometry.contentOrigin.y / density.density).dp,
                    bottom = continuousContentBottomDp(paperSize, density.density, geometry).dp),
        )
        if (showSticky) {
            Canvas(Modifier.fillMaxSize()) {
                clipRect(
                    geometry.contentOrigin.x, geometry.contentOrigin.y,
                    geometry.contentOrigin.x + geometry.viewport.width * density.density,
                    geometry.contentOrigin.y + geometry.viewport.height * density.density,
                ) {
                    for (placement in sticky.value) {
                        val content = placement.page.segment.content
                        val pagePaint = paints.paint(content)
                        val originalMarks = reader.searchHighlight
                            ?.takeIf { it.chapterIndex == placement.page.chapterIndex }
                            ?.rectsForPage(placement.page.pageIndex).orEmpty()
                        val shift = reader.pageAt(PageTarget(placement.page.chapterIndex, placement.page.pageIndex))
                            ?.let { scrollGeometryShift(content, it) } ?: 0f
                        val marks = originalMarks.map { it.translate(Offset(0f, shift)) }
                            .filter { it.overlaps(placement.group.bounds) }
                        translate(
                            left = geometry.contentOrigin.x,
                            top = geometry.contentOrigin.y + placement.screenTop * density.density -
                                placement.group.bounds.top * density.density,
                        ) {
                            scale(density.density, pivot = Offset.Zero) {
                                drawReaderStickyGroup(content, placement.group.id, pagePaint)
                                for (mark in marks) {
                                    drawRect(Color(0xFFFFC107).copy(alpha = 0.35f), mark.topLeft, mark.size)
                                }
                            }
                        }
                    }
                }
            }
        }
        ReaderCornerOverlay(
            reader = reader,
            cornerInfo = continuousCornerInfo(preferences.cornerInfo),
            palette = palette,
            margins = preferences.margins,
            showDeviceStatus = preferences.showDeviceStatus,
        )
        if (reader.currentPage == null && pages.isEmpty()) {
            val message = if (reader.currentChapterFailed) "无法读取这一章。" else "正在排版…"
            ReaderNotice(message, Modifier.align(Alignment.Center).padding(16.dp))
        }
        ScrollFootnoteDialog(reader, footnotes)
    }
}

@Composable
private fun ScrollFootnoteDialog(reader: ReaderSession, footnotes: ScrollFootnoteController) {
    val popup = footnotes.popup ?: return
    val note = popup.resolved.footnote ?: return
    ReaderFootnoteDialog(note, popup.images, footnotes::dismiss, popup.fonts, reader.fontResolver)
}

/** 前章需准备到章尾，回拖接近章首时提前请求；离开章界后恢复普通预算策略。 */
private fun scrollPreparationChapter(reader: ReaderSession, list: LazyListState, window: ScrollPaperWindow, density: Float): Int? {
    if (reader.currentPage == null || reader.navigationState is ReaderNavigationState.Loading ||
        reader.scrollRestorePosition != null) return null
    val layout = list.layoutInfo
    val visible = layout.visibleItemsInfo
    val first = window.visibleBoundary(visible, fromEnd = false)
    if (first < 0) return null
    val last = if (visible.size == 1) first else window.visibleBoundary(visible, fromEnd = true)
    val pages = window.pages
    val current = reader.currentChapterIndex
    val backward = list.lastScrolledBackward
    val nearingStart = current > 0 && backward && pages[first].chapterIndex == current &&
        first == list.firstVisibleItemIndex && window.withinChapterStart(
            first, (layout.viewportSize.height - list.firstVisibleItemScrollOffset) / density,
        )
    val previous = (current - 1).takeIf {
        it >= 0 && (nearingStart || pages[first].chapterIndex < current || pages[first].chapterIndex == current &&
            pages.getOrNull(first - 1)?.chapterIndex != current)
    }
    val next = (current + 1).takeIf {
        it < reader.chapterCount && (pages[last].chapterIndex > current || pages[last].chapterIndex == current &&
            reader.currentChapterPageCount != null && pages.getOrNull(last + 1)?.chapterIndex != current)
    }
    return if (backward) previous ?: next ?: current else next ?: previous ?: current
}

internal fun continuousContentBottomDp(
    paperSize: IntSize,
    density: Float,
    geometry: ReaderPaperGeometry,
): Float {
    return (paperSize.height / density - geometry.contentOrigin.y / density - geometry.viewport.height)
        .coerceAtLeast(0f)
}

@Composable
private fun ScrollPaperList(
    reader: ReaderSession,
    window: ScrollPaperWindow,
    userScrollEnabled: Boolean,
    galleries: ReaderGallerySelection?,
    list: LazyListState,
    layoutInfo: State<LazyListLayoutInfo>,
    palette: ReaderPaintPalette,
    originX: Float,
    sticky: State<List<StickyPlacement>>,
    paints: PaperPaintCache,
    layers: PaperLayers,
    probe: ReaderScrollPaperProbe?,
    modifier: Modifier,
) {
    val pages = window.pages
    val density = LocalDensity.current.density
    if (probe != null) androidx.compose.runtime.SideEffect { probe.listCompositionCommits++ }
    // 每次仅准备可见范围两侧各一片。窗口或滚动方向改变时，取消已经无关的着色任务。
    LaunchedEffect(list, layers, window, galleries) {
        if (probe != null) probe.prefetchEffectStarts++
        try {
            snapshotFlow { window.visibleRange(list.layoutInfo.visibleItemsInfo) }.collectLatest { range ->
                if (range == null) return@collectLatest
                // 切片随列表平移时不重绘，按真实可见键刷新已有图层的使用顺序。
                evictOffscreenPaperLayers(window, range, galleries, layers)
                suspend fun prefetch(index: Int) {
                    val source = pages.getOrNull(index)?.segment?.content ?: return
                    val page = galleries?.displayed(source) ?: source
                    probe?.prefetchGate?.invoke(page)
                    paints.prefetch(page)
                }
                prefetch(range.last + 1)
                prefetch(range.first - 1)
            }
        } finally {
            if (probe != null) probe.prefetchEffectStops++
        }
    }
    if (probe != null) androidx.compose.runtime.SideEffect { probe.paperLayers = layers }
    LazyColumn(modifier, state = list, userScrollEnabled = userScrollEnabled) {
        items(pages.size, key = window::keyAt) { index ->
            if (probe != null) androidx.compose.runtime.SideEffect { probe.segmentCommitEffects++ }
            Box {
                val page = pages[index]
                val source = page.segment.content
                ScrollPaperSegment(reader, page, index, layers, paints, originX, density,
                    galleries?.displayed(source) ?: source, layoutInfo, sticky)
                galleries?.Controls(source, Offset(originX, 0f))
            }
        }
    }
}

private fun evictOffscreenPaperLayers(
    window: ScrollPaperWindow,
    range: IntRange,
    galleries: ReaderGallerySelection?,
    layers: PaperLayers,
) {
    val visiblePages = buildSet {
        for (index in range) {
            val source = window.pages[index].segment.content
            val page = galleries?.displayed(source) ?: source
            add(page)
            layers.touch(page)
        }
    }
    layers.evictOffscreenForBudget(visiblePages)
}

/** 桌面回归用的连续滚动 effect 与可见项提交计数。 */
internal class ReaderScrollPaperProbe {
    var prefetchEffectStarts: Int = 0
    var prefetchEffectStops: Int = 0
    var paperCompositionCommits: Int = 0
    var listCompositionCommits: Int = 0
    var segmentCommitEffects: Int = 0
    internal var prefetchGate: (suspend (ReaderPage) -> Unit)? = null
    internal var paperLayers: PaperLayers? = null
}

@Composable
private fun ScrollPaperSegment(
    reader: ReaderSession,
    page: ReaderScrollPage,
    pageIndex: Int,
    layers: PaperLayers,
    paints: PaperPaintCache,
    originX: Float,
    density: Float,
    content: ReaderPage,
    layoutInfo: State<LazyListLayoutInfo>,
    stickyPlacements: State<List<StickyPlacement>>,
) {
    val extent = page.segment.extent.takeIf { it.isFinite() && it > 0f } ?: content.viewportHeight.toFloat()
    remember(reader, content) { reader.retainPresentedPages(listOf(content)) }
    val paint = remember(content, paints) { paints.paint(content) }
    val fixedBackground = remember(content, paint) {
        paint.withFixedBackgroundViewport(Rect(0f, 0f, content.viewportWidth.toFloat(), content.viewportHeight.toFloat())) != null
    }
    val description = remember(content) { content.paperDescription() }
    Canvas(
        Modifier.fillMaxWidth().height(extent.dp).graphicsLayer {}
            .semantics { if (description.isNotEmpty()) text = description },
    ) {
        val fixedViewport = if (fixedBackground) {
            val currentLayout = layoutInfo.value
            currentLayout.visibleItemsInfo.firstOrNull { it.index == pageIndex }?.let {
                Rect(0f, (currentLayout.viewportStartOffset - it.offset) / density,
                    content.viewportWidth.toFloat(), (currentLayout.viewportEndOffset - it.offset) / density)
            }
        } else null
        val sticky = stickyPlacements.value.filter {
            it.page.chapterIndex == page.chapterIndex && it.page.pageIndex == page.pageIndex
        }
        val highlights = reader.searchHighlight
            ?.takeIf { it.chapterIndex == page.chapterIndex }
            ?.rectsForPage(page.pageIndex)
            ?.let { rects ->
                val shift = reader.pageAt(PageTarget(page.chapterIndex, page.pageIndex))
                    ?.let { scrollGeometryShift(content, it) } ?: 0f
                rects.map { it.translate(Offset(0f, shift)) }
            }.orEmpty()
        val pageMarks = if (sticky.isEmpty()) highlights else highlights.filterNot { mark ->
            sticky.any { mark.overlaps(it.group.bounds) }
        }
        val suppressedPaint = sticky.fold(paint) { current, placement -> current.withoutStickyGroup(placement.group.id) }
        val viewportPaint = fixedViewport?.let(suppressedPaint::withFixedBackgroundViewport)
        if (viewportPaint != null) {
            layers.forget(content)
            drawPaperPage(content, 0f, Offset(originX, 0f), viewportPaint, pageMarks)
        } else if (sticky.isNotEmpty()) {
            layers.forget(content)
            drawPaperPage(content, 0f, Offset(originX, 0f), suppressedPaint, pageMarks)
        } else layers.draw(this, content, Offset(originX, 0f), paint, pageMarks)
    }
}

internal data class StickyPlacement(
    val page: ReaderScrollPage,
    val group: ReaderStickyGroup,
    val screenTop: Float,
)

internal fun stickyScreenTop(pageTop: Float, viewportTop: Float, chapterExtent: Float, group: ReaderStickyGroup): Float? {
    val elementTop = pageTop + group.bounds.top
    val elementBottom = pageTop + group.bounds.bottom
    val delta = minOf(
        (viewportTop + group.topInset - elementTop).coerceAtLeast(0f),
        (chapterExtent - elementBottom).coerceAtLeast(0f),
    )
    return if (delta > 0f) elementTop + delta - viewportTop else null
}

internal fun stickySourcePoint(
    placement: StickyPlacement,
    screenPoint: Offset,
    contentOrigin: Offset,
    density: Float,
): Offset? {
    if (density <= 0f) return null
    val bounds = placement.group.bounds
    val x = (screenPoint.x - contentOrigin.x) / density
    val screenY = (screenPoint.y - contentOrigin.y) / density
    if (!bounds.contains(Offset(x, screenY - placement.screenTop + bounds.top))) return null
    return Offset(x, screenY - placement.screenTop + bounds.top)
}

internal fun stickyPlacements(
    reader: ReaderSession,
    pages: List<ReaderScrollPage>,
    layout: LazyListLayoutInfo,
    density: Float,
): List<StickyPlacement> {
    if (density <= 0f) return emptyList()
    val pageTops = mutableMapOf<Int, MutableMap<Int, Float>>()
    val chapterBottoms = mutableMapOf<Int, Float>()
    for (page in pages) {
        val top = chapterBottoms[page.chapterIndex] ?: 0f
        pageTops.getOrPut(page.chapterIndex) { mutableMapOf() }[page.pageIndex] = top
        chapterBottoms[page.chapterIndex] = top + page.segment.extent
    }
    val viewportTop = mutableMapOf<Int, Float>()
    for (item in layout.visibleItemsInfo) {
        val page = pages.getOrNull(item.index) ?: continue
        if (page.chapterIndex in viewportTop) continue
        val pageTop = pageTops[page.chapterIndex]?.get(page.pageIndex) ?: 0f
        viewportTop[page.chapterIndex] = pageTop + (layout.viewportStartOffset - item.offset) / density
    }
    return buildList {
        val chapterExtents = mutableMapOf<Int, Float?>()
        for (page in pages) {
            if (page.chapterIndex !in chapterExtents) {
                // 增量排版时只在已发布切片内吸顶，避免把未排完的章节误当作没有吸顶内容。
                chapterExtents[page.chapterIndex] = reader.completeScrollChapterExtent(page.chapterIndex)
                    ?: chapterBottoms[page.chapterIndex]
            }
            val chapterExtent = chapterExtents[page.chapterIndex]?.takeIf { it.isFinite() && it > 0f } ?: continue
            val top = viewportTop[page.chapterIndex] ?: continue
            val pageTop = pageTops[page.chapterIndex]?.get(page.pageIndex) ?: continue
            for (group in page.segment.content.stickyGroups) {
                val screenTop = stickyScreenTop(pageTop, top, chapterExtent, group) ?: continue
                if (screenTop + group.bounds.height > 0f && screenTop < layout.viewportSize.height / density) {
                    add(StickyPlacement(page, group, screenTop))
                }
            }
        }
    }
}

private fun Modifier.scrollPaperTap(
    reader: ReaderSession,
    enabled: Boolean,
    onTap: State<(Offset) -> Unit>,
): Modifier = pointerInput(reader, enabled) {
    if (!enabled) return@pointerInput
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        // 子列表消费拖动后取消点击；不消费按下，保留原生滚动手势。
        val up = waitForUpOrCancellation() ?: return@awaitEachGesture
        onTap.value(up.position)
    }
}

private fun currentScrollViewport(
    window: ScrollPaperWindow,
    list: LazyListState,
    density: Float,
    navigationVersion: Int,
): ReaderScrollViewport? = window.viewportAt(list.firstVisibleItemIndex, list.layoutInfo.visibleItemsInfo,
    list.firstVisibleItemScrollOffset / density, navigationVersion)

/** 计算分页命中几何到紧凑切片实际绘制几何的纵向平移。 */
private fun scrollGeometryShift(segment: ReaderPage, original: ReaderPage): Float {
    val segmentLines = segment.lines + segment.tableLines
    val originalLines = original.lines + original.tableLines
    val lineShift = segmentLines.firstNotNullOfOrNull { line ->
        originalLines.firstOrNull { it.firstOffset == line.firstOffset && it.endOffset == line.endOffset }
            ?.let { line.rect.top - it.rect.top }
    }
    if (lineShift != null) return lineShift
    val imageShift = segment.images.firstNotNullOfOrNull { image ->
        original.images.firstOrNull { it.anchorOffset == image.anchorOffset }
            ?.let { image.rect.top - it.rect.top }
    }
    return imageShift ?: 0f
}

private fun cssToPx(value: Float, density: Float): Int = (value.coerceAtLeast(0f) * density).toInt()

private fun continuousCornerInfo(info: ReaderCornerInfo): ReaderCornerInfo = info.copy(
    topLeft = info.topLeft.takeUnless { it == ReaderCornerContent.ChapterPage } ?: ReaderCornerContent.Hidden,
    topRight = info.topRight.takeUnless { it == ReaderCornerContent.ChapterPage } ?: ReaderCornerContent.Hidden,
    bottomLeft = info.bottomLeft.takeUnless { it == ReaderCornerContent.ChapterPage } ?: ReaderCornerContent.Hidden,
    bottomRight = info.bottomRight.takeUnless { it == ReaderCornerContent.ChapterPage } ?: ReaderCornerContent.Progress,
)

/** 每个窗口只为已访问的切片生成键，列表和两个滚动观察者共享同一值。 */
internal class ScrollPaperWindow(val pages: List<ReaderScrollPage>) {
    private val keys = mutableMapOf<Int, String>()

    fun keyAt(index: Int): String = keys.getOrPut(index) { scrollPageKey(pages[index]) }

    fun matches(index: Int, key: Any): Boolean = index in pages.indices && keyAt(index) == key

    fun pageAt(index: Int, key: Any): ReaderScrollPage? = pages.getOrNull(index)?.takeIf { keyAt(index) == key }

    // 章节前插时旧帧的下标可能仍指向其他切片，等整段键匹配后才允许回收离屏层。
    fun visibleRange(visible: List<LazyListItemInfo>): IntRange? {
        val first = visible.firstOrNull()?.index ?: return null
        for (position in visible.indices) {
            val item = visible[position]
            if (item.index != first + position || !matches(item.index, item.key)) return null
        }
        return first..visible.last().index
    }

    fun viewportAt(index: Int, visible: List<LazyListItemInfo>, offset: Float, version: Int): ReaderScrollViewport? {
        // 键校验和章节定位必须读同一份窗口，避免新章节前插时按新下标解释旧视口。
        for (position in visible.indices) {
            val item = visible[position]
            if (item.index != index) continue
            val page = pageAt(index, item.key) ?: continue
            return ReaderScrollViewport(page.chapterIndex, page.pageIndex, offset, version)
        }
        return null
    }

    fun visibleBoundary(visible: List<LazyListItemInfo>, fromEnd: Boolean): Int {
        var position = if (fromEnd) visible.lastIndex else 0
        val step = if (fromEnd) -1 else 1
        while (position >= 0 && position < visible.size) {
            val item = visible[position]
            if (matches(item.index, item.key)) return item.index
            position += step
        }
        return -1
    }

    fun withinChapterStart(index: Int, available: Float): Boolean {
        var remaining = available
        val chapter = pages[index].chapterIndex
        for (position in index - 1 downTo 0) {
            val page = pages[position]
            if (page.chapterIndex != chapter) break
            remaining -= page.segment.extent
            if (remaining <= 0f) return false
        }
        return remaining > 0f
    }
}

private fun scrollPageKey(page: ReaderScrollPage): String {
    val content = page.segment.content
    return "${page.chapterIndex}:${page.pageIndex}:${content.firstOffset}:${content.endOffset}"
}

internal class ScrollFootnoteController(
    private val reader: ReaderSession,
    private val scope: kotlinx.coroutines.CoroutineScope,
) {
    var popup by mutableStateOf<ReaderFootnotePopup?>(null)
        private set
    private var sequence by mutableIntStateOf(0)
    private var job: kotlinx.coroutines.Job? = null

    fun open(
        page: ReaderScrollPage,
        content: ReaderPage,
        hit: dev.composeepub.demo.position.ReaderPageHit,
        centerTap: Boolean,
        onOpenMenu: () -> Unit,
    ) {
        // 滚动监听已暂存真实视口首行；点击点的 y 不能代替视口偏移。
        reader.flushScrollPosition()
        job?.cancel()
        val request = ++sequence
        val chapter = page.chapterIndex
        val version = reader.navigationVersion
        if (!reader.isFootnoteHit(hit, page.chapterIndex)) {
            val target = reader.documentTargetFromHit(hit, page.chapterIndex)
            if (target != null) {
                reader.navigate(dev.composeepub.demo.navigation.ReaderNavigationTarget.Document(target))
            }
            if (target == null && centerTap) onOpenMenu()
            return
        }
        job = scope.launch {
            val original = reader.pageAt(PageTarget(chapter, page.pageIndex)) ?: content
            if (!preparePopup(hit, original, chapter, version, request)) return@launch
            loadImages(popup!!)
        }
    }

    private suspend fun preparePopup(
        hit: dev.composeepub.demo.position.ReaderPageHit, page: ReaderPage, chapter: Int, version: Int, request: Int,
    ): Boolean {
        var pending: ReaderFootnoteFonts? = null
        var delivered = false
        try {
            val prepared = reader.prepareFootnoteFromHit(hit, page, chapter, version) { pending = it } ?: return false
            currentCoroutineContext().ensureActive()
            if (request != sequence || reader.navigationVersion != version || prepared.resolved.footnote == null) return false
            replacePopup(ReaderFootnotePopup(request, page, chapter, version, prepared.resolved, fonts = prepared.fonts))
            delivered = true
            return true
        } finally { if (!delivered) pending?.close() }
    }

    private fun replacePopup(next: ReaderFootnotePopup?) {
        val previous = popup
        popup = next
        if (previous?.images !== next?.images) previous?.images?.close()
        if (previous?.fonts !== next?.fonts) previous?.fonts?.close()
    }

    private suspend fun loadImages(request: ReaderFootnotePopup) {
        loadReaderFootnoteImages(reader, request) { images ->
            if (popup?.requestId != request.requestId || request.navigationVersion != reader.navigationVersion) false
            else { replacePopup(request.copy(images = images)); true }
        }
    }

    fun dismiss() {
        sequence++
        job?.cancel()
        job = null
        replacePopup(null)
    }
}
