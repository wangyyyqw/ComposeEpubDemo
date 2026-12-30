package dev.composeepub.demo.layout

import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.CssObjectFit
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.autoMargin
import dev.composeepub.demo.css.hasCssToken
import dev.composeepub.demo.css.objectFit
import dev.composeepub.demo.css.positionOffsets
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubLayoutType
import dev.composeepub.demo.epub.resolveEpubPath

internal data class FullPageImageDecision(
    val image: StyledElement,
    val contain: Boolean,
    val horizontalAlignment: FullPageImageAlignment,
    val mode: FullPageImageDecisionMode,
    val fill: Boolean = false,
)

internal enum class FullPageImageDecisionMode {
    FixedLayout, ExplicitOpfFlag, CssFullPage, FloatingCover, FullscreenCover, AutomaticVariant;

    val standalone get() = this == CssFullPage || this == FloatingCover || this == FullscreenCover || this == AutomaticVariant
}

internal enum class FullPageImageAlignment { Center, Left, Right }

internal data class FullPageImageAnalysis(
    val imageCount: Int,
    val image: StyledElement?,
    val imageSource: String?,
    val hasText: Boolean,
    val hasGallery: Boolean,
) {
    val hasSingleImage: Boolean get() = imageCount == 1 && image != null
}

/** 固定版与多看声明优先。普通重排章节只检查独立图片的尺寸声明和封面语义。 */
internal fun decideFullPageImage(
    chapter: EpubChapter,
    styledRoot: StyledElement,
    viewportWidth: Int = 0,
): FullPageImageDecision? {
    val layout = chapter.layoutExtension.layout
    val properties = chapter.spineProperties
    val fixedLayout = layout == EpubLayoutType.FixedPage ||
        layout == EpubLayoutType.ComicsFrame ||
        layout == EpubLayoutType.TransverseComic
    val mode = when {
        fixedLayout -> FullPageImageDecisionMode.FixedLayout
        properties.fullScreen || properties.fitWindow -> FullPageImageDecisionMode.ExplicitOpfFlag
        layout == EpubLayoutType.Reflow -> return styledRoot.standaloneImage(chapter, viewportWidth)
        else -> return null
    }
    val visibleOnly = fixedLayout || properties.interactiveFullScreen
    val analysis = analyzeFullPageImageTree(styledRoot, rendered = visibleOnly)
    val image = analysis.image?.takeIf {
        analysis.hasSingleImage && !analysis.imageSource.isNullOrEmpty()
    } ?: return null

    if (fixedLayout && analysis.hasText) return null
    if (properties.interactiveFullScreen && (analysis.hasText || analysis.hasGallery)) return null
    if (layout == EpubLayoutType.Reflow && properties.fullScreen && !properties.fitWindow &&
        !properties.interactiveFullScreen && !analysis.hasText && !analysis.hasGallery &&
        (image.matchesDeclaredCover(chapter) ||
            (properties.spreadLeft || properties.spreadRight) && styledRoot.hasSpreadCoverLabel(chapter, image))
    ) {
        return FullPageImageDecision(image, false, FullPageImageAlignment.Center, FullPageImageDecisionMode.FullscreenCover)
    }
    val contain = properties.fitWindow || !properties.fullScreen
    val alignment = if (contain || properties.spreadLeft == properties.spreadRight) {
        FullPageImageAlignment.Center
    } else if (properties.spreadLeft) {
        FullPageImageAlignment.Left
    } else {
        FullPageImageAlignment.Right
    }
    return FullPageImageDecision(image, contain, alignment, mode)
}

private val fullSize = CssLength(100f, CssLengthUnit.Percent)
private val zeroInsets = CssInsets()
private val centeredMargins = CssInsets(left = autoMargin, right = autoMargin)
private val coverContainers = setOf("html", "body", "section", "div", "p", "span", "figure") + HEADINGS
private val coverSeparators = Regex("""[\s_.-]+""")
private val coverLabel = Regex(
    """(?:(?:x|vol(?:ume)?|book|part|section)?\d+)?(?:inner|front|volume|book|part)?""" +
        """(?:cover(?:page|image)?|titlepage|封面|内封|卷封|扉页)\d*|.*(?:内封|卷封|分册封面|扉页|第.+[卷册]封面)""",
    RegexOption.IGNORE_CASE,
)

private fun String?.isCoverLabel() = this != null && coverLabel.matches(replace(coverSeparators, ""))

private fun EpubChapter.hasCoverFileName() = path.substringAfterLast('/').substringBeforeLast('.').isCoverLabel()

/** 多看左右全屏页中的独立卷封允许位于任意书脊位置。类名与图片文件名不作为依据。 */
private fun StyledElement.hasSpreadCoverLabel(chapter: EpubChapter, image: StyledElement): Boolean {
    if (chapter.hasCoverFileName() || image.attributes["alt"].isCoverLabel() || image.isMarkedCover()) return true
    var node = this
    while (node !== image) {
        if (node.isMarkedCover()) return true
        node = node.onlyVisibleChild() ?: return false
    }
    return false
}

private fun StyledElement.isFirstCover(index: Int) = index == 0 && attributes["alt"].isCoverLabel()

private fun StyledElement.isMarkedCover() = attributes["title"].isCoverLabel() ||
    attributes["epub:type"].isCoverLabel() || attributes["role"].hasCssToken("doc-cover")

/** OPF 封面和首章标注的封面允许低分辨率原图，其他卷封须为大图。 */
internal fun FullPageImageDecision.acceptsCoverSize(size: IntSize, chapter: EpubChapter): Boolean =
    size.width <= size.height * .9 && (size.width >= 600 || image.isFirstCover(chapter.spineIndex) ||
        image.matchesDeclaredCover(chapter))

internal fun StyledElement.matchesDeclaredCover(chapter: EpubChapter): Boolean =
    chapter.resourcePaths?.matchesDeclaredCover(chapter.path, imageSource()) == true

/** 只沿唯一可见内容向下查找，遇到混排、生成内容或交互元素立即保留原文流。 */
private fun StyledElement.standaloneImage(chapter: EpubChapter, viewportWidth: Int): FullPageImageDecision? {
    var coverHint = chapter.hasCoverFileName()
    var node = this
    var heading: StyledElement? = null
    var simple = true
    var whiteCanvas = false
    var marked = false
    while (node.tag != "img") {
        if (node.tag == "svg") return if (simple && !whiteCanvas) node.standaloneSvgImage(chapter) else null
        if ((node.tag == "html" || node.tag == "body") && node.style.backgroundColor == 0xffffffffu) {
            whiteCanvas = true
            node = node.copy(style = node.style.copy(backgroundColor = null))
        }
        val child = node.onlyVisibleChild() ?: return null
        // 首章封面语义来自图片本身，需在检查外层纯图行的阅读段距前确认。
        if (child.tag == "img" && child.isFirstCover(chapter.spineIndex)) coverHint = true
        val authoredMargin = node.style.authoredImageRowMargin
        if (coverHint && authoredMargin != null) node = node.copy(style = node.style.copy(margin = authoredMargin))
        if (!node.isPlainImageContainer()) return null
        if (node.tag in HEADINGS) {
            if (heading != null) return null
            heading = node
        }
        marked = marked || node.isMarkedCover()
        simple = simple && node.tag in coverContainers && node.style.position == CssPosition.Static &&
            node.style.writingMode == CssWritingMode.HorizontalTb
        node = child
    }
    val bounded = node.style.maxWidth == fullSize && node.style.maxHeight == fullSize
    if (whiteCanvas && !bounded && !coverHint) return null
    val boundedCover = bounded && (coverHint || marked || node.isMarkedCover() || node.attributes["alt"].isCoverLabel() ||
        node.matchesDeclaredCover(chapter))
    val headingCover = heading?.isMarkedCover() == true
    val cover = simple && (coverHint || boundedCover || headingCover) && node.allowsCoverSize(viewportWidth)
    if (node.style.position != CssPosition.Static || !node.allowsFullPageImage(boundedCover, cover)) return null
    return node.standaloneHtmlImage(chapter, heading, cover, allowVariant = simple && !boundedCover)
}

/** 固定宽度按实际版心判断，缩略图和显式限定高度的图片保留原文流。 */
private fun StyledElement.allowsCoverSize(viewportWidth: Int): Boolean {
    if ("height" in attributes || style.height != null && style.height != fullSize) return false
    if (style.objectFit == CssObjectFit.Cover) return false
    val width = style.width ?: return "width" !in attributes
    if (width == fullSize) return true
    return viewportWidth > 0 && width.resolve(viewportWidth.toFloat()) >= viewportWidth * .85f
}

private fun StyledElement.standaloneHtmlImage(
    chapter: EpubChapter, heading: StyledElement?, cover: Boolean, allowVariant: Boolean,
): FullPageImageDecision? {
    if (attributes["src"].isNullOrBlank() || isZhangyueNote()) return null
    val sized = "width" in attributes || "height" in attributes
    val mode = when {
        !sized && style.width == fullSize && style.height == fullSize && (heading == null || heading.style.margin == zeroInsets) ->
            FullPageImageDecisionMode.CssFullPage
        cover -> FullPageImageDecisionMode.FloatingCover
        allowVariant && allowsAutomaticVariant() && hasSlimSibling(chapter) -> FullPageImageDecisionMode.AutomaticVariant
        else -> return null
    }
    return FullPageImageDecision(this, true, FullPageImageAlignment.Center, mode)
}

/** 墨屿允许占版心至少 85% 的独立图片尝试窄版，保留明确受限的缩略图布局。 */
private fun StyledElement.allowsAutomaticVariant(): Boolean {
    if (style.objectFit == CssObjectFit.Cover || style.height != null && style.height != fullSize) return false
    if (attributes["height"]?.trim()?.lowercase() !in setOf(null, "auto", "100%")) return false
    val width = style.width
    if (width != null) return width.unit == CssLengthUnit.Percent && width.value in 85f..100f
    val attr = attributes["width"]?.trim() ?: return true
    return attr.endsWith('%') && attr.dropLast(1).toFloatOrNull()?.let { it in 85f..100f } == true
}

/** 只有单图占满整个视框时才可去掉 SVG 包装。局部插图、叠图和裁切仍由原文流排版。 */
private fun StyledElement.standaloneSvgImage(chapter: EpubChapter): FullPageImageDecision? {
    val image = onlyVisibleChild() ?: return null
    if (image.tag != "image" && (image.tag != "img" || image.attributes["src"].isNullOrBlank())) return null
    if (style.width != fullSize || style.height != null && style.height != fullSize) return null
    if (!isPlainSvgLayer() || !image.isPlainSvgLayer()) return null
    val box = svgViewBox() ?: return null
    if (box.left != 0f || box.top != 0f) return null
    if (image.style.width?.resolveOrNull(box.width) != box.width ||
        image.style.height?.resolveOrNull(box.height) != box.height) return null
    val mode = when {
        image.matchesDeclaredCover(chapter) -> FullPageImageDecisionMode.FloatingCover
        image.tag == "image" && box.height >= box.width && image.hasSlimSibling(chapter) -> FullPageImageDecisionMode.AutomaticVariant
        else -> return null
    }
    return FullPageImageDecision(image, true, FullPageImageAlignment.Center, mode)
}

private fun StyledElement.hasSlimSibling(chapter: EpubChapter): Boolean {
    val paths = chapter.resourcePaths ?: return false
    val key = resolveEpubPath(chapter.path, imageSource()) ?: return false
    return paths.containsExact(key) && paths.slimSiblings(key).isNotEmpty()
}

private fun StyledElement.isPlainSvgLayer(): Boolean {
    if (!allowsFullPageImage() || style.position != CssPosition.Static || style.objectFit == CssObjectFit.Cover) return false
    if ("transform" in attributes || "mask" in attributes || "clip-path" in attributes || "filter" in attributes) return false
    if (attributes["x"].hasSvgOffset() || attributes["y"].hasSvgOffset()) return false
    val fit = attributes.entries.firstOrNull { it.key.equals("preserveAspectRatio", true) }?.value?.trim()?.lowercase()
    // 部分导出工具在外层写 none，悬浮前景始终使用实际位图的宽高比。
    return fit == null || fit == "xmidymid" || fit == "xmidymid meet" || tag == "svg" && fit == "none"
}

private fun String?.hasSvgOffset() = this != null && trim().removeSuffix("px").removeSuffix("%").toFloatOrNull() != 0f

private fun StyledElement.onlyVisibleChild(): StyledElement? {
    var single: StyledElement? = null
    for (child in children) when (child) {
        is StyledText -> if (child.text.isNotBlank()) return null
        is StyledElement -> {
            if (child.tag in FULL_BLEED_NO_DISPLAY_TAGS || child.style.display == CssDisplay.None) continue
            if (single != null || child.source != StyledElementSource.Document) return null
            single = child
        }
    }
    return single
}

private fun StyledElement.isPlainImageContainer(): Boolean {
    if (tag == "a" || tag == "object" || hasDuokanGalleryClass()) return false
    if (style.position != CssPosition.Static &&
        (style.position != CssPosition.Relative || style.positionOffsets != null)) return false
    return (style.width == null || style.width == fullSize) &&
        (style.height == null || style.height == fullSize) && allowsFullPageImage()
}

private fun StyledElement.allowsFullPageImage(boundedCover: Boolean = false, cover: Boolean = false): Boolean {
    if (style.display == CssDisplay.None || style.visibility != CssVisibility.Visible || style.float != CssFloat.None) return false
    if ("onclick" in attributes || "usemap" in attributes || "data-duokan-track" in attributes) return false
    // 标题允许默认上下间距，独立封面还允许左右自动居中。
    val margin = style.margin
    val headingMargin = tag in HEADINGS && margin.left == zeroInsets.left && margin.right == zeroInsets.right
    if (margin != zeroInsets && !headingMargin && !(cover && margin == centeredMargins)) return false
    if (style.maxHeight != null && !boundedCover) return false
    return !style.constrainsPageImage() && !style.hasImageDecoration()
}

private fun CssStyle.constrainsPageImage(): Boolean =
    minWidth != null || minHeight != null || maxWidth != null && maxWidth != fullSize ||
        padding != zeroInsets || border.horizontal > 0f || border.vertical > 0f

private fun CssStyle.hasImageDecoration(): Boolean =
    opacity != 1f || transforms.isNotEmpty() || filters.isNotEmpty() || backdropFilters.isNotEmpty() ||
        clipPath != null || hasBorderRadius || components.decoration.box?.visible == true ||
        backgroundLayers.isNotEmpty() || (backgroundColor?.shr(24) ?: 0u) != 0u

internal fun analyzeFullPageImageTree(
    root: StyledElement,
    rendered: Boolean,
): FullPageImageAnalysis {
    var imageCount = 0
    var image: StyledElement? = null
    var imageSource: String? = null
    var hasText = false
    var hasGallery = false

    fun visit(element: StyledElement) {
        if (element.source != StyledElementSource.Document || element.tag in FULL_BLEED_NO_DISPLAY_TAGS) return
        if (rendered && (element.style.display == CssDisplay.None || element.style.visibility == CssVisibility.Hidden)) return

        if (element.hasDuokanGalleryClass()) hasGallery = true

        val objectImage = element.tag == "object" &&
            (element.attributes["data"]?.trim()?.isNotEmpty() == true)
        if (element.isImage() || objectImage) {
            imageCount += 1
            if (imageCount == 1) {
                image = element
                imageSource = element.imageSource()
            }
        }
        // <object data> 是替换叶；只有没有可用 data 时才分析备用子树。
        if (objectImage) return

        for (child in element.children) {
            when (child) {
                is StyledElement -> visit(child)
                is StyledText -> if (child.text.isNotBlank()) hasText = true
            }
        }
    }

    visit(root)
    return FullPageImageAnalysis(
        imageCount = imageCount,
        image = image,
        imageSource = imageSource,
        hasText = hasText,
        hasGallery = hasGallery,
    )
}

internal fun StyledElement.imageSource(): String =
    (attributes["src"] ?: attributes["xlink:href"] ?: attributes["href"] ?: if (tag == "object") {
        attributes["data"]
    } else {
        null
    }).orEmpty()

private fun StyledElement.hasDuokanGalleryClass(): Boolean =
    tag in FULL_BLEED_BLOCK_TAGS &&
        attributes["class"].hasCssToken("duokan-image-gallery")

private val FULL_BLEED_NO_DISPLAY_TAGS = setOf(
    "script", "style", "head", "title", "meta", "link", "base", "template", "noscript", "area",
    "basefont", "datalist", "noframes", "param",
)

private val FULL_BLEED_BLOCK_TAGS = setOf(
    "body", "div", "p", "section", "article", "aside", "header", "footer", "main", "nav",
    "blockquote", "pre", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "dl", "dt", "dd",
    "figure", "figcaption", "table", "caption", "thead", "tbody", "tfoot", "tr", "td", "th", "hr",
    "form", "fieldset", "li",
)
