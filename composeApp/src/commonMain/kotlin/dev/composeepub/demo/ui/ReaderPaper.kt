package dev.composeepub.demo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.layout.ReaderPagePaint
import dev.composeepub.demo.layout.ReaderPaintPalette
import dev.composeepub.demo.layout.prepareReaderPagePaint
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.drawAuthorPageBackground
import dev.composeepub.demo.layout.drawReaderPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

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
) {
    ReaderDeviceControls(preferences.keepScreenOn, preferences.volumeKeyPaging) { direction ->
        turn.navigate(direction)
    }
    val measurer = remember(reader) { TextMeasurer(reader.fontResolver, Density(1f, 1f), LayoutDirection.Ltr) }
    val density = LocalDensity.current
    var paperSize by remember { mutableStateOf(IntSize.Zero) }
    val geometry = readerPaperGeometry(paperSize, density.density, preferences.margins, preferences.cornerInfo,
        preferences.showDeviceStatus)
    val readerStyle = remember(preferences.fontSizePx, preferences.lineHeightMultiplier, preferences.paragraphSpacingPx) {
        preferences.readerStyle()
    }
    LaunchedEffect(reader, geometry.viewport, measurer, readerStyle, density.density) {
        turn.reset()
        reader.setEpubContentSize(geometry.viewport, measurer, readerStyle, density.density)
    }
    val scope = rememberCoroutineScope()
    val menuCallback = rememberUpdatedState(interaction.onOpenMenu)
    val footnotes = remember(reader, turn, scope) { ReaderFootnoteController(reader, turn, scope) }
    val tapHandler = rememberUpdatedState<(Offset, IntSize) -> Unit> { position, size ->
        footnotes.tap(position, size, geometry.contentOrigin, density.density, preferences.fullScreenTapNext,
            preferences.tapZones,
            interaction.enabled, menuCallback.value)
    }
    LaunchedEffect(reader.currentPage, reader.currentChapterIndex, reader.navigationVersion, interaction.enabled) {
        footnotes.dismiss()
    }
    LaunchedEffect(footnotes.popup?.requestId) {
        footnotes.loadPopupImages()
    }
    val visiblePopup = footnotes.visiblePopup(interaction.enabled)
    val paperModifier = modifier.onSizeChanged { paperSize = it }
        .readerInteraction(reader, turn, interaction.enabled, preferences.fullScreenTapNext, preferences.tapZones,
            tapHandler) { menuCallback.value() }
    val palette = preferences.readerPalette(isSystemInDarkTheme())
    PaperContent(reader, turn, geometry.contentOrigin, paperModifier, palette, preferences.cornerInfo, preferences.margins,
        preferences.showDeviceStatus,
        visiblePopup, footnotes::dismiss)
}

@Composable
private fun PaperContent(
    reader: ReaderSession,
    turn: PageTurn,
    inset: Offset,
    modifier: Modifier,
    palette: ReaderPaintPalette,
    cornerInfo: ReaderCornerInfo,
    margins: ReaderContentMargins,
    showDeviceStatus: Boolean,
    footnotePopup: ReaderFootnotePopup?,
    onCloseFootnote: () -> Unit,
) {
    Box(
        modifier.fillMaxSize().background(palette.background),
    ) {
        ReaderPageCanvas(reader, turn, inset, palette)
        if (palette.inkMode) {
            MaterialTheme(colorScheme = lightColorScheme(
                background = Color.White, surface = Color.White,
                onBackground = Color.Black, onSurface = Color.Black, onSurfaceVariant = Color.Black,
            )) { ReaderStatus(reader, turn) }
        } else ReaderStatus(reader, turn)
        ReaderCornerOverlay(reader, cornerInfo, palette, margins, showDeviceStatus)
        footnotePopup?.let { popup ->
            popup.resolved.footnote?.let { footnote ->
                ReaderFootnoteDialog(footnote, popup.images, onCloseFootnote, popup.fonts, reader.fontResolver)
            }
        }
    }
}

@Composable
internal fun BoxScope.ReaderCornerOverlay(
    reader: ReaderSession,
    cornerInfo: ReaderCornerInfo,
    palette: ReaderPaintPalette,
    margins: ReaderContentMargins,
    showDeviceStatus: Boolean,
) {
    if (cornerInfo.hasHeader) {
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
    onTap: androidx.compose.runtime.State<(Offset, IntSize) -> Unit>, onOpenMenu: () -> Unit) =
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

@Composable
private fun ReaderPageCanvas(reader: ReaderSession, turn: PageTurn, inset: Offset, palette: ReaderPaintPalette) {
    val current = reader.currentPage
    val adjacent = turn.target?.let(reader::pageAt)
    // 租约是RememberObserver：替换前先保护新页，遗忘/放弃组合时归还；不回收平台像素。
    remember(reader, current, adjacent) { reader.retainPresentedPages(listOfNotNull(current, adjacent)) }
    // 缓存只属于当前/过渡两页；最终 TLR 和 resolver 换代时重新派生真实绘制段落。
    val currentPaint = remember(current, palette, reader.fontResolver) { current?.let { prepareReaderPagePaint(it, palette) } }
    val adjacentPaint = remember(adjacent, palette, reader.fontResolver) { adjacent?.let { prepareReaderPagePaint(it, palette) } }
    val snapshotDensity = LocalDensity.current.let { Density(it.density, it.fontScale) }
    val layoutDirection = LocalLayoutDirection.current
    var canvasPixelSize by remember { mutableStateOf(IntSize.Zero) }
    val navigationVersion = reader.navigationVersion
    val snapshotSize = Size(canvasPixelSize.width.toFloat(), canvasPixelSize.height.toFloat())
    val captureTurnSnapshots = current != null && adjacent != null && turn.offset != 0f &&
        canvasPixelSize.width > 0 && canvasPixelSize.height > 0 && when (turn.mode) {
            PageTurnMode.SimulationBessel -> turn.besselGeometry(snapshotSize) != null
            PageTurnMode.Simulation3d -> pageTurnMeshAvailable() && turn.curl3dGeometry(snapshotSize) != null
            PageTurnMode.Continuation -> true
            else -> false
        }
    val currentHighlights = reader.searchHighlightRects
    val continuationMode = turn.mode == PageTurnMode.Continuation
    val continuationGeometries = remember(
        current, adjacent, continuationMode, canvasPixelSize, inset, snapshotDensity.density,
    ) {
        if (!continuationMode || current == null || adjacent == null ||
            canvasPixelSize.width <= 0 || canvasPixelSize.height <= 0
        ) null else {
            PageTurnContinuationGeometries(
                origin = PageTurnContinuationGeometry.resolve(current, snapshotSize, inset, snapshotDensity.density),
                target = PageTurnContinuationGeometry.resolve(adjacent, snapshotSize, inset, snapshotDensity.density),
            )
        }
    }
    val currentSnapshotKey = if (captureTurnSnapshots) current?.let { page -> currentPaint?.let { paint ->
        ReaderPageSnapshotKey(page, paint, canvasPixelSize, snapshotDensity, layoutDirection, inset, currentHighlights)
    } } else null
    val adjacentSnapshotKey = if (captureTurnSnapshots) adjacent?.let { page -> adjacentPaint?.let { paint ->
        ReaderPageSnapshotKey(page, paint, canvasPixelSize, snapshotDensity, layoutDirection, inset, emptyList())
    } } else null
    val snapshots = rememberPageTurnSnapshots(currentSnapshotKey, adjacentSnapshotKey, navigationVersion)
    Canvas(Modifier.fillMaxSize().onSizeChanged {
        canvasPixelSize = it
        turn.updatePaperSize(Size(it.width.toFloat(), it.height.toFloat()))
    }.semantics {
        val lines = reader.currentPage?.lines.orEmpty()
        if (lines.isNotEmpty()) {
            text = AnnotatedString(lines.joinToString("\n") { line ->
                line.textLayout.layoutInput.text.text.substring(line.layoutStart, line.layoutEnd)
            })
        }
    }) {
        val page = current ?: return@Canvas
        val bessel = turn.besselGeometry(size)
        val curl3d = if (pageTurnMeshAvailable()) turn.curl3dGeometry(size) else null
        if (turn.mode == PageTurnMode.Continuation && adjacent != null && turn.offset != 0f &&
            continuationGeometries != null
        ) {
            val matchedSnapshots = snapshots?.takeIf {
                reader.navigationVersion == navigationVersion && reader.currentPage === page &&
                    turn.target?.let(reader::pageAt) === adjacent
            }
            if (drawContinuationPageTurn(
                    current = page,
                    adjacent = adjacent,
                    currentPaint = checkNotNull(currentPaint),
                    adjacentPaint = checkNotNull(adjacentPaint),
                    inset = inset,
                    highlights = reader.searchHighlightRects,
                    progress = kotlin.math.abs(turn.offset),
                    direction = if ((turn.offset < 0f) == (layoutDirection == LayoutDirection.Ltr)) 1f else -1f,
                    originGeometry = continuationGeometries.origin,
                    targetGeometry = continuationGeometries.target,
                    snapshots = matchedSnapshots,
                )) return@Canvas
        }
        if (turn.mode == PageTurnMode.Simulation3d && adjacent != null && curl3d != null && turn.offset != 0f) {
            val matchedSnapshots = snapshots?.takeIf {
                reader.navigationVersion == navigationVersion && reader.currentPage === page &&
                    turn.target?.let(reader::pageAt) === adjacent
            }
            if (drawCurl3dPageTurn(
                    current = page,
                    adjacent = adjacent,
                    currentPaint = checkNotNull(currentPaint),
                    adjacentPaint = checkNotNull(adjacentPaint),
                    inset = inset,
                    highlights = reader.searchHighlightRects,
                    geometry = curl3d,
                    mirrored = turn.curlMirrored,
                    snapshots = matchedSnapshots,
                )) return@Canvas
        }
        if (adjacent != null && bessel != null && turn.offset != 0f) {
            drawBesselPageTurn(
                current = page,
                adjacent = adjacent,
                inset = inset,
                currentPaint = checkNotNull(currentPaint),
                adjacentPaint = checkNotNull(adjacentPaint),
                palette = palette,
                highlights = reader.searchHighlightRects,
                geometry = bessel,
                mirrored = turn.besselMirrored,
                snapshots = snapshots?.takeIf {
                    reader.navigationVersion == navigationVersion && reader.currentPage === page &&
                        turn.target?.let(reader::pageAt) === adjacent
                },
            )
            return@Canvas
        }
        val geometry = pageTurnPaintGeometry(turn.mode, if (adjacent == null) 0f else turn.offset, size.width)
        clipRect {
            if (geometry.adjacentOnTop) {
                drawPaperPage(page, geometry.currentShift, inset, checkNotNull(currentPaint), reader.searchHighlightRects)
            }
            if (adjacent != null) {
                drawPaperPage(adjacent, geometry.adjacentShift, inset, checkNotNull(adjacentPaint))
                if (turn.mode == PageTurnMode.CoverStack) {
                    translate(geometry.adjacentShift) {
                        drawRect(Color(0xff808080).copy(alpha = geometry.stackMaskAlpha))
                    }
                }
            }
            if (!geometry.adjacentOnTop) {
                drawPaperPage(page, geometry.currentShift, inset, checkNotNull(currentPaint), reader.searchHighlightRects)
            }
            geometry.edgeShadowX?.let { edge ->
                val shadowWidth = 24f * density
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color(0x30000000), Color.Transparent),
                        startX = edge,
                        endX = edge + shadowWidth,
                    ),
                    topLeft = Offset(edge, 0f),
                    size = Size(shadowWidth, size.height),
                )
            }
        }
    }
}

internal data class PageTurnSnapshots(
    val currentKey: ReaderPageSnapshotKey,
    val currentImage: ImageBitmap,
    val adjacentKey: ReaderPageSnapshotKey,
    val adjacentImage: ImageBitmap,
)

/** 快照页面对应的两份接续条带；页面、视口或缩放变化时由组合层重新计算。 */
internal data class PageTurnContinuationGeometries(
    val origin: PageTurnContinuationGeometry,
    val target: PageTurnContinuationGeometry,
)

/** 接续模式移动缓存纸面条带；无匹配快照时由调用方沿用原翻页绘制路径。 */
internal fun DrawScope.drawContinuationPageTurn(
    current: ReaderPage,
    adjacent: ReaderPage,
    currentPaint: ReaderPagePaint,
    adjacentPaint: ReaderPagePaint,
    inset: Offset,
    highlights: List<Rect>,
    progress: Float,
    direction: Float,
    originGeometry: PageTurnContinuationGeometry,
    targetGeometry: PageTurnContinuationGeometry,
    snapshots: PageTurnSnapshots?,
): Boolean {
    if (!progress.isFinite() || !direction.isFinite() || direction == 0f) return false
    val pixelSize = IntSize(size.width.toInt(), size.height.toInt())
    val drawDensity = Density(density, fontScale)
    val matching = snapshots?.takeIf {
        it.currentKey == ReaderPageSnapshotKey(current, currentPaint, pixelSize, drawDensity, layoutDirection, inset, highlights) &&
            it.adjacentKey == ReaderPageSnapshotKey(adjacent, adjacentPaint, pixelSize, drawDensity, layoutDirection, inset, emptyList())
    } ?: return false

    val clampedProgress = progress.coerceIn(0f, 1f)
    if (clampedProgress <= 0f) {
        drawImage(matching.currentImage, filterQuality = FilterQuality.Low)
        return true
    }
    if (clampedProgress >= 1f) {
        drawImage(matching.adjacentImage, filterQuality = FilterQuality.Low)
        return true
    }

    drawRect(currentPaint.palette.background)
    fun DrawScope.drawParts(image: ImageBitmap, geometry: PageTurnContinuationGeometry, outgoing: Boolean) {
        for (part in geometry.parts) {
            val localProgress = geometry.progressFor(part, clampedProgress, outgoing, direction)
            val shift = if (outgoing) -direction * localProgress * size.width
            else direction * (1f - localProgress) * size.width
            translate(shift, 0f) {
                clipRect(part.clip.left, part.clip.top, part.clip.right, part.clip.bottom) {
                    drawImage(image, filterQuality = FilterQuality.Low)
                }
            }
        }
    }
    drawParts(matching.currentImage, originGeometry, outgoing = true)
    drawParts(matching.adjacentImage, targetGeometry, outgoing = false)
    return true
}

@Composable
private fun rememberPageTurnSnapshots(
    currentKey: ReaderPageSnapshotKey?,
    adjacentKey: ReaderPageSnapshotKey?,
    navigationVersion: Int,
): PageTurnSnapshots? {
    val graphicsContext = LocalGraphicsContext.current
    val cache = remember(graphicsContext) { ReaderPageSnapshotCache() }
    var snapshots by remember(cache, currentKey, adjacentKey, navigationVersion) { mutableStateOf<PageTurnSnapshots?>(null) }
    DisposableEffect(cache, currentKey, adjacentKey, navigationVersion) {
        cache.retain(if (currentKey != null && adjacentKey != null) setOf(currentKey, adjacentKey) else emptySet())
        // 换键、结束翻页及离开组合都立即换代，旧的图层读回不能回填。
        onDispose { cache.clear() }
    }
    LaunchedEffect(cache, currentKey, adjacentKey, navigationVersion) {
        if (currentKey == null || adjacentKey == null) return@LaunchedEffect
        try {
            val currentImage = cache.capture(currentKey, graphicsContext) {
                drawPaperPage(currentKey.page, 0f, currentKey.contentOrigin, currentKey.paint, currentKey.highlights)
            }
            val adjacentImage = cache.capture(adjacentKey, graphicsContext) {
                drawPaperPage(adjacentKey.page, 0f, adjacentKey.contentOrigin, adjacentKey.paint, adjacentKey.highlights)
            }
            currentCoroutineContext().ensureActive()
            if (currentImage != null && adjacentImage != null) {
                snapshots = PageTurnSnapshots(currentKey, currentImage, adjacentKey, adjacentImage)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 图层捕获失败只放弃优化，仍绘制真实页面。
            snapshots = null
        }
    }
    return snapshots
}

/** 快照必须两页同时匹配；未就绪或换键时沿用真实页面绘制，几何与阴影共用。 */
internal fun DrawScope.drawBesselPageTurn(
    current: ReaderPage,
    adjacent: ReaderPage,
    inset: Offset,
    currentPaint: ReaderPagePaint,
    adjacentPaint: ReaderPagePaint,
    palette: ReaderPaintPalette,
    highlights: List<Rect>,
    geometry: PageTurnBesselGeometry,
    mirrored: Boolean,
    snapshots: PageTurnSnapshots? = null,
) {
    val pixelSize = IntSize(size.width.toInt(), size.height.toInt())
    val drawDensity = Density(density, fontScale)
    val matching = snapshots?.takeIf {
        it.currentKey == ReaderPageSnapshotKey(current, currentPaint, pixelSize, drawDensity, layoutDirection, inset, highlights) &&
            it.adjacentKey == ReaderPageSnapshotKey(adjacent, adjacentPaint, pixelSize, drawDensity, layoutDirection, inset, emptyList())
    }
    fun DrawScope.drawCurrentPage() {
        if (matching != null) drawImage(matching.currentImage)
        else drawPaperPage(current, 0f, inset, currentPaint, highlights)
    }
    val front = geometry.frontPath()
    val back = geometry.backPath(front)
    val sheet = Path.combine(PathOperation.Union, front, back)
    if (matching != null) drawImage(matching.adjacentImage) else drawPaperPage(adjacent, 0f, inset, adjacentPaint)

    withTransform({
        if (mirrored) mirrorPageTurnGeometry(size.width)
        clipPath(sheet)
    }) {
        if (mirrored) {
            withTransform({ mirrorPageTurnGeometry(size.width) }) {
                drawCurrentPage()
            }
        } else drawCurrentPage()
    }

    withTransform({
        if (mirrored) mirrorPageTurnGeometry(size.width)
        clipPath(back)
    }) {
        withTransform({
            transform(geometry.reflectionMatrix())
            if (mirrored) mirrorPageTurnGeometry(size.width)
        }) {
            drawCurrentPage()
        }
        drawRect(palette.background.copy(alpha = 0.78f))
        val crease = Path().apply {
            if (geometry.horizontal) {
                moveTo(geometry.d.x, 0f)
                lineTo(geometry.d.x, size.height)
            } else {
                moveTo(geometry.d.x, geometry.d.y)
                quadraticTo(geometry.e.x, geometry.e.y, geometry.a.x, geometry.a.y)
                quadraticTo(geometry.h.x, geometry.h.y, geometry.i.x, geometry.i.y)
            }
        }
        drawPath(crease, Color.Black.copy(alpha = 0.07f), style = Stroke(width = 9f))
        drawPath(crease, Color.Black.copy(alpha = 0.16f), style = Stroke(width = 2f))
    }
}

/** 无纹理网格能力或快照失效时返回 false，由调用方继续走现有实时绘制路径。 */
internal fun DrawScope.drawCurl3dPageTurn(
    current: ReaderPage,
    adjacent: ReaderPage,
    currentPaint: ReaderPagePaint,
    adjacentPaint: ReaderPagePaint,
    inset: Offset,
    highlights: List<Rect>,
    geometry: PageTurnCurl3dGeometry,
    mirrored: Boolean,
    snapshots: PageTurnSnapshots?,
): Boolean {
    val pixelSize = IntSize(size.width.toInt(), size.height.toInt())
    val drawDensity = Density(density, fontScale)
    val matching = snapshots?.takeIf {
        it.currentKey == ReaderPageSnapshotKey(current, currentPaint, pixelSize, drawDensity, layoutDirection, inset, highlights) &&
            it.adjacentKey == ReaderPageSnapshotKey(adjacent, adjacentPaint, pixelSize, drawDensity, layoutDirection, inset, emptyList())
    } ?: return false

    drawImage(matching.adjacentImage)
    val shadows = PageTurnCurl3dShadowGeometry.resolve(geometry)
    withTransform({ if (mirrored) mirrorPageTurnGeometry(size.width) }) {
        drawCurl3dShadowMesh(shadows.dropShadow)
        for (batch in PageTurnCurl3dMesh.resolve(geometry)) {
            drawCurl3dMeshBatch(batch, geometry, matching.currentImage, currentPaint.palette.background, mirrored)
        }
        drawCurl3dShadowMesh(shadows.selfShadow)
    }
    return true
}

private fun DrawScope.drawCurl3dMeshBatch(
    batch: PageTurnCurl3dMeshBatch,
    geometry: PageTurnCurl3dGeometry,
    currentImage: ImageBitmap,
    paperColor: Color,
    mirrored: Boolean,
) {
    if (batch.indices.isEmpty()) return
    val vertices = batch.vertices
    val positions = vertices.map { it.projectedPosition }
    val textureCoordinates = vertices.map {
        Offset(if (mirrored) geometry.size.width - it.sourcePosition.x else it.sourcePosition.x, it.sourcePosition.y)
    }
    val lighting = vertices.map { vertex ->
        if (batch.isBackMaterial) {
            (0.5f + 0.5f * kotlin.math.abs(vertex.normalZ)).coerceIn(0.5f, 1f)
        } else {
            (0.55f + 0.45f * kotlin.math.abs(vertex.normalZ) -
                0.035f * vertex.normalXY.x - 0.02f * vertex.normalXY.y).coerceIn(0.5f, 1f)
        }
    }
    val colors = lighting.map { light -> Color(light, light, light) }
    if (batch.isBackMaterial) {
        drawCurl3dMesh(
            positions, textureCoordinates, lighting.map { paperColor.multiplyRgb(it) }, batch.indices,
        )
        drawCurl3dMesh(
            positions, textureCoordinates, lighting.map { Color(it, it, it, 0.05f) }, batch.indices, currentImage,
        )
    } else {
        drawCurl3dMesh(positions, textureCoordinates, colors, batch.indices, currentImage)
    }
}

private fun Color.multiplyRgb(multiplier: Float) = Color(
    red * multiplier, green * multiplier, blue * multiplier, alpha,
)

private fun DrawScope.drawCurl3dShadowMesh(mesh: PageTurnCurl3dShadowMesh) {
    if (mesh.indices.isEmpty()) return
    drawCurl3dMesh(mesh.positions, List(mesh.positions.size) { Offset.Zero }, mesh.colors, mesh.indices)
}

private fun androidx.compose.ui.graphics.drawscope.DrawTransform.mirrorPageTurnGeometry(width: Float) {
    translate(width, 0f)
    scale(-1f, 1f, pivot = Offset.Zero)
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
        else -> targetNotice?.let { TargetNotice(it, Modifier.align(Alignment.BottomCenter)) }
    }
}

@Composable
private fun TargetNotice(message: String, modifier: Modifier) {
    ReaderNotice(message, modifier.padding(8.dp).background(MaterialTheme.colorScheme.surface).padding(horizontal = 12.dp, vertical = 6.dp))
}

private fun Modifier.readerGestures(turn: PageTurn, enabled: Boolean, fullScreenTapNext: Boolean,
    tapZones: ReaderTapZones?, onTap: androidx.compose.runtime.State<(Offset, IntSize) -> Unit>): Modifier =
    if (!enabled) consumeReaderTouches() else this
    .pointerInput(turn) {
        detectHorizontalDragGestures(
            onDragStart = { turn.startDrag(it, Size(size.width.toFloat(), size.height.toFloat())) },
            onDragEnd = { turn.endDrag(commit = true) },
            onDragCancel = { turn.endDrag(commit = false) },
            onHorizontalDrag = { change, amount -> turn.dragBy(amount / size.width, change.position) },
        )
    }
    .pointerInput(turn, fullScreenTapNext, tapZones, onTap) {
        detectTapGestures { position ->
            onTap.value(position, size)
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
internal fun Modifier.consumeReaderTouches(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        do {
            val event = awaitPointerEvent()
            event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}

internal fun DrawScope.drawPaperPage(page: ReaderPage, shift: Float, inset: Offset, paint: ReaderPagePaint, highlights: List<Rect> = emptyList()) {
    // 整纸底色先合成一次；真实 body 背景也覆盖正文边距，用户配色不伪装成作者背景。
    translate(shift) {
        drawRect(paint.palette.background)
        // 作者背景按 CSS 像素解析整纸；局部缩放不改变 DrawScope.size，因此显式传入逻辑边界。
        val authorBounds = Rect(0f, 0f, size.width / density, size.height / density)
        scale(density, pivot = Offset.Zero) {
            drawAuthorPageBackground(
                page.authorPageBackground, page.authorPageGradient, page.authorPageBackgroundImage, page.authorPageOpacity,
                bounds = authorBounds,
            )
        }
        val fullPageBounds = Rect(
            -inset.x / density, -inset.y / density,
            (size.width - inset.x) / density, (size.height - inset.y) / density,
        )
        translate(inset.x, inset.y) {
            // 分页使用密度 1 的逻辑像素；仅整页图可出血至整纸，普通内容和高亮保留视口裁剪。
            scale(density, pivot = Offset.Zero) {
                drawReaderPage(page, paint, paintAuthorBackground = false, fullPageBounds = fullPageBounds)
                clipRect(right = page.viewportWidth.toFloat(), bottom = page.viewportHeight.toFloat()) {
                    for (rect in highlights) drawRect(Color(0xFFFFC107).copy(alpha = 0.35f), rect.topLeft, rect.size)
                }
            }
        }
    }
}

/** 纸面和重排共用同一阅读设置，不将段距混入视口边距。 */
internal fun ReaderPreferences.readerStyle(): CssReaderStyle = CssReaderStyle(
    fontSize = fontSizePx,
    lineHeightMultiplier = lineHeightMultiplier,
    paragraphSpacing = paragraphSpacingPx,
)
