package dev.composeepub.demo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.engine.galleryItems
import dev.composeepub.demo.layout.ReaderSourceMarkerKind
import dev.composeepub.demo.layout.ReaderPagePaint
import dev.composeepub.demo.layout.ReaderPaintPalette
import dev.composeepub.demo.layout.prepareReaderPagePaint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext

internal data class ReaderPaperGeometry(val viewport: IntSize, val contentOrigin: Offset)

/** 输入已扣除稳定安全区；页眉、页脚和设备状态只在这里预留一次高度。 */
internal fun readerPaperGeometry(
    size: IntSize,
    density: Float,
    margins: ReaderContentMargins,
    cornerInfo: ReaderCornerInfo = ReaderCornerInfo(),
    showDeviceStatus: Boolean = false,
): ReaderPaperGeometry {
    val headerSpace = if (cornerInfo.hasHeader) ReaderHeaderHeightCssPx + ReaderHeaderGapCssPx else 0f
    val footerSpace = if (cornerInfo.hasFooter || showDeviceStatus) ReaderFooterHeightCssPx + ReaderFooterGapCssPx else 0f
    return ReaderPaperGeometry(
        IntSize(
            (size.width / density - margins.left - margins.right).toInt().coerceAtLeast(0),
            (size.height / density - margins.top - margins.bottom - headerSpace - footerSpace)
                .toInt().coerceAtLeast(0),
        ),
        Offset(margins.left * density, (margins.top + headerSpace) * density),
    )
}

private const val ReaderHeaderHeightCssPx = 20f
private const val ReaderHeaderGapCssPx = 2f
private const val ReaderFooterHeightCssPx = 20f
private const val ReaderFooterGapCssPx = 4f

internal data class ReaderPaperInteraction(val onOpenMenu: () -> Unit, val enabled: Boolean)

@Composable
internal fun ReaderPaper(
    reader: ReaderSession,
    turn: PageTurn,
    modifier: Modifier,
    preferences: ReaderPreferences,
    interaction: ReaderPaperInteraction,
    contentInsets: WindowInsets = WindowInsets(0, 0, 0, 0),
    measurer: TextMeasurer? = null,
    observeLayers: ((PaperLayers) -> Unit)? = null,
) {
    DisposableEffect(turn) { onDispose(turn::reset) }
    ReaderDeviceControls(preferences.keepScreenOn, preferences.volumeKeyPaging) { direction ->
        turn.navigate(direction)
    }
    val density = LocalDensity.current
    // 安全区内实测分页尺寸，画布和翻页手势始终共用完整窗口坐标。
    val measuredSize = remember { mutableStateOf<IntSize?>(null) }
    val safeSize = measuredSize.value ?: IntSize.Zero
    val safeOrigin = Offset(
        contentInsets.getLeft(density, LocalLayoutDirection.current).toFloat(),
        contentInsets.getTop(density).toFloat(),
    )
    val windowEndInsets = Offset(
        contentInsets.getRight(density, LocalLayoutDirection.current).toFloat(), contentInsets.getBottom(density).toFloat(),
    )
    val activeMeasurer = measurer ?: remember(reader) {
        TextMeasurer(reader.fontResolver, Density(1f, 1f), LayoutDirection.Ltr)
    }
    val geometry = rememberPaperGeometry(reader, turn, measuredSize, preferences, safeOrigin, windowEndInsets, activeMeasurer)
    val scope = rememberCoroutineScope()
    val menuCallback = rememberUpdatedState(interaction.onOpenMenu)
    val footnotes = remember(reader, turn, scope) { ReaderFootnoteController(reader, turn, scope) }
    val galleries = remember(reader.currentPage) { ReaderGallerySelection() }
    val tapHandler = rememberUpdatedState<(Offset) -> Unit> { position ->
        footnotes.tap(position - safeOrigin, safeSize, geometry.contentOrigin, density.density, preferences.fullScreenTapNext,
            preferences.tapZones,
            interaction.enabled, menuCallback.value, reader.currentPage?.let(galleries::displayed))
    }
    LaunchedEffect(reader.currentPage, reader.currentChapterIndex, reader.navigationVersion, interaction.enabled) {
        footnotes.dismiss()
    }
    val paperModifier = modifier
        .readerInteraction(reader, turn, interaction.enabled, preferences.fullScreenTapNext, preferences.tapZones,
            tapHandler) { menuCallback.value() }
    val palette = preferences.readerPalette(isSystemInDarkTheme())
    Box(paperModifier.fillMaxSize().background(palette.background)) {
        val origin = geometry.contentOrigin + safeOrigin
        ReaderPageCanvas(reader, turn, origin, palette, Rect(safeOrigin, safeSize.toSize()), galleries, observeLayers)
        val stationary by remember(turn) { derivedStateOf { turn.offset == 0f } }
        if (interaction.enabled && stationary) reader.currentPage?.let { galleries.Controls(it, origin) }
        Box(Modifier.fillMaxSize().windowInsetsPadding(contentInsets).onSizeChanged { measuredSize.value = it }) {
            PaperOverlays(reader, turn, preferences, palette)
        }
        PagedFootnoteDialog(reader, footnotes, interaction.enabled)
    }
}

/** 弹窗和图片进度在独立作用域读取，避免重组整张阅读纸面。 */
@Composable
private fun PagedFootnoteDialog(reader: ReaderSession, footnotes: ReaderFootnoteController, enabled: Boolean) {
    val popup = footnotes.visiblePopup(enabled) ?: return
    val footnote = popup.resolved.footnote ?: return
    if (footnote.imagePaths.isNotEmpty()) {
        LaunchedEffect(popup.requestId) { footnotes.loadPopupImages() }
    }
    ReaderFootnoteDialog(footnote, popup.images, footnotes::dismiss, popup.fonts, reader.fontResolver)
}

@Composable
private fun rememberPaperGeometry(
    reader: ReaderSession,
    turn: PageTurn,
    measuredSize: State<IntSize?>,
    preferences: ReaderPreferences,
    safeOrigin: Offset,
    windowEndInsets: Offset,
    measurer: TextMeasurer,
): ReaderPaperGeometry {
    val density = LocalDensity.current.density
    val layoutForSize = remember(preferences.margins, preferences.cornerInfo, preferences.showDeviceStatus, density) {
        { size: IntSize -> readerPaperGeometry(size, density, preferences.margins, preferences.cornerInfo, preferences.showDeviceStatus) }
    }
    val readerStyle = remember(preferences.fontSizePx, preferences.lineHeightMultiplier, preferences.paragraphSpacingPx) {
        preferences.readerStyle()
    }
    val dark = !preferences.inkMode && preferences.appearance.resolve(isSystemInDarkTheme()).isDark
    val measurement by rememberUpdatedState { size: IntSize ->
        val layout = layoutForSize(size)
        val window = Rect(-safeOrigin, Offset(size.width.toFloat(), size.height.toFloat()) + windowEndInsets)
            .translate(-layout.contentOrigin)
        // 纸面原点还包含正文边距和页眉，整页卡片只需避开设备安全区。
        Triple(layout.viewport, Rect(window.topLeft / density, window.bottomRight / density), safeOrigin.y / density)
    }
    LaunchedEffect(reader, turn, measuredSize, readerStyle, density, dark, measurer) {
        // 布局回调一旦给出尺寸即可排版。实际零尺寸仍通知会话暂停，首次尚未测量时保留已有分页。
        snapshotFlow { measuredSize.value?.let(measurement) }.filterNotNull().collect { (viewport, paper, safeTop) ->
            turn.reset()
            reader.setEpubContentSize(viewport, measurer, readerStyle, density, paper, dark, safeTop)
        }
    }
    return layoutForSize(measuredSize.value ?: IntSize.Zero)
}

@Composable
private fun BoxScope.PaperOverlays(
    reader: ReaderSession,
    turn: PageTurn,
    preferences: ReaderPreferences,
    palette: ReaderPaintPalette,
) {
    if (palette.inkMode) {
        MaterialTheme(colorScheme = lightColorScheme(
            background = Color.White, surface = Color.White,
            onBackground = Color.Black, onSurface = Color.Black, onSurfaceVariant = Color.Black,
        )) { ReaderStatus(reader, turn) }
    } else ReaderStatus(reader, turn)
    ReaderCornerOverlay(reader, preferences.cornerInfo, palette, preferences.margins, preferences.showDeviceStatus)
}

@Composable
internal fun BoxScope.ReaderCornerOverlay(
    reader: ReaderSession,
    cornerInfo: ReaderCornerInfo,
    palette: ReaderPaintPalette,
    margins: ReaderContentMargins,
    showDeviceStatus: Boolean,
) {
    if (reader.currentPage?.fullPageArtwork == true) return
    if (cornerInfo.hasHeader && reader.currentPageIndex != 0) {
        ReaderCornerRow(
            reader.paperCornerValue(cornerInfo.topLeft),
            reader.paperCornerValue(cornerInfo.topRight),
            palette,
            Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .padding(start = margins.left.dp, end = margins.right.dp)
                .padding(top = margins.top.dp).height(ReaderHeaderHeightCssPx.dp),
        )
    }
    if (cornerInfo.hasFooter || showDeviceStatus) {
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .padding(start = margins.left.dp, end = margins.right.dp)
                .padding(bottom = margins.bottom.dp).height(ReaderFooterHeightCssPx.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (showDeviceStatus) ReaderDeviceStatusLine(
                rememberReaderDeviceStatus(),
                if (palette.inkMode) palette.text else palette.text.copy(alpha = .66f),
            )
            ReaderCornerRow(reader.paperCornerValue(cornerInfo.bottomLeft), reader.paperCornerValue(cornerInfo.bottomRight),
                palette, Modifier.weight(1f).padding(start = if (showDeviceStatus) 8.dp else 0.dp))
        }
    }
}

@Composable
private fun ReaderCornerRow(
    left: String?,
    right: String?,
    palette: ReaderPaintPalette,
    modifier: Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (left == null) Spacer(Modifier.weight(1f)) else ReaderCornerText(left, Modifier.weight(1f), palette)
        if (right != null) ReaderCornerText(right, Modifier.padding(start = 8.dp), palette, TextAlign.End)
    }
}

@Composable
private fun ReaderCornerText(value: String, modifier: Modifier, palette: ReaderPaintPalette, align: TextAlign = TextAlign.Start) {
    Text(
        value,
        modifier,
        color = if (palette.inkMode) palette.text else palette.text.copy(alpha = 0.66f),
        style = MaterialTheme.typography.labelSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = align,
    )
}

private fun Modifier.readerInteraction(reader: ReaderSession, turn: PageTurn, enabled: Boolean,
    fullScreenTapNext: Boolean, tapZones: ReaderTapZones?,
    onTap: androidx.compose.runtime.State<(Offset) -> Unit>, onOpenMenu: () -> Unit) =
    readerGestures(turn, enabled, fullScreenTapNext, tapZones, onTap).semantics(mergeDescendants = true) {
        paneTitle = reader.title
        customActions = buildList {
            if (enabled) {
                add(CustomAccessibilityAction("打开阅读菜单") { onOpenMenu(); true })
                if (reader.adjacent(-1) != null) add(CustomAccessibilityAction("上一页") { turn.navigate(-1) })
                if (reader.adjacent(1) != null) add(CustomAccessibilityAction("下一页") { turn.navigate(1) })
            }
        }
    }

/** 仅在当前阅读窗口内保留已着色的文字布局。图片仍由每个实际显示的纸面单独持有租约。 */
internal class PaperPaintCache(
    private val palette: ReaderPaintPalette,
    private val safeBounds: Rect? = null,
    private val capacity: Int = 6,
) {
    private val recent = linkedMapOf<ReaderPage, ReaderPagePaint>()

    fun retain(current: ReaderPage, previous: ReaderPage?, next: ReaderPage?, spare: ReaderPage?) {
        recent.keys.removeAll { it !== current && it !== previous && it !== next && it !== spare }
    }

    fun paint(page: ReaderPage): ReaderPagePaint {
        val prepared = recent.remove(page) ?: prepareReaderPagePaint(page, palette, safeBounds)
        return store(page, prepared)
    }

    // 缓存只在组合线程读写。后台仅处理不可变文字，期间若已展示该页则保留前台结果。
    suspend fun prefetch(page: ReaderPage) {
        if (page in recent) return
        val prepared = withContext(Dispatchers.Default) { prepareReaderPagePaint(page, palette, safeBounds) }
        if (page !in recent) store(page, prepared)
    }

    private fun store(page: ReaderPage, prepared: ReaderPagePaint): ReaderPagePaint {
        val limit = capacity.coerceAtLeast(1)
        while (recent.size >= limit) recent.remove(recent.keys.first())
        recent[page] = prepared
        return prepared
    }
}

/** 仅保留当前窗口最近绘制的正文纸面指令；搜索标记独立绘制，不使正文层失效。 */
internal class PaperLayers(
    private val graphics: GraphicsContext,
    private val reader: ReaderSession,
    val paints: PaperPaintCache,
    private val capacity: Int = 6,
) {
    internal data class Stats(
        val retained: Int,
        val hits: Long,
        val misses: Long,
        val invalidations: Long,
        val evictions: Long,
        val releases: Long,
    )

    private class Entry(
        val layer: GraphicsLayer, val size: Size, val origin: Offset, val images: ReaderImageOwnership.Lease?,
    )

    private val recent = linkedMapOf<ReaderPage, Entry>()
    private var hits = 0L
    private var misses = 0L
    private var invalidations = 0L
    private var evictions = 0L
    private var releases = 0L

    fun draw(
        scope: DrawScope, page: ReaderPage, origin: Offset, paint: ReaderPagePaint, marks: List<Rect>,
    ) {
        val cached = recent.remove(page)
        val entry = if (cached != null && cached.size == scope.size && cached.origin == origin) {
            hits++
            cached
        } else {
            misses++
            if (cached != null) invalidations++
            cached?.let(::release)
            while (recent.size >= capacity.coerceAtLeast(1)) {
                evictions++
                forget(recent.keys.first())
            }
            val layer = graphics.createGraphicsLayer()
            // 录制时复制密度值，避免图层再次引用外层绘制上下文。搜索标记不进入正文录制。
            val density = Density(scope.density, scope.fontScale)
            layer.record(density, scope.layoutDirection, IntSize(scope.size.width.toInt(), scope.size.height.toInt())) {
                drawPaperPage(page, 0f, origin, paint)
            }
            Entry(layer, scope.size, origin, reader.retainPresentedPages(listOf(page)))
        }
        recent[page] = entry
        scope.drawLayer(entry.layer)
        if (marks.isNotEmpty()) scope.drawPaperHighlights(page, 0f, origin, marks)
    }

    private fun release(entry: Entry) {
        graphics.releaseGraphicsLayer(entry.layer)
        entry.images?.close()
        releases++
    }

    fun retainWindow(current: ReaderPage, previous: ReaderPage?, next: ReaderPage?, spare: ReaderPage?, layerSide: Int) {
        // 备用图层重新入窗时也复用文字配色。两层模式仍保留反方向预着色。
        paints.retain(current, previous, next, spare)
        val left = previous.takeIf { layerSide <= 0 }
        val right = next.takeIf { layerSide >= 0 }
        recent.keys.filter { it !== current && it !== left && it !== right && it !== spare }.forEach(::forget)
    }

    /** 仅返回已有录制图层的同章第二邻页，组合调用与窗口淘汰共用这份选择。 */
    fun spareWindowPage(previous: ReaderPage?, next: ReaderPage?): ReaderPage? {
        if (capacity != 3 || recent.size != 3 || (previous == null) == (next == null)) return null
        val index = reader.currentPageIndex ?: return null
        val target = index + if (previous == null) 2 else -2
        if (target < 0) return null
        val page = reader.pageAt(PageTarget(reader.currentChapterIndex, target)) ?: return null
        return page.takeIf(recent::containsKey)
    }

    fun touch(page: ReaderPage) {
        val entry = recent.remove(page) ?: return
        recent[page] = entry
    }

    /** 滚动窗口改变后按 LRU 归还离屏层，绝不释放本次快照中的可见纸面。 */
    fun evictOffscreenForBudget(visible: Set<ReaderPage>) {
        while (reader.scrollLayerOverBudget()) {
            val victim = recent.keys.firstOrNull { it !in visible } ?: return
            evictions++
            forget(victim)
        }
    }

    fun forget(page: ReaderPage) {
        recent.remove(page)?.let(::release)
    }

    fun close() {
        recent.values.forEach(::release)
        recent.clear()
    }

    internal val stats: Stats get() = Stats(recent.size, hits, misses, invalidations, evictions, releases)
}

@Composable
internal fun rememberPaperLayers(reader: ReaderSession, paints: PaperPaintCache, capacity: Int = 6): PaperLayers {
    val graphics = LocalGraphicsContext.current
    val layers = remember(reader, paints, graphics, LocalDensity.current, LocalLayoutDirection.current, capacity) {
        PaperLayers(graphics, reader, paints, capacity)
    }
    DisposableEffect(layers) { onDispose(layers::close) }
    return layers
}

@Composable
private fun ReaderPageCanvas(
    reader: ReaderSession, turn: PageTurn, inset: Offset, palette: ReaderPaintPalette, safeBounds: Rect,
    galleries: ReaderGallerySelection, observeLayers: ((PaperLayers) -> Unit)?,
) {
    val current = reader.currentPage?.let(galleries::displayed) ?: return
    val nextTarget = reader.adjacent(1)
    val previousTarget = reader.adjacent(-1)
    val next = nextTarget?.let(reader::pageAt)
    val previous = previousTarget?.let(reader::pageAt)
    val paints = remember(reader, reader.navigationVersion, palette, safeBounds) {
        PaperPaintCache(palette, safeBounds)
    }
    val description = remember(current) { current.paperDescription() }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().semantics {
        if (description.isNotEmpty()) text = description
    }) {
        val capacity = reader.pagedLayerCapacity(IntSize(constraints.maxWidth, constraints.maxHeight))
        val layers = rememberPaperLayers(reader, paints, capacity)
        val spare = layers.spareWindowPage(previous, next)
        val currentPageState = rememberUpdatedState(current)
        if (observeLayers != null) SideEffect { observeLayers(layers) }
        val layerSide = when {
            capacity == 3 -> 0
            next == null -> -1
            previous == null -> 1
            else -> turn.layerDirection
        }
        SideEffect {
            // 以纸面身份归还离窗图层，换位的纸面沿用已录制的图层。
            layers.retainWindow(current, previous, next, spare, layerSide)
        }
        // 同一页从邻页成为当前页时，保留绘制指令、配色结果及图片租约。动画帧只移动图层。
        for (side in 2 downTo -2) {
            val page = when (side) {
                2 -> spare.takeIf { previous == null }
                1 -> next
                -1 -> previous
                -2 -> spare.takeIf { next == null }
                else -> current
            } ?: continue
            // 预算紧张时仅预着色反方向纸面。
            if (capacity == 2 && side != 0 && side != layerSide) {
                LaunchedEffect(paints, page) { paints.prefetch(page) }
                continue
            }
            key(page) {
                val paint = remember(paints) { paints.paint(page) }
                remember(reader) { reader.retainPresentedPages(listOf(page)) }
                // 热页换位只改平移。高亮随实际展示页变化，备用页沿用已有绘制指令并停在裁剪区外。
                val parked = side == 2 || side == -2
                val marks = remember(reader) {
                    derivedStateOf { if (page === currentPageState.value) reader.searchHighlightRects else emptyList() }
                }
                val draw: DrawScope.() -> Unit = remember(layers, paint, inset) {
                    { layers.draw(this, page, inset, paint, marks.value) }
                }
                Canvas(Modifier.fillMaxSize().graphicsLayer {
                    // 首尾备用页保持在裁剪区外，不订阅动画位移。
                    val shift = if (parked) side.toFloat() else coverShift(side, turn.offset, nextTarget != null)
                    translationX = shift * size.width * turn.horizontalSign
                    clip = true
                }, onDraw = draw)
            }
        }
        CoverShadow(turn, previousTarget != null, nextTarget != null, previous == null, palette.background)
    }
}

/** 前翻时当前页向左移出，后翻时上一页从左侧盖入。真实书首和书尾保持不动。 */
private fun coverShift(side: Int, offset: Float, hasNext: Boolean): Float = when (side) {
    -1 -> offset.coerceAtLeast(0f) - 1f
    0 -> if (hasNext) offset.coerceAtMost(0f) else 0f
    else -> if (offset < 0f) 0f else 1f
}

@Composable
private fun CoverShadow(turn: PageTurn, hasPrevious: Boolean, hasNext: Boolean, coldPrevious: Boolean, paper: Color) {
    val brush = remember { Brush.horizontalGradient(listOf(Color(0x30000000), Color.Transparent)) }
    Canvas(Modifier.fillMaxSize().graphicsLayer { scaleX = turn.horizontalSign }) {
        val offset = turn.offset
        val edge = when {
            offset < 0f && hasNext -> (1f + offset) * size.width
            offset > 0f && hasPrevious -> offset * size.width
            else -> return@Canvas
        }
        // 上一章末页仍在排版时仅露出纸边，不能拿未完成章节的最后一张充当末页。
        if (offset > 0f && coldPrevious) drawRect(paper, size = Size(edge, size.height))
        translate(left = edge) { drawRect(brush, size = Size(24.dp.toPx(), size.height)) }
    }
}

@Composable
private fun BoxScope.ReaderStatus(reader: ReaderSession, turn: PageTurn) {
    val targetNotice by remember(reader, turn) {
        derivedStateOf {
            when {
                turn.error -> "无法读取相邻章节。"
                turn.waiting -> "正在载入目标页…"
                else -> null
            }
        }
    }
    when {
        reader.currentChapterFailed -> ReaderNotice("无法读取这一章。", Modifier.align(Alignment.Center).padding(16.dp))
        reader.currentPage == null -> ReaderNotice("正在排版…", Modifier.align(Alignment.Center).padding(16.dp))
        else -> targetNotice?.let { message ->
            var visible by remember(message, reader.navigationVersion) { mutableStateOf(turn.error) }
            if (!visible) LaunchedEffect(message, reader.navigationVersion) {
                delay(250)
                visible = true
            }
            if (visible) TargetNotice(message, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun TargetNotice(message: String, modifier: Modifier) {
    ReaderNotice(message, modifier.padding(8.dp).background(MaterialTheme.colorScheme.surface).padding(horizontal = 12.dp, vertical = 6.dp))
}

private fun Modifier.readerGestures(turn: PageTurn, enabled: Boolean, fullScreenTapNext: Boolean,
    tapZones: ReaderTapZones?, onTap: androidx.compose.runtime.State<(Offset) -> Unit>): Modifier =
    if (!enabled) consumeReaderTouches() else this
    .pointerInput(turn) {
        val tracker = VelocityTracker()
        detectDragGestures(
            orientationLock = Orientation.Horizontal,
            onDragStart = { down, _, _ ->
                tracker.resetTracking()
                tracker.addPointerInputChange(down)
                turn.startDrag()
            },
            onDragEnd = { up ->
                tracker.addPointerInputChange(up)
                val speed = if (up.type == PointerType.Touch) tracker.calculateVelocity().x / size.width else 0f
                turn.releaseDrag(true, speed * turn.horizontalSign)
            },
            onDragCancel = { turn.endDrag(commit = false) },
            onDrag = { change, amount ->
                tracker.addPointerInputChange(change)
                turn.dragBy(amount.x / size.width * turn.horizontalSign)
            },
        )
    }
    .pointerInput(turn, fullScreenTapNext, tapZones, onTap) {
        detectTapGestures { position ->
            onTap.value(position)
        }
    }

internal enum class ReaderTapRegion { Previous, Menu, Next }

internal fun readerTapRegion(fraction: Float): ReaderTapRegion = when {
    fraction < 0.24f -> ReaderTapRegion.Previous
    fraction > 0.76f -> ReaderTapRegion.Next
    else -> ReaderTapRegion.Menu
}

/** 全屏下一页模式仍保留冻结交互中的正中央菜单热区，其余九宫格区域向前翻页。 */
internal fun readerTapRegion(xFraction: Float, yFraction: Float, fullScreenNext: Boolean): ReaderTapRegion {
    if (!fullScreenNext) return readerTapRegion(xFraction)
    val column = (xFraction * 3).toInt().coerceIn(0, 2)
    val row = (yFraction * 3).toInt().coerceIn(0, 2)
    return if (column == 1 && row == 1) ReaderTapRegion.Menu else ReaderTapRegion.Next
}

/** 浮层等待期间仍消费完整手势，避免触摸落到下面的正文翻页区。 */
fun Modifier.consumeReaderTouches(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        do {
            val event = awaitPointerEvent()
            event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}

/** 纸面和重排共用同一阅读设置，不将段距混入视口边距。 */
internal fun ReaderPreferences.readerStyle(): CssReaderStyle = CssReaderStyle(
    fontSize = fontSizePx,
    lineHeightMultiplier = lineHeightMultiplier,
    paragraphSpacing = paragraphSpacingPx,
)

/** 正文层之外的搜索标记层；平移、密度和裁剪与 drawPaperPage 保持一致。 */
internal fun DrawScope.drawPaperHighlights(page: ReaderPage, shift: Float, inset: Offset, highlights: List<Rect>) {
    if (highlights.isEmpty()) return
    translate(shift) {
        translate(inset.x, inset.y) {
            scale(density, pivot = Offset.Zero) {
                clipRect(right = page.viewportWidth.toFloat(), bottom = page.viewportHeight.toFloat()) {
                    for (rect in highlights) drawRect(Color(0xFFFFC107).copy(alpha = 0.35f), rect.topLeft, rect.size)
                }
            }
        }
    }
}

/** 读屏沿用显示文字，带正文的行内盒用原文替换排版占位符。 */
internal fun ReaderPage.paperDescription(): AnnotatedString = AnnotatedString(buildString {
    for (gallery in galleryItems()) {
        val caption = gallery.frames[gallery.selectedFrameIndex].sourceText.trim()
        if (caption.isNotEmpty()) appendLine(caption)
    }
    for ((index, line) in lines.withIndex()) {
        if (index > 0) append('\n')
        val display = line.textLayout.layoutInput.text.text
        var start = line.layoutStart
        for (marker in line.sourceMarkers) {
            if (marker.kind != ReaderSourceMarkerKind.InlineBox || marker.layoutOffset !in start until line.layoutEnd ||
                marker.firstOffset < firstOffset || marker.endOffset > endOffset || marker.endOffset <= marker.firstOffset) continue
            append(display, start, marker.layoutOffset)
            append(sourceText, marker.firstOffset - firstOffset, marker.endOffset - firstOffset)
            start = marker.layoutOffset + 1
        }
        append(display, start, line.layoutEnd)
    }
})
