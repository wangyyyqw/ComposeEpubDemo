package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import dev.composeepub.demo.css.CssAlignItems
import dev.composeepub.demo.css.CssBleed
import dev.composeepub.demo.css.CssBoxSizing
import dev.composeepub.demo.css.CssClear
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssRatioBox
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssFlexDirection
import dev.composeepub.demo.css.CssJustifyContent
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.BLOCK_TREE_HIDDEN_TAGS
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.isFixedCover
import dev.composeepub.demo.css.isFixedIntroduction
import dev.composeepub.demo.css.isFullscreenDescription
import dev.composeepub.demo.css.isStandaloneGallery
import dev.composeepub.demo.css.standaloneOpeningBody
import dev.composeepub.demo.css.isRubyAnnotation
import dev.composeepub.demo.css.autoMargin
import dev.composeepub.demo.css.resolveBlockMargins
import dev.composeepub.demo.css.resolveBoxHeight
import dev.composeepub.demo.css.fitContentWidth
import dev.composeepub.demo.css.resolveBoxWidth
import dev.composeepub.demo.css.resolveContentWidth
import dev.composeepub.demo.css.overflow
import dev.composeepub.demo.css.clipOverflow
import dev.composeepub.demo.css.zIndex
import dev.composeepub.demo.css.hasCssToken
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubImageReference
import dev.composeepub.demo.epub.EpubImageMetadata
import dev.composeepub.demo.epub.EpubLayoutType
import dev.composeepub.demo.epub.resolveEpubImageForDisplay
import dev.composeepub.demo.position.ChapterCfiIndex

/** 测量和分页均使用 CSS 像素。视口或字体变化时重新调用。 */
fun paginateChapter(
    chapter: EpubChapter,
    styledRoot: StyledElement,
    viewportWidth: Int,
    viewportHeight: Int,
    textMeasurer: TextMeasurer,
    imageFor: (String) -> ImageBitmap?,
): List<ReaderPage> = paginateChapter(
    chapter, styledRoot, viewportWidth, viewportHeight, textMeasurer, imageFor = imageFor, fontFamilyFor = { null },
)

/**
 * [fontFamilyFor] 接收按作者声明排列的字体族列表。
 * [trimTextEdges] 回收页边普通文字的行距留白及页首正段距。
 */
fun paginateChapter(
    chapter: EpubChapter,
    styledRoot: StyledElement,
    viewportWidth: Int,
    viewportHeight: Int,
    textMeasurer: TextMeasurer,
    fontFamilyFor: (List<String>) -> FontFamily? = { null },
    trimTextEdges: Boolean = true,
    imageFor: (String) -> ImageBitmap? = { null },
): List<ReaderPage> = paginateChapterWithCancellation(
    chapter, styledRoot, viewportWidth, viewportHeight, textMeasurer, fontFamilyFor, trimTextEdges,
    checkCancellation = {}, imageFor = imageFor,
)

/**
 * 同步分页的协作取消入口；可选观察者只接收不会回退的新增封页及最终完成事件。
 * 单次原生测量仍需完成；段落、自然框、CJK 重测与注音在测量间及字符框遍历中协作取消。
 */
internal fun paginateChapterWithCancellation(
    chapter: EpubChapter,
    styledRoot: StyledElement,
    viewportWidth: Int,
    viewportHeight: Int,
    textMeasurer: TextMeasurer,
    fontFamilyFor: (List<String>) -> FontFamily? = { null },
    trimTextEdges: Boolean = true,
    checkCancellation: () -> Unit,
    onStablePages: ((List<ReaderPage>, Boolean) -> Unit)? = null,
    onPreparedFlowUsage: ((PreparedFlowUsage) -> Unit)? = null,
    imageFor: (String) -> ImageBitmap? = { null },
): List<ReaderPage> = paginateChapterWithImageMetadata(
    chapter, styledRoot, viewportWidth, viewportHeight, textMeasurer, fontFamilyFor, trimTextEdges,
    checkCancellation, onStablePages, onPreparedFlowUsage, imageFor = imageFor,
)

internal enum class ChapterLayoutContract { RawViewport, FrozenPublication }

/** 新元数据入口独立命名，保留旧内部位置参数及末尾图片 lambda 的源兼容。 */
internal fun paginateChapterWithImageMetadata(
    chapter: EpubChapter,
    styledRoot: StyledElement,
    viewportWidth: Int,
    viewportHeight: Int,
    textMeasurer: TextMeasurer,
    fontFamilyFor: (List<String>) -> FontFamily? = { null },
    trimTextEdges: Boolean = true,
    checkCancellation: () -> Unit,
    onStablePages: ((List<ReaderPage>, Boolean) -> Unit)? = null,
    onPreparedFlowUsage: ((PreparedFlowUsage) -> Unit)? = null,
    imageMetadataFor: (String) -> EpubImageMetadata? = { null },
    fullscreenVariant: FullscreenImageVariant? = null,
    paperBounds: Rect? = null,
    layoutContract: ChapterLayoutContract = ChapterLayoutContract.RawViewport,
    pageBreaks: TextPageBreaks? = null,
    paragraphCache: ParagraphLayoutCache? = null,
    paragraphFontKey: String = "",
    resume: ChapterResumeRequest? = null,
    onResumePoints: ((List<ChapterResumePoint>) -> Unit)? = null,
    imageFor: (String) -> ImageBitmap? = { null },
): List<ReaderPage> = kotlinx.coroutines.runBlocking {
    // 同步入口不安装让出回调，所有测量在调用线程内完成。
    paginateChapterCooperatively(chapter, styledRoot, viewportWidth, viewportHeight, textMeasurer,
        fontFamilyFor, trimTextEdges, checkCancellation, onStablePages, onPreparedFlowUsage, imageMetadataFor,
        fullscreenVariant, paperBounds, layoutContract, pageBreaks, paragraphCache, paragraphFontKey,
        resume, onResumePoints, imageFor = imageFor)
}

internal suspend fun paginateChapterCooperatively(
    chapter: EpubChapter,
    styledRoot: StyledElement,
    viewportWidth: Int,
    viewportHeight: Int,
    textMeasurer: TextMeasurer,
    fontFamilyFor: (List<String>) -> FontFamily?,
    trimTextEdges: Boolean = true,
    checkCancellation: () -> Unit,
    onStablePages: ((List<ReaderPage>, Boolean) -> Unit)?,
    onPreparedFlowUsage: ((PreparedFlowUsage) -> Unit)? = null,
    imageMetadataFor: (String) -> EpubImageMetadata?,
    fullscreenVariant: FullscreenImageVariant?,
    paperBounds: Rect?,
    layoutContract: ChapterLayoutContract,
    pageBreaks: TextPageBreaks?,
    paragraphCache: ParagraphLayoutCache?,
    paragraphFontKey: String,
    resume: ChapterResumeRequest?,
    onResumePoints: ((List<ChapterResumePoint>) -> Unit)?,
    checkpoint: (suspend () -> Unit)? = null,
    devicePixelRatio: Float = 1f,
    nestedCheckpoint: (suspend () -> Unit)? = null,
    safeTop: Float = 0f,
    imageFor: (String) -> ImageBitmap?,
): List<ReaderPage> {
    checkCancellation()
    if (viewportWidth <= 0 || viewportHeight <= 0) return emptyList()
    val cfi = ChapterCfiIndex(chapter)
    checkCancellation()
    val fullPageDecision = decideFullPageImage(chapter, styledRoot, viewportWidth.toFloat())
    if (resume != null && fullPageDecision != null) throw ChapterResumeRejected()
    val needsImageCheck = fullPageDecision?.needsImageCheck(viewportWidth.toFloat()) == true
    val useIntrinsicImageSize = (fullPageDecision == null || needsImageCheck) && chapter.layoutExtension.layout == EpubLayoutType.Reflow &&
        !chapter.spineProperties.fullScreen && !chapter.spineProperties.fitWindow
    // 仅普通正文启用原始尺寸；整页、显式 OPF 及漫画分支保持既有几何。
    val images = ChapterImages(chapter.path, viewportHeight.toFloat(), imageFor, {
        if (useIntrinsicImageSize) imageMetadataFor(it)?.intrinsicSize else null
    }, chapter.resourcePaths)
    if (fullPageDecision == null && useIntrinsicImageSize && !chapter.scanSequence) {
        val pages = chapter.consecutiveTitlePages(styledRoot, IntSize(viewportWidth, viewportHeight), images, cfi, checkCancellation)
        if (pages != null) {
            if (resume != null) throw ChapterResumeRejected()
            checkCancellation()
            onStablePages?.invoke(pages, true)
            return pages
        }
    }
    if (fullPageDecision != null) {
        checkCancellation()
        val sourcePath = fullPageDecision.image.sourcePath
        val imageCfi = sourcePath?.let { cfi.pointAt(it) }
        val attributes = fullPageDecision.image.attributes
        val source = attributes["src"] ?: attributes["xlink:href"] ?: attributes["href"] ?: attributes["data"]
        val originalReference = source?.let { resolveEpubImageForDisplay(chapter.path, it, chapter.resourcePaths) }
        val originalFacts = originalReference?.key?.let(imageMetadataFor)
        val variant = fullscreenVariant?.takeIf {
            it == fullscreenImageVariant(chapter, fullPageDecision, it.originalPath, IntSize(viewportWidth, viewportHeight), paperBounds)
        }
        val selected = variant?.select { key ->
            checkCancellation()
            imageMetadataFor(key)?.takeIf { it.matchesArchiveKey(key) }?.intrinsicSize
        }
        // 整页几何由视口决定，复用来源键和位图缓存，跳过普通正文的尺寸计算。
        val preferred = selected?.takeIf { originalFacts?.entryExists == true || it != variant?.originalPath }
            ?.trim() ?: originalReference?.key
        // 窄屏图可能只有文件头可读。只回退到已通过资源读取和解码的原图，路径与绘制位图同步切换。
        fun usableBitmap(path: String) = images.load(path)?.takeIf { it.width > 0 && it.height > 0 }
        val primary = preferred?.let(::usableBitmap)
        val fallback = if (primary == null && variant != null && preferred != variant.originalPath &&
            originalFacts?.entryExists == true
        ) usableBitmap(variant.originalPath) else null
        val resourcePath = if (fallback != null) variant?.originalPath else preferred
        val bitmap = primary ?: fallback
        checkCancellation()
        val fixedImageMissing = fullPageDecision.mode == FullPageImageDecisionMode.FixedLayout &&
            (originalReference !is EpubImageReference.Archive || resourcePath == null || when (originalFacts?.entryExists) {
                true -> false
                false -> true
                null -> bitmap == null
            })
        val selectedVariant = primary != null && variant != null && preferred != variant.originalPath
        val size = originalFacts?.intrinsicSize ?: bitmap?.let { IntSize(it.width, it.height) }
        val titlePage = !selectedVariant && fullPageDecision.titlePageCandidate && size?.isTitlePageSize() == true
        val headingCover = fullPageDecision.matchesHeadingCover(size, chapter.spineIndex)
        if (!fixedImageMissing && (!needsImageCheck || selectedVariant || titlePage || headingCover)) {
            val display = fullPageDecision.forArtwork(chapter, resourcePath, size,
                IntSize(viewportWidth, viewportHeight).pageAspect(paperBounds), fallback != null)
            val geometry = if (bitmap != null) {
                fullPageImageGeometry(bitmap.width, bitmap.height, viewportWidth, viewportHeight, display)
            } else {
                FullPageImageGeometry(Rect(0f, 0f, viewportWidth.toFloat(), viewportHeight.toFloat()))
            }
            val image = ReaderImage(
                anchorOffset = 0, domPath = sourcePath, cfi = imageCfi, resourcePath = resourcePath,
                rect = geometry.rect, bitmap = bitmap, drawRect = geometry.drawRect, drawMissingPlaceholder = false,
                fullPagePaint = ReaderFullPageImagePaint(display.contain, display.horizontalAlignment, display.fill, display.floating, titlePage),
            )
            val page = chapter.artworkPage(styledRoot, IntSize(viewportWidth, viewportHeight), image)
            checkCancellation()
            onStablePages?.invoke(listOf(page), true)
            return listOf(page)
        }
    }
    val standalone = if (chapter.layoutExtension.isFixedLike) null else styledRoot.standaloneOpeningBody(viewportHeight.toFloat())
    val styledFlow = if (standalone == null && layoutContract == ChapterLayoutContract.FrozenPublication) {
        applyProseSpacingDefaults(styledRoot, checkCancellation)
    } else styledRoot
    val background = styledFlow.authorPageBackgroundRoot(checkCancellation)
    val openingBody = standalone ?: background?.takeIf {
        !chapter.layoutExtension.isFixedLike && it.isFullscreenDescription(viewportHeight.toFloat())
    }
    val openingPaper = paperBounds?.takeIf {
        !it.isEmpty && (openingBody != null || background?.isVolumeOpening() == true)
    }
    val flowRoot = when {
        openingBody != null && openingPaper != null -> styledFlow.fitOpeningBody(openingBody, openingPaper.width, safeTop)
        chapter.layoutExtension.isFixedLike -> styledFlow
        else -> styledFlow.fitPageFrame(viewportWidth.toFloat(), viewportHeight.toFloat())
    }
    val resumeOffset = if (resume == null) 0 else {
        (resumeBlock(flowRoot, resume) ?: throw ChapterResumeRejected()).sourceOffset
    }
    val backgroundRoot = if (flowRoot === styledFlow) background else flowRoot.authorPageBackgroundRoot(checkCancellation)
    val backgroundImage = backgroundRoot?.style?.takeIf { it.visibility == CssVisibility.Visible }
        ?.let(images::pageBackgroundImage)
    val hasFloatFlow = flowRoot.hasFloatFlow(checkCancellation)
    val trimFlowTextEdges = trimTextEdges && !hasFloatFlow && !styledFlow.isStandaloneGallery()
    val pageWidth = openingPaper?.width?.roundToInt() ?: viewportWidth
    val pageHeight = openingPaper?.height?.roundToInt() ?: viewportHeight
    val pages = PageComposer(chapter, pageWidth, pageHeight, cfi, trimFlowTextEdges,
        backgroundRoot?.style?.backgroundColor?.let { Color(it.toInt()) },
        backgroundRoot?.style?.readerBackgroundGradient(), backgroundImage, backgroundRoot?.style?.opacity ?: 1f,
        checkCancellation, onStablePages, backgroundImageFor = images::backgroundImage,
        borderImageFor = images::borderImage,
        preserveScrollViewport = fullPageDecision?.mode == FullPageImageDecisionMode.FixedLayout ||
            chapter.layoutExtension.isFixedLike || chapter.spineProperties.fullScreen || chapter.spineProperties.fitWindow,
        preservePageStartMargin = trimTextEdges || hasFloatFlow, layoutContract = layoutContract, pageBreaks = pageBreaks,
        initialOffset = resumeOffset, excludedPointerPaths = styledRoot.excludedPointerPaths, openingPaper = openingPaper)
    // 非整数密度下保留整纸的亚像素尺寸，避免遮罩在屏幕末行露底。
    val canvas = openingPaper.takeIf { openingBody != null }
    val height = canvas?.height ?: pageHeight.toFloat()
    val rootBox = FlowBox(0f, canvas?.width ?: pageWidth.toFloat(), height, trimFlowTextEdges, definiteHeight = height)
    val prepared = PreparedChapterFlow(flowRoot, pages, checkCancellation, onPreparedFlowUsage,
        initialOffset = resumeOffset, layoutContract = layoutContract)
    // 画廊、定位块和栏内子布局共享计数，避免每个子块都争用调度锁。
    var nestedBlocksSinceYield = 0
    val nestedYield = nestedCheckpoint?.let { callback ->
        suspend {
            nestedBlocksSinceYield++
            if (nestedBlocksSinceYield >= 8) {
                nestedBlocksSinceYield = 0
                callback()
            }
        }
    }
    var failure: Throwable? = null
    try {
        ChapterFlow(
            chapter, prepared, ParagraphLayout(textMeasurer, cfi, fontFamilyFor, checkCancellation,
                projectRuns = layoutContract == ChapterLayoutContract.FrozenPublication, layoutCache = paragraphCache,
                cacheFontKey = paragraphFontKey, documentRoot = chapter.root,
                devicePixelRatio = if (layoutContract == ChapterLayoutContract.FrozenPublication) devicePixelRatio else 1f), images,
            ListMarkerLayout(textMeasurer, fontFamilyFor),
            checkCancellation, backgroundRoot, cfi, pageWidth, pageHeight, trimFlowTextEdges,
            layoutContract = layoutContract, paper = paperBounds ?: Rect(0f, 0f, rootBox.width, rootBox.height),
            cover = flowRoot.coverSurface(), resumePath = resume?.path, checkpoint = checkpoint,
            nestedCheckpoint = nestedYield,
        )
            .block(flowRoot, rootBox)
        prepared.finish()
        val result = pages.finish()
        if (resume == null) onResumePoints?.invoke(resumePointsFor(flowRoot, result))
        return result
    } catch (error: Throwable) {
        failure = error
        throw error
    } finally {
        try { prepared.clear() } catch (error: Throwable) { if (failure == null) throw error }
    }
}

private fun IntSize.isTitlePageSize() = width >= 600 && height >= 600 && width.toDouble() / height in .5.. .9

/** 使用实际图片尺寸，不以文件名或下载地址判定。任一张无法确认时，整章仍交给普通文流。 */
private fun EpubChapter.consecutiveTitlePages(
    root: StyledElement, viewport: IntSize, images: ChapterImages, cfi: ChapterCfiIndex, checkCancellation: () -> Unit,
): List<ReaderPage>? {
    val nodes = root.consecutiveTitleImages(viewport.width.toFloat(), checkCancellation) ?: return null
    val box = FlowBox(0f, viewport.width.toFloat(), viewport.height.toFloat(), false)
    return nodes.map { node ->
        checkCancellation()
        val source = images.resolve(node, box)
        val size = source.intrinsicSize ?: return null
        if (!IntSize(size.width.toInt(), size.height.toInt()).isTitlePageSize()) return null
        val path = node.sourcePath ?: return null
        val left = (box.width - source.size.width) / 2f
        val top = (box.height - source.size.height) / 2f
        val image = ReaderImage(
            anchorOffset = 0, domPath = path, cfi = cfi.pointAt(path), resourcePath = source.path,
            rect = Rect(left, top, left + source.size.width, top + source.size.height), bitmap = source.bitmap,
            drawMissingPlaceholder = false,
            fullPagePaint = ReaderFullPageImagePaint(true, FullPageImageAlignment.Center, titlePage = true),
        )
        artworkPage(root, viewport, image)
    }
}

private fun EpubChapter.artworkPage(root: StyledElement, viewport: IntSize, image: ReaderImage) = ReaderPage(
    spineIndex = spineIndex, chapterPath = path, viewportWidth = viewport.width, viewportHeight = viewport.height,
    firstOffset = 0, endOffset = 0, sourceText = "", firstCfi = image.cfi, endCfi = image.cfi,
    // 整页图在滚动布局中同样保留视口高度，短图的可见区域由绘制阶段按整纸计算。
    preserveScrollViewport = true, lines = emptyList(), images = listOf(image),
    backgrounds = emptyList(), textSlices = emptyList(),
).withPointerExclusions(root.excludedPointerPaths)

private fun StyledElement.fitOpeningBody(body: StyledElement, paperWidth: Float, safeTop: Float): StyledElement {
    val style = body.style
    val resized = when {
        // 100vh 已按版心换算为像素。让居中简介和百分比遮罩改用整纸高度。
        style.display == CssDisplay.Flex -> body.copy(style = style.copy(minHeight = CssLength(100f, CssLengthUnit.Percent)))
        body.isFixedIntroduction() -> body.withIntroductionLines()
        else -> {
            // 固定底图仍覆盖整纸。安全区放在制作卡片的外层，保留作者的上外边距和命中坐标。
            val top = if (safeTop > 0f && style.isFixedCover()) {
                CssLength(style.padding.top.resolve(paperWidth) + safeTop)
            } else style.padding.top
            // 卡片已有底部内边距，外层页尾空白不足时不能把末行挤到下一页。
            body.copy(style = style.copy(padding = style.padding.copy(top = top, bottom = CssLength(0f))))
        }
    }
    return if (this === body) resized else copy(children = children.map { if (it === body) resized else it })
}

/** 保留装饰图父行和换行后的空行内盒，不向原文插入空格或换行。 */
private fun StyledElement.withIntroductionLines() = copy(children = children.map { block ->
    when {
        block !is StyledElement || block.style.display == CssDisplay.None -> block
        block.tag == "div" && block.style.height == null && block.style.minHeight == null -> {
            val height = block.style.lineHeight ?: return@map block
            block.copy(style = block.style.copy(minHeight = CssLength(height)))
        }
        block.tag in HEADINGS -> block.copy(children = block.children.map { child ->
            if (child is StyledElement && child.tag != "br" && child.style.display == CssDisplay.Inline &&
                child.style.padding.left.value + child.style.padding.right.value > 0f
            ) child.copy(style = child.style.copy(display = CssDisplay.InlineBlock)) else child
        })
        else -> block
    }
})

/** 在折叠外边距前重排独占正文的超宽居中页面框，让百分比按实际宽度计算，高度随内容变化。 */
private fun StyledElement.fitPageFrame(viewport: Float, height: Float): StyledElement {
    val body = children.firstOrNull { it is StyledElement && it.tag == "body" } as? StyledElement ?: return this
    // 扉页常用纯空格段落作留白，只在判断外框是否独占正文时跳过它。
    var hasSpacer = false
    val frame = body.children.singleOrNull { child ->
        when {
            child is StyledText -> child.text.isNotBlank()
            child is StyledElement && child.tag == "p" &&
                (child.children.singleOrNull() as? StyledText)?.text?.isBlank() == true -> {
                hasSpacer = true
                false
            }
            else -> true
        }
    } as? StyledElement ?: return this
    val css = frame.style
    val width = css.width ?: return this
    if (css.display != CssDisplay.Block || css.position != CssPosition.Static || css.float != CssFloat.None ||
        css.writingMode != CssWritingMode.HorizontalTb || frame.isImage() ||
        css.margin.left != autoMargin || css.margin.right != autoMargin ||
        width.unit != CssLengthUnit.Px || css.height?.unit != CssLengthUnit.Px) return this
    val tooWide = width.value > body.style.resolveBoxWidth(style.resolveBoxWidth(viewport))
    if (!tooWide && (!hasSpacer || css.height.value < height)) return this
    val resized = frame.copy(style = css.copy(width = width.takeUnless { tooWide }, height = null))
    val content = body.copy(children = body.children.map { if (it === frame) resized else it })
    return copy(children = children.map { if (it === body) content else it })
}

/** 窄版已为整屏重新构图。跨页与交互页仍按作者指定方向裁切。 */
private fun FullPageImageDecision.forArtwork(
    chapter: EpubChapter, path: String?, originalSize: IntSize?, pageAspect: Double, fallback: Boolean,
): FullPageImageDecision {
    val flags = chapter.spineProperties
    val slim = path?.substringBeforeLast('.')?.endsWith("~slim", true) == true
    if (slim && (cover || automaticVariant || flags.fullScreen) && !flags.fitWindow &&
        !flags.spreadLeft && !flags.spreadRight && !flags.interactiveFullScreen
    ) return copy(contain = false, fill = true)
    if (cover && originalSize != null) {
        val floating = retainedFraction(originalSize.width.toDouble() / originalSize.height, pageAspect) < .92
        return copy(contain = floating || !flags.fullScreen, floating = floating)
    }
    return if (fallback) copy(contain = true, horizontalAlignment = FullPageImageAlignment.Center) else this
}

private fun fullPageImageGeometry(
    imageWidth: Int,
    imageHeight: Int,
    viewportWidth: Int,
    viewportHeight: Int,
    decision: FullPageImageDecision,
): FullPageImageGeometry {
    val viewport = Rect(0f, 0f, viewportWidth.toFloat(), viewportHeight.toFloat())
    if (decision.fill) return FullPageImageGeometry(viewport)
    if (!decision.contain) {
        val scale = maxOf(viewportWidth.toFloat() / imageWidth, viewportHeight.toFloat() / imageHeight)
        val width = imageWidth * scale
        val height = imageHeight * scale
        val left = when (decision.horizontalAlignment) {
            FullPageImageAlignment.Left -> 0f
            FullPageImageAlignment.Center -> (viewportWidth - width) / 2f
            FullPageImageAlignment.Right -> viewportWidth - width
        }
        val top = (viewportHeight - height) / 2f
        return FullPageImageGeometry(viewport, Rect(left, top, left + width, top + height))
    }

    val scale = minOf(viewportWidth.toFloat() / imageWidth, viewportHeight.toFloat() / imageHeight) *
        if (decision.floating) .85f else 1f
    val width = imageWidth * scale
    val height = imageHeight * scale
    val left = (viewportWidth - width) / 2f
    val top = (viewportHeight - height) / 2f
    return FullPageImageGeometry(Rect(left, top, left + width, top + height))
}

private data class FullPageImageGeometry(val rect: Rect, val drawRect: Rect? = null)

internal data class FlowBox(val left: Float, val width: Float, val height: Float, val trimTextEdges: Boolean,
    val paintBackground: UInt? = null, val ancestorExtent: Float = 0f,
    /** 直接包含块的确定内容高；auto 中间盒切断祖先高度链。 */
    val definiteHeight: Float? = null, val allowsTextFloat: Boolean = true,
    /** 原最近扁平祖先背景；透明值仍有效，不与其它作者背景合成。 */
    val rootDecorationBackground: UInt? = null,
    val imageBleed: CssBleed = noBleed,
    val bodyMarginLeft: Float = 0f, val bodyMarginRight: Float = 0f,
    val centerVerticalText: Boolean = false,
    /** 当前分页器内已经由祖先占用的上下内边距及边框。 */
    val pageInsets: Float = 0f,
    val fittedPanel: Boolean = false)

private class ChapterFlow(
    private val chapter: EpubChapter,
    private val prepared: PreparedChapterFlow,
    private val paragraphs: ParagraphLayout,
    private val images: ChapterImages,
    private val markers: ListMarkerLayout,
    private val checkCancellation: () -> Unit,
    private val backgroundRoot: StyledElement?,
    private val cfi: ChapterCfiIndex,
    private val viewportWidth: Int,
    private val viewportHeight: Int,
    private val trimTextEdges: Boolean,
    inheritedTextDecorations: InlineDecoration? = null,
    private val layoutContract: ChapterLayoutContract = ChapterLayoutContract.RawViewport,
    private val paper: Rect = Rect(0f, 0f, viewportWidth.toFloat(), viewportHeight.toFloat()),
    private val cover: StyledElement? = null,
    private val resumePath: List<Int>? = null,
    private val nestedCheckpoint: (suspend () -> Unit)? = null,
    // 根布局显式传入稳定页检查，隔离布局只继承局部块计数，不发布外层页面。
    private val checkpoint: (suspend () -> Unit)? = nestedCheckpoint,
) {
    private var decorations = inheritedTextDecorations
    private val tables = TableLayout(paragraphs, images, checkCancellation, viewportHeight)
    private val flexes = FlexLayout(paragraphs, images, checkCancellation, viewportHeight) { node, box, offset, height, insets ->
        nestedPages(node, box, offset, height, insets)
    }
    private val multicols = MulticolLayout(paragraphs, images, checkCancellation) { node, box, offset ->
        nestedPages(node, box, offset)
    }
    private val lists = mutableListOf<ListMarkerContext>()
    private var pendingMarker: PendingMarker? = null
    private class PendingMarker(val context: ListMarkerContext, val owner: StyledElement, var consumed: Boolean = false)
    private val collapsedTopNodes = mutableListOf<StyledElement>()

    private fun isTopCollapsed(node: StyledElement): Boolean = collapsedTopNodes.any { it === node }

    /** 首个普通流块的上外边距与祖先折叠；浮动、绝对定位和只含空白的文本不阻断折叠。 */
    private fun planTopMarginCollapse(node: StyledElement, width: Float): Float {
        val consumed = isTopCollapsed(node)
        val own = node.style.margin.top.resolve(width)
        if (consumed || own < 0f) return if (consumed) 0f else own
        val chain = mutableListOf<StyledElement>()
        val childMargin = firstInFlowTopMargin(node, width, chain)
        if (childMargin != null) chain.forEach { if (!isTopCollapsed(it)) collapsedTopNodes += it }
        return collapseTopMargins(own, childMargin)
    }

    /** 正外边距取大、负外边距取小，异号相加；与 CSS 折叠结果一致。 */
    private fun collapseTopMargins(first: Float, second: Float?): Float = when {
        second == null -> first
        first >= 0f && second >= 0f -> maxOf(first, second)
        first <= 0f && second <= 0f -> minOf(first, second)
        else -> first + second
    }

    /** 沿首个子块链求折叠后的正上外边距；遇到边框、内边距、BFC 或行内内容停止。 */
    private fun firstInFlowTopMargin(node: StyledElement, width: Float, chain: MutableList<StyledElement>): Float? {
        val style = node.style
        if (style.display != CssDisplay.Block && style.display != CssDisplay.ListItem) return null
        if (style.float != CssFloat.None || style.position == CssPosition.Absolute || style.position == CssPosition.Fixed) return null
        if (style.clipOverflow || style.border.top.effectiveWidth > 0f || style.padding.top.resolve(width) > 0f) return null
        var child: StyledElement? = null
        for (candidate in node.children) {
            when (candidate) {
                is StyledText -> if (candidate.text.any { !it.isWhitespace() }) return null
                is StyledElement -> {
                    val candidateStyle = candidate.style
                    if (candidateStyle.display == CssDisplay.None) continue
                    if (candidateStyle.float != CssFloat.None || candidateStyle.position == CssPosition.Absolute ||
                        candidateStyle.position == CssPosition.Fixed) continue
                    if (candidateStyle.display != CssDisplay.Block && candidateStyle.display != CssDisplay.ListItem) return null
                    child = candidate
                    break
                }
            }
        }
        val target = child ?: return null
        if (target.style.clear != CssClear.None) return null
        val childWidth = style.resolveBoxWidth(width)
        val own = target.style.margin.top.resolve(childWidth)
        if (own < 0f) return null
        val nextChain = mutableListOf<StyledElement>()
        val deeper = firstInFlowTopMargin(target, childWidth, nextChain)
        chain += target
        chain += nextChain
        return collapseTopMargins(own, deeper)
    }

    suspend fun block(
        node: StyledElement,
        parent: FlowBox,
        promoted: Boolean = false,
        allowTextFloat: Boolean = false,
    ) {
        checkCancellation()
        val style = node.style
        if (style.display == CssDisplay.None || node.tag in BLOCK_TREE_HIDDEN_TAGS) return
        val previousDecorations = decorations
        val list = if (node.tag == "ul" || node.tag == "ol") ListMarkerContext(node.tag == "ol", lists.size).also { lists += it } else null
        val previousMarker = pendingMarker
        if (list != null) pendingMarker = null
        if (node.tag == "li") lists.lastOrNull()?.let { pendingMarker = PendingMarker(it, node) }
        decorations = paragraphs.decorations(style, previousDecorations)
        if (style.breakBefore) prepared.breakPage()
        placeBlock(node.fitPageHeading(parent).fitDecorativeFrame(parent.width), parent, promoted, allowTextFloat)
        if (style.breakAfter) prepared.breakPage()
        checkpoint?.invoke()
        decorations = previousDecorations
        pendingMarker = previousMarker
        if (list != null) lists.removeAt(lists.lastIndex)
    }

    private class BleedingImage(val parent: FlowBox, val image: ResolvedImage, val edges: CssBleed)

    private fun projectImage(node: StyledElement, box: FlowBox, requested: CssBleed): BleedingImage {
        // 图片贴满正文即可向纸边出血。只抵消 body 的正外边距，保留局部容器的缩进。
        fun imageEdges(start: Float, width: Float) = requested.atSides(
            start - box.bodyMarginLeft.coerceAtLeast(0f),
            start + width + box.bodyMarginRight.coerceAtLeast(0f), viewportWidth,
        )
        var measured: ResolvedImage? = null
        val edges = when {
            requested == allEdges -> requested
            // 明确占满正文的图沿用整纸约束计算 max-width。
            node.style.width?.resolve(box.width) == box.width ->
                imageEdges(box.left, box.width)
            else -> {
                measured = images.resolve(node, box)
                val natural = BlockBox(node, box, measured, false)
                imageEdges(natural.borderLeft, natural.borderWidth)
            }
        }
        val left = if (edges.left) paper.left else box.left
        val right = if (edges.right) paper.right else box.left + box.width
        val parent = if (edges.left || edges.right) box.copy(left = left, width = right - left) else box
        val image = when {
            measured == null -> images.resolve(node, parent)
            parent.width == box.width || measured.size == Size.Zero -> measured
            else -> measured.copy(size = images.imageSize(node.style, parent, measured.intrinsicSize))
        }
        return BleedingImage(parent, image, edges)
    }

    /** 流式阅读时只收紧超宽居中框的内容区，保留作者的内边距、边框和最小宽度。 */
    private fun CssStyle.fittedPanelWidth(available: Float): Float? {
        if (display != CssDisplay.Block || width == null || !usesReaderStyle || chapter.layoutExtension.isFixedLike ||
            position != CssPosition.Static || float != CssFloat.None || writingMode != CssWritingMode.HorizontalTb ||
            boxSizing != CssBoxSizing.ContentBox || margin.left != autoMargin || margin.right != autoMargin ||
            clipOverflow || borderImage != null) return null
        val inset = padding.left.resolve(available) + padding.right.resolve(available) + border.horizontal
        if (inset <= 0f || inset >= available || resolveBoxWidth(available) + inset <= available) return null
        return copy(width = null).resolveBoxWidth(available)
    }

    private fun StyledElement.fitDecorativeFrame(available: Float): StyledElement {
        if (style.borderImage == null || this === backgroundRoot || style.display != CssDisplay.Block ||
            style.position != CssPosition.Static || style.float != CssFloat.None || isImage() ||
            style.writingMode != CssWritingMode.HorizontalTb || style.boxSizing != CssBoxSizing.ContentBox ||
            style.width?.unit != CssLengthUnit.Px || style.margin.left != autoMargin || style.margin.right != autoMargin
        ) return this
        val border = style.border
        val room = available - style.padding.left.resolve(available) - style.padding.right.resolve(available)
        val remaining = room - style.resolveBoxWidth(available)
        if (border.horizontal <= 0f || remaining >= border.horizontal) return this

        // 四边同比收窄以保持九宫格角图比例。连正文都放不下时，保留一像素边线并让文字换行。
        val target = if (remaining > 0f) remaining else minOf(2f, border.horizontal, room.coerceAtLeast(0f))
        val scale = target / border.horizontal
        val fitted = border.copy(
            top = border.top.copy(width = border.top.width * scale),
            right = border.right.copy(width = border.right.width * scale),
            bottom = border.bottom.copy(width = border.bottom.width * scale),
            left = border.left.copy(width = border.left.width * scale),
        )
        return copy(style = style.copy(border = fitted, width = style.width.takeIf { remaining > 0f }))
    }

    /** 整屏弹性卷名的上下内缩计入页高。块盒与弹性布局共用内容高度，横向盒模型保持不变。 */
    private fun StyledElement.fitPageHeading(parent: FlowBox): StyledElement {
        if (style.display != CssDisplay.Flex || tag !in HEADINGS || style.writingMode != CssWritingMode.HorizontalTb ||
            style.boxSizing != CssBoxSizing.ContentBox ||
            parent.height != viewportHeight.toFloat() || style.height?.resolve(parent.height) != parent.height
        ) return this
        val inset = style.padding.top.resolve(parent.width) + style.padding.bottom.resolve(parent.width) + style.border.vertical
        if (inset <= 0f) return this
        return copy(style = style.copy(height = CssLength((parent.height - inset).coerceAtLeast(0f))))
    }

    private suspend fun placeBlock(node: StyledElement, containing: FlowBox, promoted: Boolean, allowTextFloat: Boolean) {
        val style = node.style
        val isImage = node.isImage()
        val requested = if (isImage) node.imageBleed(containing.imageBleed) else style.bleed
        val projection = if (isImage && (requested.left || requested.right)) projectImage(node, containing, requested) else null
        val parent = projection?.parent ?: containing
        val bleed = projection?.edges ?: requested
        // 冻结竖排从 body 构流；html 只提供继承样式，不再叠加一层页面内缩。
        if (node.tag == "html" && node.sourcePath?.isEmpty() == true && style.writingMode != CssWritingMode.HorizontalTb) {
            val flow = BlockContent(node, parent)
            node.children.forEach { flow.visit(it, node, null) }
            flow.flush()
            return
        }
        val image = if (isImage) projection?.image ?: images.resolve(node, parent) else null
        if (style.float != CssFloat.None && image != null && image.size.width > 0f && image.size.height > 0f) {
            prepared.floatImage(node, image, parent)
            return
        }
        if (allowTextFloat && style.float != CssFloat.None && prepareTextFloat(node, parent)) return
        val collapsed = planTopMarginCollapse(node, parent.width)
        val panelWidth = if (image == null) style.fittedPanelWidth(parent.width) else null
        val fitWidth = if ((style.width == fitContentWidth || style.maxWidth == fitContentWidth) &&
            image == null && style.display == CssDisplay.Block &&
            style.writingMode == CssWritingMode.HorizontalTb && node.hasOnlyTextFloatInlines(checkCancellation)
        ) measureFitWidth(node, parent) else panelWidth
        val box = BlockBox(node, parent, image, node === backgroundRoot, fitWidth, promoted, collapsed)
        val gallery = node.isDuokanGallery() && node.isGalleryRetainedContainer(promoted)
        val multicol = if (gallery) null else when (style.display) {
            CssDisplay.Table, CssDisplay.Flex -> null
            else -> multicols.measure(node, box.content, prepared.offset)
        }
        val verticalTitle = box.content.height == viewportHeight.toFloat() && node.isCenteredVerticalText()
        val table = if (gallery || verticalTitle) null else when (style.display) {
            CssDisplay.Table -> tables.measure(node, box.content, prepared.offset, parent.fittedPanel)
            CssDisplay.Flex -> flexes.measure(node, box.content, prepared.offset, parent.width)
            else -> null
        }
        val activeBox = if (table != null && table.width != box.content.width) {
            // 表格和弹性布局的测量结果已是内容宽，内边距由 BlockBox 统一计入。
            BlockBox(node, parent, image, node === backgroundRoot, table.width, promoted, topMargin = collapsed)
        } else if (table == null && node.isEllipsePanel()) {
            fitEllipsePanel(node, box, parent) ?: box
        } else {
            box
        }
        val band = pageBand(node, activeBox, bleed)
        val preparedGallery = if (gallery) prepareGallery(node, activeBox.content, parent) else null
        if (gallery && preparedGallery == null) return
        // 正式竖排把 body 当页面根：保留水平盒与 inset，纵向留白交给页级路径。
        val pageRootVerticalBody = layoutContract == ChapterLayoutContract.FrozenPublication &&
            node.tag == "body" && style.writingMode != CssWritingMode.HorizontalTb
        val marginTop = if (pageRootVerticalBody) 0f else activeBox.margin.top.resolve(parent.width)
        val marginBottom = if (pageRootVerticalBody) 0f else activeBox.margin.bottom.resolve(parent.width)
        prepared.block(PreparedBox(node, band, activeBox.insetTop, activeBox.insetBottom, activeBox::resolveHeight, promoted,
            marginTop, marginBottom, initialHasBlockChild = gallery)) {
            if (preparedGallery != null) {
                prepared.gallery(preparedGallery)
            } else if (multicol != null) {
                prepared.multicol(multicol, activeBox.content)
            } else if (table != null) {
                prepared.table(table, activeBox.content)
            } else if (image != null) {
                val layoutWidth = if (style.position == CssPosition.Absolute || style.position == CssPosition.Fixed) {
                    image.size.width
                } else viewportWidth.toFloat()
                prepared.image(node, image, activeBox.content, layoutWidth)
            } else if (verticalTitle) {
                // 满页标题的上下内缩放在本页内。竖排列长与实际占高共用同一内容高度。
                val extent = (viewportHeight - activeBox.insetTop - activeBox.insetBottom).coerceAtLeast(0f)
                content(node, activeBox.content.copy(height = extent, centerVerticalText = true))
            } else {
                val childBox = openingBannerBox(node, activeBox.content)
                content(node.centeredFlexFallback(), if (panelWidth != null) childBox.copy(fittedPanel = true) else childBox)
            }
        }
    }

    private fun pageBand(node: StyledElement, activeBox: BlockBox, bleed: CssBleed): PageBand {
        val style = node.style
        val visible = style.visibility == CssVisibility.Visible
        return PageBand(
            style.backgroundColor?.takeIf { visible && node !== backgroundRoot }?.let { Color(it.toInt()) },
            style.readerBackgroundGradient()?.takeIf { visible && node !== backgroundRoot },
            if (visible && node !== backgroundRoot) images.backgroundImage(style) else null,
            activeBox.borderLeft, activeBox.borderWidth, style.border.takeIf { visible },
            images.borderImage(style)?.takeIf { visible }, style.opacity, style.clipPath,
            style.filters, style.transforms, style.transformOriginX, style.transformOriginY,
            Rect(activeBox.borderLeft, 0f, activeBox.borderLeft + activeBox.borderWidth, 0f),
            style.padding, activeBox.margin,
            backdropFilters = style.backdropFilters,
            mixBlendMode = style.mixBlendMode,
            backgroundBox = style.readerBackgroundBox(),
            bleed = bleed, cover = node === cover, paper = paper, zIndex = style.zIndex,
            openingHeading = prepared.offset == 0 && node.tag in HEADINGS && !style.hasDeclaredBleed &&
                style.position == CssPosition.Static && style.float == CssFloat.None,
            overflow = style.overflow, relativeOffset = activeBox.relativeOffset,
            backgroundBleed = if (activeBox.coversPageViewport) allEdges else bleed,
        )
    }

    // 章首单图三边贴屏时，单侧自动外边距只负责对齐。对称缩进和正文仍按原盒排版。
    private fun openingBannerBox(node: StyledElement, box: FlowBox): FlowBox {
        val style = node.style
        val bleed = box.imageBleed
        if (prepared.offset != 0 || !style.hasDeclaredBleed || !bleed.left || !bleed.right || !bleed.top ||
            bleed.bottom || style.width != null || style.maxWidth != null || style.border.horizontal != 0f ||
            style.padding.left.resolve(box.width) != 0f || style.padding.right.resolve(box.width) != 0f
        ) return box
        val margin = style.margin
        val aligned = margin.left == autoMargin && margin.right.resolve(box.width) > 0f ||
            margin.right == autoMargin && margin.left.resolve(box.width) > 0f
        if (!aligned) return box
        val image = node.onlyFlowImage(checkCancellation) ?: return box
        if (node.children.none { it === image } || image.imageBleed(bleed) != bleed ||
            image.style.width != CssLength(100f, CssLengthUnit.Percent) || image.style.float != CssFloat.None
        ) return box
        return box.copy(left = paper.left, width = paper.width)
    }

    /** 带溢出裁剪的长卡片退回普通分页时，仍由两侧等分剩余宽度。 */
    private fun StyledElement.centeredFlexFallback(): StyledElement {
        if (style.display != CssDisplay.Flex || style.justifyContent != CssJustifyContent.Center ||
            style.flexDirection !in setOf(CssFlexDirection.Row, CssFlexDirection.RowReverse)) return this
        val item = children.singleOrNull {
            it !is StyledText || it.text.isNotBlank()
        } as? StyledElement ?: return this
        val css = item.style
        if (css.width == null || css.display != CssDisplay.Block ||
            css.margin.left != CssLength(0f) || css.margin.right != CssLength(0f)) return this
        val centered = item.copy(style = css.copy(margin = css.margin.copy(left = autoMargin, right = autoMargin)))
        return copy(children = children.map { if (it === item) centered else it })
    }

    private suspend fun content(node: StyledElement, box: FlowBox) {
        val flow = BlockContent(node, box)
        val path = resumePath?.takeIf { it.isNotEmpty() && node.sourcePath == it.dropLast(1) }
        val start = if (path == null) 0 else node.children.indexOfFirst { (it as? StyledElement)?.sourcePath == path }
            .also { if (it < 0) throw ChapterResumeRejected() }
        for (index in start until node.children.size) flow.visit(node.children[index], node, null)
        flow.flush()
    }

    /** 只处理单页内自动增高的椭圆文字框。先检查原排版，再按内接矩形宽度换行。 */
    private suspend fun fitEllipsePanel(node: StyledElement, box: BlockBox, parent: FlowBox): BlockBox? {
        val radius = box.borderWidth / 2f
        if (radius <= 0f) return null
        val center = box.borderLeft + radius
        val original = measureFloatBlocks(node, box.content)?.singleOrNull() ?: return null
        val natural = original.flowExtent + box.insetTop + box.insetBottom
        if (original.ellipseInsets(box, natural)?.first == box.insetTop) return null
        val available = viewportHeight - parent.ancestorExtent
        val style = node.style
        val inscribed = radius * kotlin.math.sqrt(2f)
        // 矮屏若放不下，尝试每行多排一个字，减少行数。
        for (candidate in listOf(inscribed, inscribed + style.fontSize)) {
            val width = minOf(box.content.width, candidate)
            val content = box.content.copy(left = center - width / 2f, width = width)
            val page = measureFloatBlocks(node, content)?.singleOrNull() ?: continue
            val (top, bottom) = page.ellipseInsets(box, available) ?: continue
            val side = radius - width / 2f
            val padding = style.padding.copy(
                left = CssLength(side - style.border.left.effectiveWidth),
                right = CssLength(side - style.border.right.effectiveWidth),
                top = CssLength(top - style.border.top.effectiveWidth),
                bottom = CssLength(bottom - style.border.bottom.effectiveWidth),
            )
            return BlockBox(node.copy(style = style.copy(padding = padding)), parent, null, false, width,
                topMargin = box.margin.top.resolve(parent.width))
        }
        return null
    }

    private suspend fun measureFitWidth(node: StyledElement, parent: FlowBox): Float {
        val style = node.style
        val content = BlockContent(node, parent)
        node.children.forEach { content.visit(it, node, null) }
        val intrinsic = content.takeParagraph()?.let { paragraphs.intrinsicWidths(it, style) } ?: IntrinsicWidths(0f, 0f)
        val extras = style.horizontalExtras(parent.width)
        val available = parent.width - extras
        val indent = style.textIndentLength.resolve(available).coerceAtLeast(0f)
        val width = minOf(intrinsic.maximum + indent, maxOf(intrinsic.minimum, available))
        if (style.maxWidth != fitContentWidth) return style.resolveBoxWidth(parent.width, width + extras)
        // 最大宽度只限制上界，保留更小的指定宽度和优先级更高的最小宽度。
        val inset = if (style.boxSizing == CssBoxSizing.BorderBox) {
            extras - style.margin.left.resolve(parent.width) - style.margin.right.resolve(parent.width)
        } else 0f
        return style.copy(maxWidth = CssLength(width + inset)).resolveBoxWidth(parent.width, width + extras)
    }

    private suspend fun preparePositioned(node: StyledElement, containing: FlowBox): Boolean {
        val style = node.style
        val owner = if (style.position == CssPosition.Fixed) null else prepared.positioningOwner()
        if (owner != null && node.isStretchBorder()) {
            owner.band.stretchBorders += style
            return true
        }
        val viewport = if (style.position == CssPosition.Fixed) paper else
            Rect(0f, 0f, viewportWidth.toFloat(), viewportHeight.toFloat())
        val bounds = owner?.band?.paddingBounds(0f, owner.insetTop + owner.insetBottom + owner.resolveHeight(0f))
        val height = bounds?.height?.takeIf { owner.node.style.height != null } ?: viewport.height
        val parent = FlowBox(0f, bounds?.width ?: viewport.width, height, false, containing.paintBackground,
            definiteHeight = height)
        val intrinsic = if (style.width == null && !node.isImage() && node.hasOnlyTextFloatInlines(checkCancellation)) {
            val content = BlockContent(node, parent)
            node.children.forEach { content.visit(it, node, null) }
            content.takeParagraph()?.let { paragraphs.intrinsicWidths(it, style).maximum }
        } else if (style.position == CssPosition.Absolute && style.width == null && node.tag in HEADINGS) {
            positionedHeadingWidth(node, parent)
        } else null
        val local = node.copy(style = style.positionedRoot(parent, intrinsic, node.isImage()))
        val page = measurePositioned(local, parent) ?: return false
        prepared.positioned(PreparedPositioned(page, style, owner, viewport))
        return true
    }

    /** 绝对定位标题中的定宽块与前后匿名文本块分行，自动宽度取各块首选宽度的最大值。 */
    private suspend fun positionedHeadingWidth(node: StyledElement, parent: FlowBox): Float? {
        val text = BlockContent(node, parent)
        var maximum = 0f
        fun finishText() {
            val paragraph = text.takeParagraph() ?: return
            maximum = maxOf(maximum, paragraphs.intrinsicWidths(paragraph, node.style).maximum)
        }
        for (child in node.children) {
            checkCancellation()
            when (child) {
                is StyledText -> text.visit(child, node, null)
                is StyledElement -> {
                    val css = child.style
                    if (css.display == CssDisplay.None) continue
                    val width = css.width ?: return null
                    if (css.display != CssDisplay.Block || css.position != CssPosition.Static ||
                        css.float != CssFloat.None || width.unit != CssLengthUnit.Px ||
                        width.calculation != null || child.isImage()) return null
                    finishText()
                    maximum = maxOf(maximum, css.resolveBoxWidth(parent.width) + css.horizontalExtras(parent.width))
                }
            }
        }
        finishText()
        return maximum.takeIf { it > 0f }
    }

    private suspend fun measurePositioned(node: StyledElement, parent: FlowBox): ReaderPage? {
        val pages = PageComposer(
            chapter, viewportWidth, GALLERY_FRAME_PAGE_HEIGHT, cfi, false,
            checkCancellation = checkCancellation, initialOffset = prepared.offset,
            backgroundImageFor = images::backgroundImage, borderImageFor = images::borderImage,
            preservePageStartMargin = true, layoutContract = layoutContract,
        )
        val flow = PreparedChapterFlow(node, pages, checkCancellation, null, prepared.offset, layoutContract)
        try {
            ChapterFlow(chapter, flow, paragraphs, images, markers, checkCancellation, null, cfi,
                viewportWidth, viewportHeight, false, decorations, layoutContract, paper,
                nestedCheckpoint = nestedCheckpoint).block(node, parent)
            flow.finish()
            return pages.finish().singleOrNull()?.takeIf { it.tableFlowLines.isEmpty() }
        } finally {
            flow.clear()
        }
    }

    private suspend fun prepareGallery(node: StyledElement, contentBox: FlowBox, containingBox: FlowBox): ReaderGallery? {
        val frames = mutableListOf<ReaderGalleryFrame>()
        val sourceText = StringBuilder()
        var nextOffset = prepared.offset
        for (cell in node.children) {
            checkCancellation()
            if (cell !is StyledElement || cell.source != StyledElementSource.Document) continue
            val sourcePath = cell.sourcePath ?: continue
            val framePages = PageComposer(
                chapter, viewportWidth, GALLERY_FRAME_PAGE_HEIGHT, cfi, trimTextEdges,
                checkCancellation = checkCancellation, initialOffset = nextOffset,
                backgroundImageFor = images::backgroundImage,
                borderImageFor = images::borderImage,
            )
            val framePrepared = PreparedChapterFlow(cell, framePages, checkCancellation, null, nextOffset)
            try {
                ChapterFlow(
                    chapter, framePrepared, paragraphs, images, markers, checkCancellation, null, cfi,
                    viewportWidth, viewportHeight, trimTextEdges, decorations,
                    nestedCheckpoint = nestedCheckpoint,
                )
                    .block(cell, contentBox.copy(height = containingBox.height.coerceAtLeast(1f)))
                framePrepared.finish()
                val finalPageFlowExtent = framePages.flowExtentForCurrentPage
                val pages = framePages.finish().map { page ->
                    val contentHeight = page.galleryContentExtent()
                    val viewportHeight = contentHeight.toInt() + if (contentHeight > contentHeight.toInt()) 1 else 0
                    page.withViewportHeight(viewportHeight.coerceAtLeast(1))
                }
                if (pages.none(ReaderPage::hasGalleryContent)) continue
                val pageTops = mutableListOf<Float>()
                var usedHeight = 0f
                for ((index, page) in pages.withIndex()) {
                    checkCancellation()
                    pageTops += usedHeight
                    usedHeight += maxOf(
                        page.galleryContentExtent(),
                        if (index == pages.lastIndex) finalPageFlowExtent else 0f,
                    )
                    sourceText.append(page.sourceText)
                }
                nextOffset = maxOf(nextOffset, pages.maxOfOrNull(ReaderPage::endOffset) ?: nextOffset)
                frames += ReaderGalleryFrame(
                    sourcePath = sourcePath,
                    pages = pages,
                    pageTops = pageTops,
                    usedHeight = usedHeight,
                    imageResourcePath = pages.firstNotNullOfOrNull { page ->
                        page.images.firstNotNullOfOrNull { it.resourcePath }
                    } ?: cell.firstEmptyBackgroundImageUrl(checkCancellation)?.let(images::resourcePath),
                )
            } finally {
                framePrepared.clear()
            }
        }
        if (frames.isEmpty()) return null

        val style = node.style
        val naturalHeight = frames.maxOf { it.usedHeight }
        val indicator = if (frames.size > 1) GALLERY_INDICATOR_HEIGHT else 0f
        val resolvedHeight = style.resolveBoxHeight(containingBox.width, naturalHeight + indicator, viewportHeight.toFloat())
        val verticalInset = style.padding.top.resolve(containingBox.width) + style.padding.bottom.resolve(containingBox.width) +
            style.border.vertical
        val margins = style.margin.top.resolve(containingBox.width) + style.margin.bottom.resolve(containingBox.width)
        val availableHeight = (viewportHeight - containingBox.ancestorExtent - verticalInset - margins).coerceAtLeast(0f)
        val height = resolvedHeight.coerceAtMost(availableHeight)
        val footer = minOf(indicator, height)
        val scale = if (naturalHeight > 0f) {
            minOf(1f, (height - footer).coerceAtLeast(0f) / naturalHeight)
        } else 1f
        val sourcePath = node.sourcePath ?: return null
        val firstCfi = cfi.pointAt(sourcePath)
        val endCfi = frames.last().pages.lastOrNull()?.endCfi ?: firstCfi
        return ReaderGallery(
            sourcePath = sourcePath,
            firstCfi = firstCfi,
            endCfi = endCfi,
            sourceText = sourceText.toString(),
            startOffset = prepared.offset,
            endOffset = nextOffset,
            rect = Rect(contentBox.left, 0f, contentBox.left + contentBox.width, height),
            scale = scale,
            indicatorExtent = footer,
            frames = frames.toList(),
        )
    }

    /** 行内路径保持原测量；普通块子树独立构流成单页，复杂子树仍走块流回退。 */
    private suspend fun prepareTextFloat(node: StyledElement, parent: FlowBox): Boolean {
        val style = node.style
        if (!parent.allowsTextFloat || !node.supportsBasicTextFloat()) return false
        if (style.columnCount != null || style.columnWidth != null || !node.hasOnlyTextFloatInlines(checkCancellation)) {
            return prepareBlockFloat(node, parent)
        }

        val blockBackground = readerPaintBackground(
            parent.paintBackground,
            style.backgroundColor.takeIf { style.visibility == CssVisibility.Visible },
        )
        val content = BlockContent(node, parent.copy(paintBackground = blockBackground))
        node.children.forEach { content.visit(it, node, null) }
        val paragraph = content.takeParagraph()

        val intrinsic = paragraph?.let { paragraphs.intrinsicWidths(it, style) } ?: IntrinsicWidths(0f, 0f)
        val marginLeft = style.margin.left.resolve(parent.width)
        val marginRight = style.margin.right.resolve(parent.width)
        val marginTop = style.margin.top.resolve(parent.width)
        val marginBottom = style.margin.bottom.resolve(parent.width)
        if (marginLeft < 0f || marginRight < 0f || marginTop < 0f || marginBottom < 0f) return false
        val horizontalExtras = marginLeft + marginRight + style.padding.left.resolve(parent.width) +
            style.padding.right.resolve(parent.width) + style.border.horizontal
        val availableWidth = minOf(parent.width, intrinsic.maximum + horizontalExtras)
        val contentWidth = style.resolveBoxWidth(parent.width, availableWidth)
        if (contentWidth < 0f || contentWidth + horizontalExtras > parent.width + 0.01f ||
            intrinsic.minimum > contentWidth + 0.5f
        ) return false

        val box = BlockBox(node, parent, null, node === backgroundRoot, contentWidth)
        val lines = paragraph?.let { paragraphs.measure(it, style, box.content) }.orEmpty()
        val contentHeight = style.resolveBoxHeight(
            parent.width, lines.sumOf { it.box.height.toDouble() }.toFloat(), parent.definiteHeight,
        )
        val outerHeight = marginTop + box.insetTop + contentHeight + box.insetBottom + marginBottom
        if (outerHeight > viewportHeight + 0.01f) return prepareBlockFloat(node, parent)

        val measured = paragraph?.let {
            PreparedParagraph(it, style, box.content, lines) { start, width ->
                paragraphs.measureFrom(it, style, box.content.copy(width = width), start)
            }
        }
        prepared.floatBox(node, measured, parent, Size(contentWidth, contentHeight))
        return true
    }

    private suspend fun prepareBlockFloat(node: StyledElement, parent: FlowBox): Boolean {
        val style = node.style
        val singleImage = !node.isImage() && node.onlyFlowImage(checkCancellation) != null
        if (lists.isNotEmpty() || pendingMarker != null || !node.canFloatAsBlock(parent.width, singleImage, checkCancellation)) return false
        val top = style.margin.top.resolve(parent.width)
        val right = style.margin.right.resolve(parent.width)
        val bottom = style.margin.bottom.resolve(parent.width)
        val left = style.margin.left.resolve(parent.width)
        if (top < 0f || right < 0f || left < 0f || !singleImage && bottom < 0f) return false
        val contentWidth = if (style.width != null) style.resolveBoxWidth(parent.width)
            else boundedFloatWidth(node, parent) ?: return false
        val box = BlockBox(node, parent.copy(left = 0f), null, false, contentWidth)
        if (contentWidth <= 0f || right + left + box.borderWidth > parent.width + .01f ||
            !node.hasOrdinaryFloatBlocks(contentWidth, checkCancellation)
        ) return false
        val localBox = box.content.copy(left = 0f, trimTextEdges = false, ancestorExtent = 0f, pageInsets = 0f)
        val available = (viewportHeight - parent.pageInsets - top - box.insetTop - box.insetBottom - maxOf(bottom, 0f)).toInt()
        val pages = measureFloatBlocks(node, localBox, available) ?: return false
        if (pages.size > 1 && (singleImage || style.height != null || style.maxHeight != null ||
            style.overflow.clipsY || style.minHeight != null)) return false
        val page = pages.first()
        // 包含块高度不确定时，浮动图片容器的百分比高度由图片自然高度决定。
        val sizing = if (singleImage && parent.definiteHeight == null && style.height?.unit == CssLengthUnit.Percent)
            style.copy(height = null) else style
        val contentHeight = sizing.resolveBoxHeight(parent.width, page.flowExtent, parent.definiteHeight)
        val paintedHeight = top + box.insetTop + contentHeight + box.insetBottom
        if (contentHeight + .01f < page.flowExtent || paintedHeight + maxOf(0f, bottom) > viewportHeight + .01f ||
            singleImage && paintedHeight + bottom <= 0f) return false
        prepared.floatBox(node, null, parent, Size(contentWidth, contentHeight), pages)
        return true
    }

    /** 仅声明 max-width 的聊天气泡按最长正文段收窄，复杂子树继续回退普通块流。 */
    private suspend fun boundedFloatWidth(node: StyledElement, parent: FlowBox): Float? {
        var maximum = 0f
        for (child in node.children) {
            checkCancellation()
            if (child is StyledText && child.text.isBlank()) continue
            if (child !is StyledElement || child.style.display != CssDisplay.Block ||
                child.style.width != null || !child.hasOnlyTextFloatInlines(checkCancellation)) return null
            val content = BlockContent(child, parent)
            child.children.forEach { content.visit(it, child, null) }
            val paragraph = content.takeParagraph() ?: continue
            val width = paragraphs.intrinsicWidths(paragraph, child.style).maximum
            maximum = maxOf(maximum, width + child.style.horizontalExtras(parent.width))
        }
        val available = minOf(parent.width, maximum + node.style.horizontalExtras(parent.width))
        return node.style.resolveBoxWidth(parent.width, available)
    }

    private fun CssStyle.horizontalExtras(width: Float): Float =
        margin.left.resolve(width) + margin.right.resolve(width) + padding.left.resolve(width) +
            padding.right.resolve(width) + border.horizontal

    private suspend fun measureFloatBlocks(node: StyledElement, box: FlowBox, limit: Int? = null): List<ReaderPage>? {
        val height = limit ?: viewportHeight
        if (height < 1) return null
        val pages = nestedPages(node, box, prepared.offset, strictHeight = limit)
        return pages.takeIf { it.fitsFloatBox(box.width, height, limit != null, checkCancellation) }
    }

    /** 栏内块自行消费外框；浮动和弹性格已处理外框，只在局部内容坐标复用真实构流。 */
    private suspend fun nestedPages(
        node: StyledElement, box: FlowBox, offset: Int, strictHeight: Int? = null,
        insets: BoxInsets? = null,
    ): List<ReaderPage> {
        val pageHeight = strictHeight ?: viewportHeight
        val pages = PageComposer(
            chapter, viewportWidth, pageHeight, cfi, false,
            checkCancellation = checkCancellation, initialOffset = offset,
            backgroundImageFor = images::backgroundImage, borderImageFor = images::borderImage,
            preservePageStartMargin = true, layoutContract = layoutContract,
        )
        val flow = PreparedChapterFlow(node, pages, checkCancellation, null, offset, layoutContract, strictHeight = strictHeight != null)
        try {
            val child = ChapterFlow(chapter, flow, paragraphs, images, markers, checkCancellation, null, cfi,
                viewportWidth, pageHeight, false, decorations, layoutContract,
                nestedCheckpoint = nestedCheckpoint)
            if (strictHeight == null) child.block(node, box)
            else if (!child.nestedContent(node, box, offset, insets)) return emptyList()
            flow.finish()
            // 局部容器结束时计入尚未绕完的浮图，避免短段落让外框提前收口。
            pages.clearFloat(CssClear.Both)
            return pages.finish()
        } finally {
            flow.clear()
        }
    }

    private suspend fun nestedContent(node: StyledElement, box: FlowBox, offset: Int, insets: BoxInsets?): Boolean {
        val emit: suspend () -> Unit = when {
            node.style.display == CssDisplay.Flex -> {
                val table = flexes.measure(node, box, offset) ?: return false
                suspend { prepared.table(table, box) }
            }
            node.style.columnCount != null || node.style.columnWidth != null -> {
                val columns = multicols.measure(node, box, offset) ?: return false
                suspend { prepared.multicol(columns, box) }
            }
            else -> suspend { content(node, box) }
        }
        if (insets == null) emit() else {
            // 只传递首尾留白，外层格位负责绘制背景和边框。
            val band = PageBand(null, null, null, 0f, box.width, null)
            val frame = PreparedBox(node, band, insets.top, insets.bottom, { h, _ -> h }, false, 0f, 0f)
            prepared.block(frame, emit)
        }
        return true
    }

    private inner class BlockContent(private val block: StyledElement, private val box: FlowBox,
        private val atomicOffset: Int? = null, private val precedingSource: Boolean = false,
        private val leadingSourceSpace: Boolean = false) {
        private var content: InlineContent? = null
        private val rubyText = RubyTextBuffer()
        private var rubyDepth = 0
        private var scope: InlineScope? = null
        private var firstParagraph = true
        private var inlineCap: CssStyle? = null
        private var firstLetterConsumed = false
        private val blockImages = if (atomicOffset == null && block.style.writingMode == CssWritingMode.HorizontalTb) {
            block.standaloneFlowImages(checkCancellation)
        } else emptySet()

        suspend fun visit(node: StyledNode, owner: StyledElement, background: UInt?, inlineDepth: Int = 0) {
            checkCancellation()
            when (node) {
                is StyledText -> inline().addText(
                    node.text, span(scope?.textStyle ?: owner.style, background, owner === backgroundRoot),
                    owner.style, node.sourcePath.takeIf { atomicOffset == null || owner.style.visibility == CssVisibility.Visible },
                    scope = scope,
                )
                is StyledElement -> {
                    val element = if (node.isFramedCaption(owner)) {
                        node.copy(style = node.style.copy(position = CssPosition.Static))
                    } else node
                    visitElement(element, background, inlineDepth)
                }
            }
            checkCancellation()
        }

        suspend fun flush() {
            checkCancellation()
            val paragraph = takeParagraph()
            if (paragraph != null) {
                checkCancellation()
                val applyInitialLetter = firstParagraph
                firstParagraph = false
                if (block.style.writingMode != CssWritingMode.HorizontalTb) {
                    prepared.vertical(paragraph, paragraphs, block.style, box)
                    return
                }
                val capStyle = inlineCap
                if (applyInitialLetter && (block.style.initialLetterLines != null || capStyle != null)) {
                    val paragraphStyle = if (capStyle == null) block.style else block.style.copy(initialLetterLines = capStyle.initialLetterLines)
                    val dropCap = paragraphs.measureWithDropCap(paragraph, paragraphStyle, box, block.firstLetterStyle ?: capStyle)
                    if (dropCap != null) {
                        prepared.dropCap(dropCap, box)
                        dropCap.rest.forEach { line -> prepared.line(line, box.left) }
                        return
                    }
                }
                val marker = takeListMarker()
                val css = if (marker != null && block.style.listStylePosition == dev.composeepub.demo.css.CssListStylePosition.Inside) {
                    block.style.copy(textIndent = marker.insideIndent, textIndentLength = dev.composeepub.demo.css.CssLength(marker.insideIndent))
                } else block.style
                val lines = paragraphs.measure(paragraph, css, box).withListMarker(marker)
                checkCancellation()
                prepared.paragraph(paragraph, css, box, lines, checkpoint) { start, width ->
                    paragraphs.measureFrom(paragraph, css, box.copy(width = width), start).withListMarker(marker.takeIf { start == 0 })
                }
            }
        }

        fun takeParagraph(): InlineParagraph? {
            // 块后代先收口当前片段；后段在新原文起点重开，不把注音带过块边界。
            repeat(rubyDepth) { content?.closeRuby() }
            val paragraph = content?.takeUnless(InlineContent::isEmpty)?.finish(preserveObjectSources = atomicOffset != null)
                ?.let { paragraph ->
                    val owned = when {
                        block.tag in HEADINGS -> paragraph.copy(isHeading = true)
                        block.allowsProseLineFill -> paragraph.copy(proseLineFillOwner = ProseLineFillOwner(true))
                        else -> paragraph
                    }
                    if (firstLetterConsumed) owned else {
                        firstLetterConsumed = true
                        paragraphs.withFirstLetter(owned, block, box)
                    }
                }
            content = null
            return paragraph
        }

        private fun takeListMarker(): ReaderListMarker? {
            val pending = pendingMarker?.takeUnless { it.consumed } ?: return null
            pending.consumed = true
            val style = block.style
            val text = pending.context.next(style)
            if ((text.isEmpty() && style.listStyleImage == null) || style.visibility != CssVisibility.Visible) return null
            return markers.prepare(text, pending.owner.sourcePath, style, box.paintBackground, style.listStyleImage?.let(images::background))
        }

        /** 多看模板常同时声明左浮动与下沉，段首单字只交给下沉排版一次。 */
        private fun leadingCap(node: StyledElement): StyledText? {
            if (node.tag != "span" || !firstParagraph || content?.isEmpty == false ||
                block.style.writingMode != CssWritingMode.HorizontalTb || node.style.visibility != CssVisibility.Visible ||
                node.style.float == CssFloat.Right) return null
            val text = node.children.singleOrNull() as? StyledText ?: return null
            if (text.text.isBlank() || justifyGraphemeBoundaries(text.text, checkCancellation).size != 2) return null
            return text
        }

        private suspend fun visitElement(node: StyledElement, inheritedBackground: UInt?, inlineDepth: Int) {
            val style = node.style
            if (style.display == CssDisplay.None || node.tag in BLOCK_TREE_HIDDEN_TAGS) return
            if (style.outOfFlowPosition && atomicOffset == null && block.style.writingMode == CssWritingMode.HorizontalTb) {
                flush()
                if (preparePositioned(node, box)) return
            }
            if (style.initialLetterLines != null) leadingCap(node)?.let { text ->
                inlineCap = style
                visit(text, node, style.backgroundColor ?: inheritedBackground, inlineDepth + 1)
                return
            }
            if (style.float != CssFloat.None) {
                flush()
                block(
                    node,
                    box,
                    allowTextFloat = inlineDepth == 0 && block.style.direction == CssDirection.Ltr &&
                        block.style.writingMode == CssWritingMode.HorizontalTb,
                )
                return
            }
            val previousDecorations = decorations
            val previousScope = scope
            val current = InlineScope(node, previousScope, block.style, paragraphs, decorations)
            scope = current
            val inlineBox = style.display == CssDisplay.InlineBlock && style.visibility == CssVisibility.Visible
            if (inlineBox) inline().openInlineMark()
            decorations = current.decorations
            val background = style.backgroundColor ?: inheritedBackground
            when {
                block.style.writingMode == CssWritingMode.HorizontalTb && node.isZhangyueNote() -> inline().addNoteImage(
                    images.noteImage(node), span(style, background), node.sourcePath, current.noteFontSize(),
                )
                node in blockImages -> {
                    flush()
                    block(node, box)
                }
                node.tag == "br" -> inline().addBreak(span(style, background), node.sourcePath)
                node.flowRole(inlineDepth) != FlowRole.Inline -> {
                    flush()
                    // 提升块保留行内祖先的原背景声明；child自身背景仍在BlockBox内覆盖。
                    block(node, box.copy(rootDecorationBackground = inheritedBackground ?: box.rootDecorationBackground),
                        node.flowRole(inlineDepth) == FlowRole.PromotedBlock)
                }
                node.isImage() -> {
                    val image = images.resolve(node, box)
                    if (image.size.width > 0f && image.size.height > 0f) {
                        val margins = style.inlineImageMargins(box.width)
                        if (atomicOffset != null && style.visibility != CssVisibility.Visible) {
                            val outer = inline()
                            outer.addBox(InlineBox(0, outer.sourceOffset, null, style, image.size.width, image.size.height,
                                margins.left, margins.right, margins.top, margins.bottom, current.objectAlignment { span(it, null).span }),
                                span(style, null), sourceBoundary = false)
                        } else {
                            inline().addImage(image, span(style, background), node.sourcePath,
                                current.objectAlignment(image.size.height) { span(it, null).span }, margins)
                        }
                    }
                }
                rubyDepth == 0 && block.style.writingMode == CssWritingMode.HorizontalTb &&
                    (current.background?.css === style && node.isSpacedGrapheme(box.width, checkCancellation) ||
                        inlineDepth == 0 && node.isInlineTextLabel(block, box.width)) -> {
                    val outer = inline()
                    outer.openInlineMark()
                    val alignment = current.objectAlignment { span(it, null).span }
                    val measured = measureInlineLabel(node, box, alignment, outer.sourceOffset)
                    if (measured == null || measured.outerWidth > box.width) visitChildren(node, background, inlineDepth)
                    else outer.addBox(measured, span(style, null), sourceBoundary = false)
                }
                style.display == CssDisplay.InlineBlock && style.writingMode == CssWritingMode.HorizontalTb &&
                    (inlineBox && node.hasEmptyInlineBoxContent() || block.style.writingMode == CssWritingMode.HorizontalTb &&
                        !node.hasEmptyInlineBoxContent() && node.supportsInlineBoxContent(checkCancellation)) -> {
                    val outer = inline()
                    val measured = if (node.hasEmptyInlineBoxContent()) {
                        node.measureEmptyInlineBox(box, current.objectAlignment { span(it, null).span }, outer.sourceOffset)
                    } else measureInlineContent(node, box, current.objectAlignment { span(it, null).span }, outer)
                    if (atomicOffset == null && measured.outerHeight > viewportHeight && measured.content?.canPaginate == true) {
                        flush()
                        splitInlineBox(node, measured)
                    } else {
                        // 盒背景统一由真实边框盒绘制，避免原生占位背景绕过整盒透明度。
                        outer.addBox(if (inlineBox) measured else measured.copy(domPath = null),
                            span(style, null), sourceBoundary = inlineBox)
                    }
                }
                else -> if (!visitRuby(node, background, inlineDepth)) visitChildren(node, background, inlineDepth)
            }
            if (inlineBox) inline().endInlineBox()
            decorations = previousDecorations
            scope = previousScope
        }

        /** 标签增高后超过整页时，直接分页已测量的文字行，保持行内空白、原文位置和外框。 */
        private suspend fun splitInlineBox(node: StyledElement, measured: InlineBox) {
            val content = checkNotNull(measured.content)
            val style = node.style.copy(height = null, maxHeight = null)
            val frame = node.copy(style = style)
            val width = measured.width - style.border.horizontal -
                style.padding.left.resolve(box.width) - style.padding.right.resolve(box.width)
            val layout = BlockBox(frame, box, null, false, width, promoted = true)
            val band = pageBand(frame, layout, style.bleed)
            val fragment = PreparedBox(frame, band, layout.insetTop, layout.insetBottom, layout::resolveHeight,
                promoted = true, measured.marginTop, measured.marginBottom, initialHasBlockChild = true)
            prepared.block(fragment) {
                if (content.flex != null) {
                    prepared.table(content.flex.withInlineSource(content.paragraph), layout.content)
                } else {
                    prepared.paragraph(content.paragraph, style, layout.content, content.lines) { start, available ->
                        paragraphs.measureFrom(content.paragraph, style, layout.content.copy(width = available), start)
                    }
                }
            }
        }

        private suspend fun visitRuby(node: StyledElement, background: UInt?, inlineDepth: Int): Boolean {
            val style = node.style
            when (node.tag) {
                "rp" -> Unit
                "rt", "rtc" -> inline().captureRubyText(node.rubyText(checkCancellation), RubyStyle(
                    span(style, background), style.rubyPosition, style.rubyAlign, style.direction,
                ))
                "ruby" -> {
                    inline().openRuby()
                    rubyDepth++
                    visitChildren(node, background, inlineDepth)
                    inline().closeRuby()
                    rubyDepth--
                }
                else -> return false
            }
            return true
        }

        private suspend fun visitChildren(node: StyledElement, background: UInt?, inlineDepth: Int) {
            node.children.forEach { child -> visit(child, node, background, inlineDepth + 1) }
        }

        // 只合并绘制样式；CSS 计算值仍保留每个元素自己发起的装饰，none 不撤销祖先的线。
        private fun span(style: CssStyle, background: UInt?, pageBackground: Boolean = false): InlineStyle {
            return paragraphs.span(style.listTextEdgeStyle(), background, box.paintBackground, pageBackground, decorations)
        }

        private fun inline(): InlineContent = (content ?: InlineContent(atomicOffset ?: prepared.offset,
            atomicSources = atomicOffset != null, precedingSource = precedingSource, leadingSourceSpace = leadingSourceSpace, rubyText = rubyText).also {
            it.setParagraphStyle(block.style, box.width)
            repeat(rubyDepth) { _ -> it.openRuby() }
            content = it
        }).also { it.bidi = scope?.bidi }
    }

    private suspend fun measureInlineLabel(
        node: StyledElement, containing: FlowBox, alignment: InlineImageAlignment, offset: Int,
    ): InlineBox? {
        val style = node.style
        val root = node.copy(style = style.copy(
            textAlign = CssTextAlign.Start, textIndent = 0f, textIndentLength = CssLength(0f),
            whiteSpace = CssWhiteSpace.NoWrap, verticalAlign = CssVerticalAlign.Baseline, verticalAlignOffset = null,
        ))
        val local = containing.copy(left = 0f, trimTextEdges = false,
            paintBackground = readerPaintBackground(containing.paintBackground, style.backgroundColor))
        val flow = BlockContent(root, local, offset)
        flow.visit(root.children.single(), root, null)
        val paragraph = flow.takeParagraph() ?: return null
        val line = paragraphs.measureInlineBox(paragraph, root.style, local).singleOrNull() ?: return null
        val left = style.padding.left.resolve(containing.width) + style.border.left.effectiveWidth
        val right = style.padding.right.resolve(containing.width) + style.border.right.effectiveWidth
        val top = style.padding.top.resolve(containing.width) + style.border.top.effectiveWidth
        val bottom = style.padding.bottom.resolve(containing.width) + style.border.bottom.effectiveWidth
        // 上下内边距只扩展背景，不撑高父行。盒内文字与父行共享基线。
        val metrics = line.box
        val baseline = top + metrics.contentAscent
        val height = baseline + metrics.contentDescent + bottom
        return InlineBox(0, offset, node.sourcePath, style, left + line.line.rect.width + right, height,
            style.margin.left.resolve(containing.width), style.margin.right.resolve(containing.width),
            metrics.ascent - baseline, metrics.height - metrics.ascent + baseline - height, alignment,
            InlineBoxContent(paragraph, listOf(line), left, baseline - metrics.ascent, baseline))
    }

    private suspend fun measureInlineContent(node: StyledElement, containing: FlowBox,
        alignment: InlineImageAlignment, outer: InlineContent): InlineBox {
        checkCancellation()
        val offset = outer.sourceOffset
        val flex = flexes.takeIf { node.needsFlexItems }
        val empty = node.measureEmptyInlineBox(containing, alignment, offset)
        return node.measureTextInlineBox(containing, empty, paragraphs, flex) { root, box ->
            val flow = BlockContent(root, box, offset, outer.hasPrecedingSource, outer.allowsLeadingSourceSpace)
            root.children.forEach { flow.visit(it, root, null) }
            flow.takeParagraph() ?: InlineContent(offset).finish()
        }
    }
}

/** 单个匿名文字项走竖排测量，避免弹性布局的横向表格路径改变书写方向。 */
private fun StyledElement.isCenteredVerticalText(): Boolean =
    style.display == CssDisplay.Flex && style.writingMode != CssWritingMode.HorizontalTb &&
        style.height != null && style.justifyContent == CssJustifyContent.Center &&
        style.alignItems == CssAlignItems.Center && children.singleOrNull() is StyledText

/** 独立标签和混排中带底色、左右边框及内边距的标签按整盒测量，超宽时仍按文字断行。 */
private fun StyledElement.isInlineTextLabel(block: StyledElement, width: Float): Boolean {
    if (style.display != CssDisplay.Inline || style.visibility != CssVisibility.Visible ||
        style.direction != CssDirection.Ltr) return false
    val padded = style.backgroundColor != null &&
        style.padding.left.resolve(width) + style.padding.right.resolve(width) > 0f
    if (!padded && style.border.horizontal + style.border.vertical <= 0f) return false
    val text = children.singleOrNull() as? StyledText ?: return false
    if (text.sourcePath == null || text.text.isBlank()) return false
    if (padded && style.border.left.effectiveWidth > 0f && style.border.right.effectiveWidth > 0f) return true
    return block.children.all {
        it === this || it is StyledText && it.text.isBlank() ||
            it is StyledElement && (it.tag == "br" || it.flowRole(0) != FlowRole.Inline)
    }
}

/** 带底色的单字簇内部没有合法换行点，按实际字宽加左右内外边距参与父行排版。 */
private fun StyledElement.isSpacedGrapheme(width: Float, checkCancellation: () -> Unit): Boolean {
    if (style.visibility != CssVisibility.Visible || style.direction != CssDirection.Ltr ||
        style.padding.left.resolve(width) + style.padding.right.resolve(width) +
        style.margin.left.resolve(width) + style.margin.right.resolve(width) <= 0f) return false
    val child = children.singleOrNull() as? StyledText ?: return false
    val text = child.text
    return child.sourcePath != null && text.isNotBlank() &&
        (text.length == 1 || justifyGraphemeBoundaries(text, checkCancellation).size == 2)
}

/** 仅接入冻结的横排文字／图片／嵌套行内盒入口；复杂块流沿既有路径保留正文。 */
internal fun StyledElement.supportsInlineBoxContent(checkCancellation: () -> Unit): Boolean {
    checkCancellation()
    if (style.writingMode != CssWritingMode.HorizontalTb || style.float != CssFloat.None ||
        style.position != CssPosition.Static) return false
    return children.all { child ->
        checkCancellation()
        when (child) {
            is StyledText -> true
            is StyledElement -> child.style.display == CssDisplay.None ||
                child.style.display in setOf(CssDisplay.Inline, CssDisplay.InlineBlock) &&
                child.supportsInlineBoxContent(checkCancellation)
        }
    }
}

/** 纯折叠空白沿用已验证的零来源空盒路径。 */
internal fun StyledElement.hasEmptyInlineBoxContent(): Boolean = children.all { child ->
    when (child) {
        is StyledText -> style.whiteSpace in collapsibleSpaces &&
            child.text.all { it in " \t\n\r\u000C" }
        is StyledElement -> child.style.display == CssDisplay.None
    }
}

private val flowImageContainers = setOf("p", "div", "figure", "a", "span", "b", "strong", "i", "em", "small")
private val collapsibleSpaces = setOf(CssWhiteSpace.Normal, CssWhiteSpace.NoWrap)

/** 仅提升唯一实质图片；硬换行、不可折叠空白、生成内容和其他兄弟节点继续走行内流。 */
private fun StyledElement.onlyFlowImage(checkCancellation: () -> Unit): StyledElement? {
    checkCancellation()
    if (source != StyledElementSource.Document || style.position != CssPosition.Static) return null
    if (isImage()) return takeUnless { isZhangyueNote() }
    if (tag !in flowImageContainers || style.whiteSpace !in collapsibleSpaces) return null
    var image: StyledElement? = null
    for (child in children) {
        checkCancellation()
        when (child) {
            is StyledText -> if (child.text.any { it !in " \t\r\n\u000c" }) return null
            is StyledElement -> {
                if (child.style.display == CssDisplay.None) continue
                val found = child.onlyFlowImage(checkCancellation) ?: return null
                if (image != null) return null
                image = found
            }
        }
    }
    return image
}

/** 块元素分隔行内内容。仅提升各段的单图，相邻图片和它们之间的折叠空格一起参与换行。 */
private fun StyledElement.standaloneFlowImages(checkCancellation: () -> Unit): Set<StyledElement> {
    if (source != StyledElementSource.Document || style.position != CssPosition.Static ||
        style.whiteSpace !in collapsibleSpaces) return emptySet()
    val result = mutableSetOf<StyledElement>()
    var candidate: StyledElement? = null
    var multiple = false
    for (child in children) {
        checkCancellation()
        when (child) {
            is StyledText -> if (child.text.any { it !in " \t\r\n\u000c" }) return emptySet()
            is StyledElement -> {
                if (child.style.display == CssDisplay.None) continue
                if (child.flowRole(0) != FlowRole.Inline) {
                    if (!multiple) candidate?.let(result::add)
                    candidate = null
                    multiple = false
                } else {
                    if (candidate != null) multiple = true
                    candidate = child.onlyFlowImage(checkCancellation) ?: return emptySet()
                }
            }
        }
    }
    if (!multiple) candidate?.let(result::add)
    return result
}

/** rtc 作为整体捕获，内部 rt 直接连接；独立 rt 之间的空格由 InlineContent 添加。 */
private fun StyledElement.rubyText(checkCancellation: () -> Unit): String = buildString {
    fun appendNode(node: StyledNode) {
        checkCancellation()
        when (node) {
            is StyledText -> append(node.text)
            is StyledElement -> if (node.style.display != CssDisplay.None &&
                node.source == dev.composeepub.demo.css.StyledElementSource.Document) node.children.forEach(::appendNode)
        }
    }
    appendNode(this@rubyText)
}

internal fun StyledElement.authorPageBackgroundRoot(checkCancellation: () -> Unit): StyledElement? {
    checkCancellation()
    if (style.display == CssDisplay.None) return null
    // 根元素有非透明底色或图层时优先传播，body 样式仍按普通内容盒绘制。
    if (source == dev.composeepub.demo.css.StyledElementSource.Document && (tag == "html" || tag == "body")) {
        val paints = (style.backgroundColor?.shr(24) ?: 0u) != 0u ||
            style.backgroundLayers.any { it.url != null || it.gradient != null }
        if (style.visibility == CssVisibility.Visible && paints) return this
        if (tag == "body") return null
    }
    return children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.authorPageBackgroundRoot(checkCancellation) }
}

private fun StyledElement.isEllipsePanel(): Boolean {
    val radius = style.borderRadiusClip ?: return false
    if (tag != "div" || style.display != CssDisplay.Block || style.backgroundColor == null || style.height != null ||
        style.maxHeight != null || style.aspectRatio != null || style.position != CssPosition.Static ||
        style.writingMode != CssWritingMode.HorizontalTb || style.columnCount != null) return false
    val half = CssLength(50f, CssLengthUnit.Percent)
    return radius.insetRadiiX.all { it == half } && radius.insetRadiiY.all { it == half } &&
        children.none { it is StyledElement && it.tag !in HEADINGS && it.tag != "p" && it.tag != "hr" } &&
        children.count { it is StyledElement && it.tag == "p" } >= 2
}

/** 按每行最远角求椭圆所需高度。若超过页高，在可用高度内取所有行允许的顶部偏移交集。 */
private fun ReaderPage.ellipseInsets(box: BlockBox, available: Float): Pair<Float, Float>? {
    val radius = box.borderWidth / 2f
    val center = box.borderLeft + radius
    val halfHeight = (flowExtent + box.insetTop + box.insetBottom) / 2f
    val mid = halfHeight - box.insetTop
    var extra = 0f
    var lower = box.border.top.effectiveWidth
    var upper = available - flowExtent - box.border.bottom.effectiveWidth
    for (line in lines) {
        val rect = line.rect
        val x = maxOf(center - rect.left, rect.right - center) / radius
        if (x >= 1f) return null
        val factor = kotlin.math.sqrt(1f - x * x)
        val y = maxOf(mid - rect.top, rect.bottom - mid)
        extra = maxOf(extra, y / factor - halfHeight)
        lower = maxOf(lower, available * ((1f - factor) / 2f) - rect.top)
        upper = minOf(upper, available * ((1f + factor) / 2f) - rect.bottom)
    }
    if (2f * (halfHeight + extra) <= available) return box.insetTop + extra to box.insetBottom + extra
    if (lower > upper) return null
    val top = (available / 2f - mid).coerceIn(lower, upper)
    return top to available - flowExtent - top
}

private class BlockBox(
    node: StyledElement,
    parent: FlowBox,
    image: ResolvedImage?,
    pageBackground: Boolean,
    forcedContentWidth: Float? = null,
    promoted: Boolean = false,
    topMargin: Float? = null,
) {
    private val style = node.style
    val border get() = style.border
    private val containingWidth = parent.width
    private val containingHeight = parent.height
    private val replaced = image != null
    private val insets = BoxInsets(style, parent.width)
    private val paddingLeft get() = insets.paddingLeft
    private val paddingRight get() = insets.paddingRight
    val insetTop get() = insets.top
    val insetBottom get() = insets.bottom
    // 整页弹性根盒的上下内缩计入页高，横向仍按作者的盒模型计算。
    private val sizing = if (node.tag == "body" && style.display == CssDisplay.Flex &&
        style.boxSizing == CssBoxSizing.ContentBox && style.height?.resolve(parent.height) == parent.height &&
        insetTop + insetBottom > 0f
    ) style.copy(boxSizing = CssBoxSizing.BorderBox) else style
    private val specifiedHeight = sizing.height?.let { sizing.resolveBoxHeight(parent.width, 0f, parent.height) }

    private val ratio = style.aspectRatio?.takeIf { !replaced && style.display == CssDisplay.Block }?.let {
        CssRatioBox(it, style.boxSizing, paddingLeft + paddingRight + style.border.horizontal, insetTop + insetBottom)
    }
    private val contentWidth = forcedContentWidth ?: image?.size?.width ?: when {
        ratio != null && style.width == null && specifiedHeight != null -> style.resolveContentWidth(
            parent.width, paddingLeft + paddingRight + style.border.horizontal, ratio.widthFrom(specifiedHeight),
        )
        else -> style.resolveBoxWidth(parent.width)
    }
    private val ratioHeight = if (specifiedHeight == null) ratio?.heightFrom(contentWidth)?.let {
        style.resolveBoxHeight(parent.width, it, parent.height)
    } else null
    val borderWidth = paddingLeft + contentWidth + paddingRight + style.border.horizontal
    val margin = style.resolveBlockMargins(parent.width, borderWidth, replaced).let {
        if (topMargin == null) it else it.copy(top = CssLength(topMargin))
    }
    private val marginLeft = margin.left.resolve(parent.width)
    /** 正文盒真正铺满 CSS 视口时，它的背景随作者页底覆盖整纸；只影响背景范围。 */
    val coversPageViewport = node.tag == "body" &&
        node.source == dev.composeepub.demo.css.StyledElementSource.Document && !replaced &&
        specifiedHeight != null && parent.left <= .01f && parent.pageInsets <= .01f &&
        marginLeft <= .01f && margin.right.resolve(parent.width) <= .01f &&
        margin.top.resolve(parent.width) <= .01f && margin.bottom.resolve(parent.width) <= .01f &&
        borderWidth >= parent.width - .01f &&
        insetTop + specifiedHeight + insetBottom >= parent.height - .01f
    // 纯图提升成块后，默认行内图片仍沿父内容盒执行作者对齐，边框与图片共用原点。
    private val imageOffset = if (image != null && style.display in setOf(CssDisplay.Inline, CssDisplay.InlineBlock)) {
        val slack = (parent.width - borderWidth - marginLeft - margin.right.resolve(parent.width)).coerceAtLeast(0f)
        when (style.textAlign) {
            CssTextAlign.Center -> slack / 2f
            CssTextAlign.Right -> slack
            CssTextAlign.End -> if (style.direction == CssDirection.Rtl) 0f else slack
            CssTextAlign.Start, CssTextAlign.Justify -> if (style.direction == CssDirection.Rtl) slack else 0f
            CssTextAlign.Left -> 0f
        }
    } else 0f
    val borderLeft = parent.left + marginLeft + imageOffset
    val relativeOffset = style.relativeOffset(parent.width, parent.definiteHeight)
    val content = FlowBox(
        borderLeft + paddingLeft + style.border.left.effectiveWidth, contentWidth, specifiedHeight ?: ratioHeight ?: parent.height,
        parent.trimTextEdges && style.listTextEdgeStyle().allowsTextEdgeTrim(ignoreBackground = pageBackground) &&
            style.border.horizontal + style.border.vertical == 0f &&
            style.minHeight == null && style.maxHeight == null,
        readerPaintBackground(
            parent.paintBackground,
            style.backgroundColor.takeIf { style.visibility == CssVisibility.Visible },
        ),
        parent.ancestorExtent + if (node.isGalleryRetainedContainer(promoted)) {
            insetTop + insetBottom + style.margin.top.resolve(parent.width) + style.margin.bottom.resolve(parent.width)
        } else 0f,
        definiteHeight = ratioHeight ?: sizing.height?.let { sizing.resolveBoxHeight(parent.width, 0f, parent.definiteHeight) },
        pageInsets = parent.pageInsets + insetTop + insetBottom,
        allowsTextFloat = parent.allowsTextFloat && style.columnCount == null && style.columnWidth == null,
        rootDecorationBackground = node.decorationBackgroundForDescendants(parent.rootDecorationBackground, promoted),
        imageBleed = node.imageBleed(parent.imageBleed),
        bodyMarginLeft = if (node.tag == "body") style.margin.left.resolve(parent.width) else parent.bodyMarginLeft,
        bodyMarginRight = if (node.tag == "body") style.margin.right.resolve(parent.width) else parent.bodyMarginRight,
    )

    fun resolveHeight(measured: Float, verticalHeightResolved: Boolean): Float {
        if (replaced) return measured
        // 可见溢出且最小高度为 auto 时，内容可将按比例计算的高度撑开。
        if (ratioHeight != null && (style.overflow.clipsY || style.minHeight != null || measured <= ratioHeight)) {
            return ratioHeight
        }
        val heightStyle = if (verticalHeightResolved) sizing.copy(height = null) else sizing
        return heightStyle.resolveBoxHeight(containingWidth, measured, containingHeight)
    }
}

/** 冻结styleForChain只投影扁平祖先；保留容器和body的背景留在各自绘制盒。 */
private fun StyledElement.decorationBackgroundForDescendants(inherited: UInt?, promoted: Boolean): UInt? {
    val color = style.backgroundColor ?: return inherited
    if (tag in setOf("html", "body", "ul", "ol", "li")) return inherited
    val retained = style.float == CssFloat.None &&
        style.position in setOf(CssPosition.Static, CssPosition.Relative) &&
        (retainsFlowRole(promoted) || retainsFlowRole(true) && hasPromotedDecorationChild())
    return if (retained) inherited else color
}

/** 与冻结TextAggregator的splitInlineFlow同源：只追踪行内链提升出来的直接块。 */
private fun StyledElement.hasPromotedDecorationChild(inlineDepth: Int = 0): Boolean =
    children.filterIsInstance<StyledElement>().any { child ->
        if (child.style.display == CssDisplay.None || child.tag == "br" ||
            child.isRubyAnnotation && child.style.display != CssDisplay.Block ||
            child.isImage()
        ) false else when (child.flowRole(inlineDepth)) {
            FlowRole.PromotedBlock -> true
            FlowRole.Inline -> child.hasPromotedDecorationChild(inlineDepth + 1)
            FlowRole.Block -> false
        }
    }

private const val GALLERY_INDICATOR_HEIGHT = 24f
private const val GALLERY_FRAME_PAGE_HEIGHT = 16_777_216
private val galleryRetainedTags = setOf(
    "body", "div", "section", "article", "aside", "main", "header", "footer", "blockquote", "figure",
    "h1", "h2", "h3", "h4", "h5", "h6",
)

internal fun StyledElement.isDuokanGallery(): Boolean {
    if (source != StyledElementSource.Document || !attributes["class"].hasCssToken("duokan-image-gallery")) return false
    var hasCell = false
    for (child in children) when (child) {
        is StyledText -> if (child.text.isNotBlank()) return false
        is StyledElement -> {
            if (child.source != StyledElementSource.Document) continue
            if (!child.attributes["class"].hasCssToken("duokan-image-gallery-cell")) return false
            hasCell = true
        }
    }
    return hasCell
}

private fun StyledElement.isGalleryRetainedContainer(promoted: Boolean): Boolean {
    if (style.writingMode != CssWritingMode.HorizontalTb || style.float != CssFloat.None) return false
    if (style.position == CssPosition.Absolute || style.position == CssPosition.Fixed) return true
    if (style.position != CssPosition.Static && style.position != CssPosition.Relative) return false
    val rowFlex = style.display == CssDisplay.Flex &&
        style.flexDirection in setOf(CssFlexDirection.Row, CssFlexDirection.RowReverse)
    val generatedChild = children.any { it is StyledElement && it.source != dev.composeepub.demo.css.StyledElementSource.Document }
    return tag in galleryRetainedTags || promoted || rowFlex || generatedChild
}

private fun StyledElement.firstEmptyBackgroundImageUrl(checkCancellation: () -> Unit): String? {
    fun hasText(node: StyledElement): Boolean {
        checkCancellation()
        for (child in node.children) {
            checkCancellation()
            when (child) {
                is StyledText -> if (child.text.any { !it.isWhitespace() }) return true
                is StyledElement -> if (child.source == dev.composeepub.demo.css.StyledElementSource.Document && hasText(child)) return true
            }
        }
        return false
    }
    fun find(node: StyledElement): String? {
        checkCancellation()
        if (node.source != dev.composeepub.demo.css.StyledElementSource.Document) return null
        node.style.backgroundLayers.firstNotNullOfOrNull { it.url }?.takeIf { !hasText(node) }?.let { return it }
        for (child in node.children) {
            checkCancellation()
            if (child is StyledElement) find(child)?.let { return it }
        }
        return null
    }
    return find(this)
}

private fun ReaderPage.hasGalleryContent(): Boolean = lines.isNotEmpty() || tableLines.isNotEmpty() ||
    images.isNotEmpty() || textSlices.isNotEmpty() || backgrounds.isNotEmpty() || borders.isNotEmpty() || galleries.isNotEmpty()

private fun ReaderPage.galleryContentExtent(): Float = maxOf(
    lines.maxOfOrNull { it.rect.bottom } ?: 0f,
    tableLines.maxOfOrNull { it.rect.bottom } ?: 0f,
    images.maxOfOrNull { it.rect.bottom } ?: 0f,
    backgrounds.maxOfOrNull { it.rect.bottom } ?: 0f,
    borders.maxOfOrNull { it.rect.bottom } ?: 0f,
    textSlices.maxOfOrNull { it.bottom } ?: 0f,
    paintGroups.maxOfOrNull { it.borderBox.bottom } ?: 0f,
    galleries.maxOfOrNull { it.rect.bottom } ?: 0f,
)

private fun ReaderPage.withViewportHeight(value: Int): ReaderPage = ReaderPage(
    spineIndex = spineIndex,
    chapterPath = chapterPath,
    viewportWidth = viewportWidth,
    viewportHeight = value,
    firstOffset = firstOffset,
    endOffset = endOffset,
    sourceText = sourceText,
    firstCfi = firstCfi,
    endCfi = endCfi,
    lines = lines,
    images = images,
    backgrounds = backgrounds,
    textSlices = textSlices,
    borders = borders,
    authorPageBackground = authorPageBackground,
    authorPageGradient = authorPageGradient,
    authorPageBackgroundImage = authorPageBackgroundImage,
    rubies = rubies,
    tableLines = tableLines,
    paintGroups = paintGroups,
    authorPageOpacity = authorPageOpacity,
    galleries = galleries,
    flowExtent = flowExtent,
    tailTextTrim = tailTextTrim,
    preserveScrollViewport = preserveScrollViewport,
).withPointerExclusions(excludedPointerPaths).withInlineBoxes(inlineBoxes).withTableFlowLines(tableFlowLines)
