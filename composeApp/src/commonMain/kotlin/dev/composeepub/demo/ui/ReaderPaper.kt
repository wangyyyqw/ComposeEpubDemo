package dev.composeepub.demo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.drawReaderPage

internal data class ReaderPaperGeometry(val viewport: IntSize, val contentOrigin: Offset)

/** 输入已是安全区及纸外框内部尺寸；四侧正文边距仅在这里各扣一次。 */
internal fun readerPaperGeometry(size: IntSize, density: Float, margins: ReaderContentMargins): ReaderPaperGeometry =
    ReaderPaperGeometry(
        IntSize(
            (size.width / density - margins.left - margins.right).toInt().coerceAtLeast(0),
            (size.height / density - margins.top - margins.bottom).toInt().coerceAtLeast(0),
        ),
        Offset(margins.left * density, margins.top * density),
    )

internal data class ReaderPaperInteraction(val onOpenMenu: () -> Unit, val enabled: Boolean)

@Composable
internal fun ReaderPaper(
    reader: ReaderSession,
    turn: PageTurn,
    modifier: Modifier,
    preferences: ReaderPreferences,
    interaction: ReaderPaperInteraction,
) {
    val measurer = remember(reader) { TextMeasurer(reader.fontResolver, Density(1f, 1f), LayoutDirection.Ltr) }
    val density = LocalDensity.current
    var paperSize by remember { mutableStateOf(IntSize.Zero) }
    val geometry = readerPaperGeometry(paperSize, density.density, preferences.margins)
    val readerStyle = remember(preferences.fontSizePx, preferences.lineHeightMultiplier, preferences.paragraphSpacingPx) {
        preferences.readerStyle()
    }
    LaunchedEffect(reader, geometry.viewport, measurer, readerStyle) {
        turn.reset()
        reader.setViewport(geometry.viewport, measurer, readerStyle)
    }
    val menuCallback = rememberUpdatedState(interaction.onOpenMenu)
    val paperModifier = modifier.onSizeChanged { paperSize = it }
        .readerInteraction(reader, turn, interaction.enabled) { menuCallback.value() }
    PaperContent(reader, turn, geometry.contentOrigin, paperModifier)
}

@Composable
private fun PaperContent(reader: ReaderSession, turn: PageTurn, inset: Offset, modifier: Modifier) {
    Box(
        modifier.fillMaxSize().background(ReaderPaperColor).border(1.dp, Color(0xFFE3DED1)),
    ) {
        ReaderPageCanvas(reader, turn, inset)
        ReaderStatus(reader, turn)
    }
}

private fun Modifier.readerInteraction(reader: ReaderSession, turn: PageTurn, enabled: Boolean, onOpenMenu: () -> Unit) =
    readerGestures(turn, enabled, onOpenMenu).semantics(mergeDescendants = true) {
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
private fun ReaderPageCanvas(reader: ReaderSession, turn: PageTurn, inset: Offset) {
    Canvas(Modifier.fillMaxSize().semantics {
        val lines = reader.currentPage?.lines.orEmpty()
        if (lines.isNotEmpty()) {
            text = AnnotatedString(lines.joinToString("\n") { line ->
                line.textLayout.layoutInput.text.text.substring(line.layoutStart, line.layoutEnd)
            })
        }
    }) {
        val page = reader.currentPage ?: return@Canvas
        val shift = turn.offset * size.width
        val adjacent = turn.target?.let(reader::pageAt)
        clipRect {
            drawPaperPage(page, shift, inset, reader.searchHighlightRects)
            if (adjacent != null) {
                val step = if (shift < 0f) size.width else -size.width
                drawPaperPage(adjacent, shift + step, inset)
            }
        }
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
        else -> targetNotice?.let { TargetNotice(it, Modifier.align(Alignment.BottomCenter)) }
    }
}

@Composable
private fun TargetNotice(message: String, modifier: Modifier) {
    ReaderNotice(message, modifier.padding(8.dp).background(ReaderPaperColor).padding(horizontal = 12.dp, vertical = 6.dp))
}

private fun Modifier.readerGestures(turn: PageTurn, enabled: Boolean, onOpenMenu: () -> Unit): Modifier =
    if (!enabled) consumeReaderTouches() else this
    .pointerInput(turn) {
        detectHorizontalDragGestures(
            onDragStart = { turn.startDrag() },
            onDragEnd = { turn.endDrag(commit = true) },
            onDragCancel = { turn.endDrag(commit = false) },
            onHorizontalDrag = { _, amount -> turn.dragBy(amount / size.width) },
        )
    }
    .pointerInput(turn) {
        detectTapGestures { position ->
            when (readerTapRegion(position.x / size.width)) {
                ReaderTapRegion.Previous -> turn.navigate(-1)
                ReaderTapRegion.Next -> turn.navigate(1)
                ReaderTapRegion.Menu -> { turn.reset(); onOpenMenu() }
            }
        }
    }

internal enum class ReaderTapRegion { Previous, Menu, Next }

internal fun readerTapRegion(fraction: Float): ReaderTapRegion = when {
    fraction < 0.24f -> ReaderTapRegion.Previous
    fraction > 0.76f -> ReaderTapRegion.Next
    else -> ReaderTapRegion.Menu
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

private fun DrawScope.drawPaperPage(page: ReaderPage, shift: Float, inset: Offset, highlights: List<Rect> = emptyList()) {
    // 分页使用密度 1 的逻辑像素，正文与高亮共用同一视口裁剪和一次缩放。
    translate(shift + inset.x, inset.y) {
        scale(density, pivot = Offset.Zero) {
            clipRect(right = page.viewportWidth.toFloat(), bottom = page.viewportHeight.toFloat()) {
                drawReaderPage(page)
                for (rect in highlights) drawRect(Color(0xFFFFC107).copy(alpha = 0.35f), rect.topLeft, rect.size)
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
