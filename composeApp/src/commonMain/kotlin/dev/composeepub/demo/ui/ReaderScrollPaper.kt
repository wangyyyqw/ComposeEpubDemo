package dev.composeepub.demo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderPaintPalette
import dev.composeepub.demo.layout.prepareReaderPagePaint
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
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
) {
    ReaderDeviceControls(preferences.keepScreenOn, volumeKeyPaging = false) { }
    val density = LocalDensity.current
    val list = rememberLazyListState()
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
    val measurer = remember(reader) {
        androidx.compose.ui.text.TextMeasurer(
            reader.fontResolver,
            androidx.compose.ui.unit.Density(1f, 1f),
            androidx.compose.ui.unit.LayoutDirection.Ltr,
        )
    }
    val pages = reader.scrollPages
    val palette = preferences.readerPalette(isSystemInDarkTheme())
    val contentTop = geometry.contentOrigin.y / density.density
    val contentBottom = (
        paperSize.height / density.density - contentTop - geometry.viewport.height / density.density
    ).coerceAtLeast(0f)
    val footnotes = remember(reader, scope) { ScrollFootnoteController(reader, scope) }
    DisposableEffect(footnotes) { onDispose { footnotes.dismiss() } }
    DisposableEffect(reader) { onDispose { reader.flushScrollPosition() } }

    LaunchedEffect(reader, geometry.viewport, style, density.density) {
        if (geometry.viewport.width > 0 && geometry.viewport.height > 0) {
            reader.setViewport(geometry.viewport, measurer, style, density.density)
        }
    }
    LaunchedEffect(reader.navigationVersion) { footnotes.dismiss() }
    LaunchedEffect(reader, pages, reader.navigationVersion, restorePosition, density.density) {
        val restore = restorePosition?.takeIf { it.navigationVersion == reader.navigationVersion }
        if (restore == null) {
            restoreInFlight = null
            return@LaunchedEffect
        }
        val index = pages.indexOfFirst { it.chapterIndex == restore.chapterIndex && it.pageIndex == restore.pageIndex }
        if (index < 0) return@LaunchedEffect
        restoreInFlight = null
        if (list.firstVisibleItemIndex == index &&
            kotlin.math.abs(list.firstVisibleItemScrollOffset / density.density - restore.offset) < 1f
        ) return@LaunchedEffect
        restoreInFlight = restore
        list.scrollToItem(index, cssToPx(restore.offset, density.density))
    }
    LaunchedEffect(reader, pages, density.density) {
        snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collectLatest { (index, offsetPx) ->
                val restore = restoreInFlight
                if (restore != null) {
                    val restoreIndex = pages.indexOfFirst {
                        it.chapterIndex == restore.chapterIndex && it.pageIndex == restore.pageIndex
                    }
                    if (index == restoreIndex && kotlin.math.abs(offsetPx / density.density - restore.offset) < 1f) {
                        restoreInFlight = null
                    }
                    return@collectLatest
                }
                val page = pages.getOrNull(index) ?: return@collectLatest
                footnotes.dismiss()
                val offset = offsetPx / density.density
                val version = reader.navigationVersion
                reader.stageScrollPosition(page.chapterIndex, page.pageIndex, offset, version)
                delay(300)
                if (reader.navigationVersion == version) reader.flushScrollPosition()
            }
    }
    LaunchedEffect(reader, list, pages) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.mapNotNull { pages.getOrNull(it.index)?.chapterIndex }.distinct() }
            .collectLatest { chapters -> chapters.forEach(reader::prepareScrollChapter) }
    }

    Box(
        modifier.fillMaxSize().background(palette.background).onSizeChanged { paperSize = it },
    ) {
        ScrollPaperList(
            reader = reader,
            pages = pages,
            list = list,
            palette = palette,
            density = density.density,
            fullScreenTapNext = preferences.fullScreenTapNext,
            tapZones = preferences.tapZones,
            interaction = interaction,
            footnotes = footnotes,
            rootSize = paperSize,
            modifier = Modifier.fillMaxSize()
                .padding(start = preferences.margins.left.dp, end = preferences.margins.right.dp,
                    top = contentTop.dp, bottom = contentBottom.dp)
                .semantics {
                    paneTitle = reader.title
                    customActions = if (interaction.enabled) listOf(
                        CustomAccessibilityAction("打开阅读菜单") { interaction.onOpenMenu(); true },
                    ) else emptyList()
                },
        )
        ReaderCornerOverlay(
            reader = reader,
            cornerInfo = continuousCornerInfo(preferences.cornerInfo),
            palette = palette,
            margins = preferences.margins,
            showDeviceStatus = preferences.showDeviceStatus,
        )
        if (reader.currentPage == null && pages.isEmpty()) {
            Text("正在排版…", Modifier.align(Alignment.Center).padding(16.dp))
        }
        footnotes.popup?.let { popup ->
            popup.resolved.footnote?.let { ReaderFootnoteDialog(it, popup.images, footnotes::dismiss) }
        }
    }
}

@Composable
private fun ScrollPaperList(
    reader: ReaderSession,
    pages: List<ReaderScrollPage>,
    list: LazyListState,
    palette: ReaderPaintPalette,
    density: Float,
    fullScreenTapNext: Boolean,
    tapZones: ReaderTapZones?,
    interaction: ReaderPaperInteraction,
    footnotes: ScrollFootnoteController,
    rootSize: IntSize,
    modifier: Modifier,
) {
    LazyColumn(modifier, state = list) {
        items(pages, key = ::scrollPageKey) { page ->
            val content = page.segment.content
            val extent = page.segment.extent.takeIf { it.isFinite() && it > 0f } ?: content.viewportHeight.toFloat()
            ScrollPaperSegment(
                reader = reader,
                page = page,
                content = content,
                extent = extent,
                palette = palette,
                density = density,
                fullScreenTapNext = fullScreenTapNext,
                tapZones = tapZones,
                interaction = interaction,
                footnotes = footnotes,
                rootSize = rootSize,
            )
        }
    }
}

@Composable
private fun ScrollPaperSegment(
    reader: ReaderSession,
    page: ReaderScrollPage,
    content: ReaderPage,
    extent: Float,
    palette: ReaderPaintPalette,
    density: Float,
    fullScreenTapNext: Boolean,
    tapZones: ReaderTapZones?,
    interaction: ReaderPaperInteraction,
    footnotes: ScrollFootnoteController,
    rootSize: IntSize,
) {
    remember(reader, content) { reader.retainPresentedPages(listOf(content)) }
    val paint = remember(content, palette, reader.fontResolver) { prepareReaderPagePaint(content, palette) }
    val lines = content.lines
    var itemOrigin by remember { mutableStateOf(Offset.Zero) }
    Canvas(
        Modifier.fillMaxWidth().height(extent.dp)
            .onGloballyPositioned { coordinates ->
                itemOrigin = coordinates.positionInRoot()
            }
            .scrollPaperTap(
                reader, page, content, density, itemOrigin, rootSize, fullScreenTapNext, tapZones, interaction, footnotes,
            )
            .semantics {
                if (lines.isNotEmpty()) text = AnnotatedString(lines.joinToString("\n") { line ->
                    line.textLayout.layoutInput.text.text.substring(line.layoutStart, line.layoutEnd)
                })
            },
    ) {
        val shift = reader.pageAt(PageTarget(page.chapterIndex, page.pageIndex))
            ?.let { scrollGeometryShift(content, it) } ?: 0f
        val highlights = reader.searchHighlight
            ?.takeIf { it.chapterIndex == page.chapterIndex }
            ?.rectsForPage(page.pageIndex)
            .orEmpty()
            .map { it.translate(Offset(0f, shift)) }
        drawPaperPage(content, 0f, Offset.Zero, paint, highlights)
    }
}

@Composable
private fun Modifier.scrollPaperTap(
    reader: ReaderSession,
    page: ReaderScrollPage,
    content: ReaderPage,
    density: Float,
    itemOrigin: Offset,
    rootSize: IntSize,
    fullScreenTapNext: Boolean,
    tapZones: ReaderTapZones?,
    interaction: ReaderPaperInteraction,
    footnotes: ScrollFootnoteController,
): Modifier {
    val currentPage by rememberUpdatedState(page)
    val currentContent by rememberUpdatedState(content)
    val currentDensity by rememberUpdatedState(density)
    val currentOrigin by rememberUpdatedState(itemOrigin)
    val currentRootSize by rememberUpdatedState(rootSize)
    val currentInteraction by rememberUpdatedState(interaction)
    return pointerInput(reader, footnotes, page.chapterIndex, page.pageIndex,
        interaction.enabled, fullScreenTapNext, tapZones) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            // 父列表接管滚动后取消点击；不消费按下，保留原生滚动手势。
            val up = waitForUpOrCancellation() ?: return@awaitEachGesture
            val activePage = currentPage
            val activeInteraction = currentInteraction
            if (!activeInteraction.enabled) return@awaitEachGesture
            val rootPoint = currentOrigin + up.position
            val root = currentRootSize
            val xFraction = if (root.width > 0) rootPoint.x / root.width else .5f
            val yFraction = if (root.height > 0) rootPoint.y / root.height else .5f
            val point = Offset(up.position.x / currentDensity, up.position.y / currentDensity)
            val hit = reader.hitTestScrollPage(activePage.chapterIndex, activePage.pageIndex, point)
            val action = tapZones?.actionAt(xFraction, yFraction)
                ?: when (readerTapRegion(xFraction, yFraction, fullScreenTapNext)) {
                    ReaderTapRegion.Previous -> ReaderTapAction.PreviousPage
                    ReaderTapRegion.Next -> ReaderTapAction.NextPage
                    ReaderTapRegion.Menu -> ReaderTapAction.Menu
                }
            if (hit != null) {
                footnotes.open(activePage, currentContent, hit,
                    action == ReaderTapAction.Menu, activeInteraction.onOpenMenu)
            } else if (action == ReaderTapAction.Menu) {
                footnotes.dismiss()
                activeInteraction.onOpenMenu()
            }
        }
    }
}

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

private fun scrollPageKey(page: ReaderScrollPage): String {
    val content = page.segment.content
    return "${page.chapterIndex}:${page.pageIndex}:${content.firstOffset}:${content.endOffset}"
}

private class ScrollFootnoteController(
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
            val resolved = reader.resolveFootnoteFromHit(hit, original, chapter, version) ?: return@launch
            if (request != sequence || reader.navigationVersion != version || resolved.footnote == null) return@launch
            popup?.images?.close()
            popup = ReaderFootnotePopup(request, original, chapter, version, resolved)
            loadImages(popup!!)
        }
    }

    private suspend fun loadImages(request: ReaderFootnotePopup) {
        val footnote = request.resolved.footnote ?: return
        val owner = reader.footnoteImageLease()
        var delivered = false
        try {
            val images = reader.loadFootnoteImages(footnote, request.page, request.chapterIndex, request.navigationVersion, owner)
            if (popup?.requestId != request.requestId || request.navigationVersion != reader.navigationVersion) return
            popup = request.copy(images = ReaderFootnoteImages(images, owner))
            delivered = true
        } finally {
            if (!delivered) owner?.close()
        }
    }

    fun dismiss() {
        sequence++
        job?.cancel()
        job = null
        popup?.images?.close()
        popup = null
    }
}

