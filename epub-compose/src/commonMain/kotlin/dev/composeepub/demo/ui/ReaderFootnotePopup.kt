package dev.composeepub.demo.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import dev.composeepub.demo.epub.EpubFootnote
import dev.composeepub.demo.epub.EpubLinkKind
import dev.composeepub.demo.epub.EpubResolvedLink
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.engine.hitTestGalleryPage
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.position.ReaderPageHit

// 只在轻点时扩大图片和背景注标的热区，保留选字、定位和实际链接的精确命中。
internal fun ReaderSession.hitTestNoteTap(
    page: ReaderPage, chapter: Int, point: Offset, hitTest: (Offset) -> ReaderPageHit?,
): ReaderPageHit? {
    val direct = hitTest(point)
    if (page.images.isEmpty() && page.inlineBoxes.isEmpty() || direct != null &&
        (isFootnoteHit(direct, chapter) || documentTargetFromHit(direct, chapter) != null)
    ) return direct

    // 正文坐标已除以屏幕密度。相邻小图标热区重叠时取最近的可见注标。
    val radius = 22f
    var nearest = direct
    var best = radius * radius
    fun consider(rect: Rect, path: List<Int>?) {
        if (path == null || rect.isEmpty || rect.width > radius * 2 || rect.height > radius * 2) return
        val distance = (point - rect.center).getDistanceSquared()
        if (distance >= best) return
        val hit = hitTest(rect.center) ?: return
        if (hit.point.sourcePath != path || !isFootnoteHit(hit, chapter)) return
        nearest = hit
        best = distance
    }
    for (image in page.images) consider(image.contentRect, image.domPath)
    for (box in page.inlineBoxes) if (!box.hasContent) consider(box.rect, box.domPath)
    return nearest
}

internal data class ReaderFootnotePopup(
    val requestId: Int,
    val page: ReaderPage,
    val chapterIndex: Int,
    val navigationVersion: Int,
    val resolved: EpubResolvedLink,
    // 纯文字注释首次发布即已完整，无需再提交一次空的图片快照。
    val images: ReaderFootnoteImages? = if (resolved.footnote?.imagePaths?.isEmpty() == true)
        ReaderFootnoteImages(emptyList(), null) else null,
    val fonts: ReaderFootnoteFonts? = null,
)

/** 只随当前弹层持有准备者；已提交的绘制另取独立呈现租约。 */
internal class ReaderFootnoteImages(
    val values: List<ReaderFootnoteImage>,
    private val owner: ReaderImageOwnership.Lease?,
    val pendingPaths: List<String> = emptyList(),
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
        displayed: ReaderPage? = null,
    ) {
        job?.cancel()
        val request = ++sequence
        job = null
        val page = reader.currentPage
        val chapter = reader.currentChapterIndex
        val version = reader.navigationVersion
        val point = Offset((position.x - contentOrigin.x) / density, (position.y - contentOrigin.y) / density)
        val hit = if (enabled && turn.offset == 0f && page != null) {
            if (displayed == null || displayed === page) reader.hitTestNoteTap(page, chapter, point, reader::hitTestCurrentPage)
            else reader.hitTestNoteTap(displayed, chapter, point) { reader.hitTestGalleryPage(displayed, it) }
        } else null
        if (hit == null || page == null) {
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
            if (!preparePopup(hit, page, chapter, version, request)) {
                defaultTap(position, size, fullScreenNext, tapZones, openMenu)
            }
        }
    }

    private suspend fun preparePopup(
        hit: ReaderPageHit, page: ReaderPage, chapter: Int, version: Int, request: Int,
    ): Boolean {
        var pending: ReaderFootnoteFonts? = null
        var delivered = false
        try {
            val prepared = reader.prepareFootnoteFromHit(hit, page, chapter, version) { pending = it }
            currentCoroutineContext().ensureActive()
            if (!isCurrent(request, page, chapter, version, true)) return true
            if (prepared?.resolved?.footnote == null) return false
            replacePopup(ReaderFootnotePopup(request, page, chapter, version, prepared.resolved, fonts = prepared.fonts))
            delivered = true
            return true
        } finally { if (!delivered) pending?.close() }
    }

    private fun defaultTap(
        position: Offset,
        size: IntSize,
        fullScreenNext: Boolean,
        tapZones: ReaderTapZones?,
        openMenu: () -> Unit,
    ) {
        // 只镜像默认点击区，自定义九宫格按用户指定的位置生效。
        val reverse = reader.readsFromRight && (tapZones == null || tapZones == ReaderTapZones.Defaults)
        val x = if (reverse) 1f - position.x / size.width else position.x / size.width
        val action = tapZones?.actionAt(x, position.y / size.height)
            ?: when (readerTapRegion(x, position.y / size.height, fullScreenNext)) {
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
        if (previous?.fonts !== next?.fonts) previous?.fonts?.close()
    }

    suspend fun loadPopupImages() {
        val request = popup ?: return
        if (request.images != null) return
        loadReaderFootnoteImages(reader, request) { images ->
            if (popup?.requestId != request.requestId ||
                !isCurrent(request.requestId, request.page, request.chapterIndex, request.navigationVersion, true)) false
            else { replacePopup(request.copy(images = images)); true }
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

/** 两种纸面共用快照交接；加载owner只归本栈，各快照持有完成时的独立准备租约。 */
internal suspend fun loadReaderFootnoteImages(
    reader: ReaderSession,
    request: ReaderFootnotePopup,
    publish: (ReaderFootnoteImages) -> Boolean,
) {
    val footnote = request.resolved.footnote ?: return
    if (footnote.imagePaths.isEmpty()) return
    val paths = footnote.imagePaths.distinct()
    val completed = mutableMapOf<String, ReaderFootnoteImage>()
    val owner = reader.footnoteImageLease()
    fun deliver() {
        val next = ReaderFootnoteImages(paths.mapNotNull(completed::get),
            owner?.fork(ReaderImageOwnerKind.Preparing), paths.filterNot(completed::containsKey))
        var delivered = false
        try {
            if (!publish(next)) throw CancellationException("脚注所属页面已改变")
            delivered = true
        } finally { if (!delivered) next.close() }
    }
    try {
        reader.footnoteImageUpdates(footnote, request.page, request.chapterIndex, request.navigationVersion, owner).collect { image ->
            currentCoroutineContext().ensureActive()
            completed[image.path] = image
            deliver()
        }
    } finally { owner?.close() }
}

/** 只把字体、字号和文字颜色交给弹窗，保留书内子集字体的嵌套范围。 */
internal fun AnnotatedString.dialogText(): AnnotatedString {
    val stringAnnotations = getStringAnnotations(0, length)
    if (stringAnnotations.isEmpty()) return AnnotatedString(text, spanStyles.map { range ->
        val style = range.item
        AnnotatedString.Range(SpanStyle(color = style.color, fontSize = style.fontSize, fontFamily = style.fontFamily),
            range.start, range.end)
    })
    return buildAnnotatedString {
        append(text)
        spanStyles.forEach { range ->
            val style = range.item
            addStyle(SpanStyle(color = style.color, fontSize = style.fontSize, fontFamily = style.fontFamily),
                range.start, range.end)
        }
        stringAnnotations.forEach { range ->
            addStringAnnotation(range.tag, range.item, range.start, range.end)
        }
    }
}

private const val FootnoteInlineImageTag = "dev.composeepub.footnote.inline-image"
private const val FootnoteParagraphTag = "dev.composeepub.footnote.paragraph"

// 书内可能指定白字。仅在常规表面难以辨认时改用主题反色表面，不覆盖作者文字颜色。
internal fun useInverseNoteSurface(text: AnnotatedString?, surface: Color, inverse: Color): Boolean {
    val colors = text?.spanStyles?.mapNotNull { it.item.color.takeIf { color -> color.isSpecified } }.orEmpty()
    if (colors.isEmpty()) return false
    fun contrast(background: Color): Float {
        val base = background.luminance() + .05f
        return colors.minOf { color ->
            val ink = color.luminance() + .05f
            maxOf(base, ink) / minOf(base, ink)
        }
    }
    val normal = contrast(surface)
    return normal < 4.5f && contrast(inverse) > normal
}

@Composable
internal fun ReaderFootnoteDialog(
    footnote: EpubFootnote,
    images: ReaderFootnoteImages?,
    onClose: () -> Unit,
    fonts: ReaderFootnoteFonts? = null,
    fontResolver: FontFamily.Resolver? = null,
) {
    remember(images) { images?.presentingLease() }
    val presentingFonts = remember(fonts) { fonts?.presentingLease() }
    val title = when (footnote.kind) {
        EpubLinkKind.Endnote -> "尾注"
        else -> "脚注"
    }
    val projected = fonts?.text?.takeIf { presentingFonts != null }
        ?: footnote.displayContent?.let { projectReaderFootnoteText(it, { null }, {}) }
    val text = remember(projected) { projected?.dialogText() }
    Dialog(onDismissRequest = onClose) {
        CompositionLocalProvider(LocalFontFamilyResolver provides (fontResolver ?: LocalFontFamilyResolver.current)) {
            FootnoteDialogSurface(title, footnote, images, text, onClose)
        }
    }
}

@Composable
private fun FootnoteDialogSurface(
    title: String, footnote: EpubFootnote, images: ReaderFootnoteImages?, text: AnnotatedString?, onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val inverse = remember(text, colors) { useInverseNoteSurface(text, colors.surface, colors.inverseSurface) }
    Surface(
        modifier = Modifier.widthIn(max = 560.dp).heightIn(max = 640.dp).semantics { paneTitle = title },
        shape = RoundedCornerShape(20.dp),
        color = if (inverse) colors.inverseSurface else colors.surface,
        contentColor = if (inverse) colors.inverseOnSurface else colors.onSurface,
        tonalElevation = if (inverse) 0.dp else 6.dp,
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                TextButton(
                    onClick = onClose,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = if (inverse) colors.inversePrimary else colors.primary,
                    ),
                ) { Text("关闭") }
            }
            HorizontalDivider(Modifier.padding(top = 8.dp, bottom = 16.dp))
            FootnoteDialogBody(footnote, images, text)
        }
    }
}

@Composable
private fun ColumnScope.FootnoteDialogBody(
    footnote: EpubFootnote, images: ReaderFootnoteImages?, text: AnnotatedString?,
) {
    val paragraphRanges = text?.getStringAnnotations(FootnoteParagraphTag, 0, text.length).orEmpty()
    val inlinePaths = text?.getStringAnnotations(FootnoteInlineImageTag, 0, text.length).orEmpty()
        .mapNotNull { it.item.split(',', limit = 4).getOrNull(3) }.toSet()
    Column(
        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        if (text == null) {
            val displayText = footnote.displayText ?: footnote.text
            if (displayText.isNotBlank() || footnote.imagePaths.isEmpty()) {
                Text(displayText.ifBlank { "这条注释暂无内容" }, style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface)
            }
        } else {
            val paragraphs = footnote.displayContent?.paragraphs.orEmpty()
            if (paragraphRanges.size > 1) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    paragraphRanges.sortedBy { it.start }.forEach { range ->
                        FootnoteText(text.subSequence(range.start, range.end), images)
                    }
                }
            } else if (paragraphRanges.size == 1 || paragraphs.size <= 1) {
                FootnoteText(text, images)
            } else Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                var start = 0
                for (paragraph in paragraphs) {
                    val end = start + paragraph.runs.sumOf { it.text.length }
                    FootnoteText(text.subSequence(start, end), images)
                    // 只越过投影添加的段间分隔符，run 内的首尾及连续换行保留原样。
                    start = end + 1
                }
            }
        }
        for (path in footnote.imagePaths.distinct()) {
            if (path in inlinePaths) continue
            val image = images?.values?.firstOrNull { it.path == path }
            if (image != null) FootnoteImage(image) else Box(
                Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }
        }
    }
}

@Composable
private fun FootnoteText(text: AnnotatedString, images: ReaderFootnoteImages?) {
    val inlineContent = remember(text, images) { footnoteInlineContent(text, images) }
    Text(text, Modifier.fillMaxWidth(), inlineContent = inlineContent, style = MaterialTheme.typography.bodyLarge)
}

private fun footnoteInlineContent(
    text: AnnotatedString, images: ReaderFootnoteImages?,
): Map<String, InlineTextContent> {
    val annotations = text.getStringAnnotations(FootnoteInlineImageTag, 0, text.length)
    if (annotations.isEmpty()) return emptyMap()
    return annotations.mapNotNull { range ->
        val parts = range.item.split(',', limit = 4)
        if (parts.size < 4) return@mapNotNull null
        val width = parts[0].toFloatOrNull()?.takeIf { it > 0f } ?: return@mapNotNull null
        val height = parts[1].toFloatOrNull()?.takeIf { it > 0f } ?: return@mapNotNull null
        val alignment = runCatching { CssVerticalAlign.valueOf(parts[2]) }.getOrDefault(CssVerticalAlign.Baseline)
        val path = parts[3]
        val id = "reader-footnote-inline-${range.start}"
        id to InlineTextContent(
            Placeholder(width = width.sp, height = height.sp,
                placeholderVerticalAlign = alignment.placeholderVerticalAlign()),
        ) { FootnoteInlineImage(path, images) }
    }.toMap()
}

@Composable
private fun FootnoteInlineImage(path: String, images: ReaderFootnoteImages?) {
    val image = images?.values?.firstOrNull { it.path == path }
    val bitmap = image?.bitmap
    if (bitmap != null) {
        Image(bitmap, contentDescription = "注释图片：${path.substringAfterLast('/')}",
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit, filterQuality = FilterQuality.Medium)
    } else if (image != null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("!", style = MaterialTheme.typography.labelSmall)
        }
    } else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.fillMaxSize(0.75f), strokeWidth = 1.5.dp)
    }
}

private fun CssVerticalAlign.placeholderVerticalAlign(): PlaceholderVerticalAlign = when (this) {
    CssVerticalAlign.Middle -> PlaceholderVerticalAlign.TextCenter
    CssVerticalAlign.Top -> PlaceholderVerticalAlign.TextTop
    CssVerticalAlign.Bottom -> PlaceholderVerticalAlign.TextBottom
    else -> PlaceholderVerticalAlign.AboveBaseline
}

@Composable
private fun FootnoteImage(image: ReaderFootnoteImage) {
    val bitmap: ImageBitmap? = image.bitmap
    if (bitmap != null) {
        Image(bitmap, contentDescription = "注释图片：${image.path.substringAfterLast('/')}",
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).layout { measurable, constraints ->
                val width = constraints.maxWidth
                val height = (width.toDouble() * bitmap.height / bitmap.width).roundToInt()
                    .coerceIn(1, Constraints.Infinity - 1)
                // 仅按公开约束上界限制布局高度；Fit 缩放完整位图。
                val fitted = Constraints.fitPrioritizingWidth(width, width, height, height)
                val placeable = measurable.measure(fitted)
                layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
            }, contentScale = ContentScale.Fit, filterQuality = FilterQuality.Medium)
    } else {
        Text("图片加载失败", Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodySmall)
    }
}
