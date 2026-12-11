package dev.composeepub.demo.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssTextDecorationLine
import dev.composeepub.demo.epub.EpubFootnoteDisplayContent
import dev.composeepub.demo.layout.composeFamily
import dev.composeepub.demo.layout.toSpanStyle
import dev.composeepub.demo.layout.usedFontSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import dev.composeepub.demo.epub.EpubFootnote
import dev.composeepub.demo.epub.EpubLinkKind
import dev.composeepub.demo.epub.EpubResolvedLink
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.navigation.ReaderNavigationTarget

internal data class ReaderFootnotePopup(
    val requestId: Int,
    val page: ReaderPage,
    val chapterIndex: Int,
    val navigationVersion: Int,
    val resolved: EpubResolvedLink,
    val images: ReaderFootnoteImages? = null,
)

/** 只随当前弹层持有准备者；已提交的绘制另取独立呈现租约。 */
internal class ReaderFootnoteImages(
    val values: List<ReaderFootnoteImage>,
    private val owner: ReaderImageOwnership.Lease?,
) {
    fun presentingLease(): ReaderImageOwnership.Lease? = owner?.fork(ReaderImageOwnerKind.Presenting)
    fun close() { owner?.close() }
}

/** 阅读纸面的轻量控制器；只在有效页快照仍匹配时发布解析与图片结果。 */
internal class ReaderFootnoteController(
    private val reader: ReaderSession,
    private val turn: PageTurn,
    private val scope: CoroutineScope,
) : RememberObserver {
    private var sequence by mutableIntStateOf(0)
    private var job: Job? = null
    var popup by mutableStateOf<ReaderFootnotePopup?>(null)
        private set

    fun tap(
        position: Offset,
        size: IntSize,
        contentOrigin: Offset,
        density: Float,
        fullScreenNext: Boolean,
        tapZones: ReaderTapZones? = null,
        enabled: Boolean,
        openMenu: () -> Unit,
    ) {
        job?.cancel()
        val request = ++sequence
        job = null
        val page = reader.currentPage
        val chapter = reader.currentChapterIndex
        val version = reader.navigationVersion
        val point = Offset((position.x - contentOrigin.x) / density, (position.y - contentOrigin.y) / density)
        val hit = if (turn.offset == 0f && page != null) reader.hitTestCurrentPage(point) else null
        if (!enabled || hit == null || page == null) {
            defaultTap(position, size, fullScreenNext, tapZones, openMenu)
            return
        }
        if (!reader.isFootnoteHit(hit)) {
            val target = reader.documentTargetFromHit(hit)
            if (target == null) defaultTap(position, size, fullScreenNext, tapZones, openMenu)
            else {
                turn.reset()
                reader.navigate(ReaderNavigationTarget.Document(target))
            }
            return
        }
        job = scope.launch {
            val resolved = reader.resolveFootnoteFromHit(hit, page, chapter, version)
            if (!isCurrent(request, page, chapter, version, enabled)) return@launch
            if (resolved?.footnote != null) replacePopup(ReaderFootnotePopup(request, page, chapter, version, resolved))
            else defaultTap(position, size, fullScreenNext, tapZones, openMenu)
        }
    }

    private fun defaultTap(
        position: Offset,
        size: IntSize,
        fullScreenNext: Boolean,
        tapZones: ReaderTapZones?,
        openMenu: () -> Unit,
    ) {
        val action = tapZones?.actionAt(position.x / size.width, position.y / size.height)
            ?: when (readerTapRegion(position.x / size.width, position.y / size.height, fullScreenNext)) {
                ReaderTapRegion.Previous -> ReaderTapAction.PreviousPage
                ReaderTapRegion.Next -> ReaderTapAction.NextPage
                ReaderTapRegion.Menu -> ReaderTapAction.Menu
            }
        when (action) {
            ReaderTapAction.PreviousPage -> turn.navigate(-1)
            ReaderTapAction.NextPage -> turn.navigate(1)
            ReaderTapAction.Menu -> { turn.reset(); openMenu() }
            ReaderTapAction.None -> Unit
        }
    }

    fun dismiss() {
        sequence++
        job?.cancel()
        job = null
        replacePopup(null)
    }

    private fun replacePopup(next: ReaderFootnotePopup?) {
        val previous = popup
        popup = next
        if (previous?.images !== next?.images) previous?.images?.close()
    }

    suspend fun loadPopupImages() {
        val request = popup ?: return
        if (request.images != null) return
        val footnote = request.resolved.footnote ?: return
        val owner = reader.footnoteImageLease()
        var delivered = false
        try {
            val images = reader.loadFootnoteImages(footnote, request.page, request.chapterIndex, request.navigationVersion, owner)
            currentCoroutineContext().ensureActive()
            if (popup?.requestId != request.requestId ||
                !isCurrent(request.requestId, request.page, request.chapterIndex, request.navigationVersion, true)) return
            replacePopup(request.copy(images = ReaderFootnoteImages(images, owner)))
            delivered = true
        } finally {
            // pending owner 只归加载栈清理，dismiss不能提前关闭仍在发请求的它。
            if (!delivered) owner?.close()
        }
    }

    fun visiblePopup(enabled: Boolean): ReaderFootnotePopup? = popup?.takeIf {
        enabled && it.page === reader.currentPage && it.chapterIndex == reader.currentChapterIndex &&
            it.navigationVersion == reader.navigationVersion
    }

    private fun isCurrent(request: Int, page: ReaderPage, chapter: Int, version: Int, enabled: Boolean): Boolean =
        request == sequence && enabled && page === reader.currentPage && chapter == reader.currentChapterIndex &&
            version == reader.navigationVersion && turn.offset == 0f

    override fun onRemembered() = Unit
    override fun onForgotten() = dismiss()
    override fun onAbandoned() = dismiss()
}

@Composable
internal fun ReaderFootnoteDialog(
    footnote: EpubFootnote,
    images: ReaderFootnoteImages?,
    onClose: () -> Unit,
) {
    remember(images) { images?.presentingLease() }
    val title = when (footnote.kind) {
        EpubLinkKind.Endnote -> "尾注"
        else -> "脚注"
    }
    Dialog(onDismissRequest = onClose) {
        Surface(
            modifier = Modifier.widthIn(max = 560.dp).heightIn(max = 640.dp)
                .semantics { paneTitle = title },
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
        ) {
            Column(Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose) { Text("关闭") }
                }
                HorizontalDivider(Modifier.padding(top = 8.dp, bottom = 16.dp))
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val displayText = (footnote.displayText ?: footnote.text).ifBlank { "（此注释没有文字内容）" }
                    if (footnote.displayContent == null) {
                        Text(displayText, style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface)
                    } else {
                        Text(footnote.displayContent.toAnnotatedString(), Modifier.fillMaxWidth(),
                            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                    }
                    if (footnote.imagePaths.isNotEmpty()) {
                        if (images == null) {
                            Text("正在载入注释图片…", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            images.values.forEach { image -> FootnoteImage(image) }
                        }
                    }
                }
            }
        }
    }
}

private fun EpubFootnoteDisplayContent.toAnnotatedString(): AnnotatedString = buildAnnotatedString {
    paragraphs.forEachIndexed { index, paragraph ->
        withStyle(paragraph.style.toFootnoteParagraphStyle()) {
            for (run in paragraph.runs) {
                withStyle(run.style.toFootnoteSpanStyle()) { append(run.text) }
            }
            if (index < paragraphs.lastIndex) append('\n')
        }
    }
}

private fun CssStyle.toFootnoteParagraphStyle() = ParagraphStyle(
    textAlign = when (textAlign) {
        CssTextAlign.Start -> TextAlign.Start
        CssTextAlign.End -> TextAlign.End
        CssTextAlign.Left -> TextAlign.Left
        CssTextAlign.Right -> TextAlign.Right
        CssTextAlign.Center -> TextAlign.Center
        CssTextAlign.Justify -> TextAlign.Justify
    },
    textDirection = if (direction == CssDirection.Rtl) TextDirection.Rtl else TextDirection.Ltr,
)

private fun CssStyle.toFootnoteSpanStyle() = toSpanStyle(
    backgroundColor, footnoteFontFamily(), usedFontSize(),
).copy(
    color = if (hasExplicitTextColor) color?.let { Color(it.toInt()) } ?: Color.Unspecified else Color.Unspecified,
    textDecoration = textDecorationLines.toFootnoteDecoration(),
)

private fun CssStyle.footnoteFontFamily(): FontFamily {
    for (raw in fontFamilies) {
        when (raw.trim().trim('"', '\'').lowercase()) {
            "serif" -> return FontFamily.Serif
            "sans-serif", "system-ui" -> return FontFamily.SansSerif
            "monospace" -> return FontFamily.Monospace
            "cursive" -> return FontFamily.Cursive
        }
    }
    // Compose 1.9 没有任意系统族名构造器；CSS 快照仍完整保留作者族顺序。
    return fontFamilies.composeFamily()
}

private fun Set<CssTextDecorationLine>.toFootnoteDecoration(): TextDecoration? = buildList {
    if (CssTextDecorationLine.Underline in this@toFootnoteDecoration) add(TextDecoration.Underline)
    if (CssTextDecorationLine.LineThrough in this@toFootnoteDecoration) add(TextDecoration.LineThrough)
}.takeIf { it.isNotEmpty() }?.let { TextDecoration.combine(it) }

@Composable
private fun FootnoteImage(image: ReaderFootnoteImage) {
    val bitmap: ImageBitmap? = image.bitmap
    if (bitmap != null) {
        Image(bitmap, contentDescription = "注释图片：${image.path.substringAfterLast('/')}",
            modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp), contentScale = ContentScale.Fit)
    } else {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(8.dp),
        ) {
            Text("图片无法显示", Modifier.padding(16.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
