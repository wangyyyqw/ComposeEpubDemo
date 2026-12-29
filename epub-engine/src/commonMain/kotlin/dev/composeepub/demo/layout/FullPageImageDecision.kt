package dev.composeepub.demo.layout

import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.CssObjectFit
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.hasCssToken
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubLayoutType
import dev.composeepub.demo.epub.EpubImageReference
import dev.composeepub.demo.epub.resolveEpubImageForDisplay

internal data class FullPageImageDecision(
    val image: StyledElement,
    val contain: Boolean,
    val horizontalAlignment: FullPageImageAlignment,
    val mode: FullPageImageDecisionMode,
    val fill: Boolean = false,
    val cover: Boolean = false,
    val automaticVariant: Boolean = false,
    val floating: Boolean = false,
    val headingCover: Boolean = false,
    val titlePageCandidate: Boolean = false,
) {
    /** 标题包图和带尺寸的普通图须由原图尺寸或选中的窄版确认整页资格。 */
    fun needsImageCheck(width: Float) = headingCover || automaticVariant && !cover &&
        (image.hasHtmlDimensions() || image.hasAuthorImageLayout(width))

    fun matchesHeadingCover(size: IntSize?, spineIndex: Int) = headingCover && size != null &&
        size.width <= size.height * .9 && (image.isFirstCover(spineIndex) || minOf(size.width, size.height) >= 600)
}

internal enum class FullPageImageDecisionMode { FixedLayout, ExplicitOpfFlag, AutomaticReflow }

internal enum class FullPageImageAlignment { Center, Left, Right }

internal data class FullPageImageAnalysis(
    val imageCount: Int,
    val image: StyledElement?,
    val imageHeading: StyledElement?,
    val imageSource: String?,
    val hasText: Boolean,
    val hasGallery: Boolean,
    val imageHasHtmlDimensions: Boolean,
    val imageHasLayout: Boolean,
) {
    val hasSingleImage: Boolean get() = imageCount == 1 && image != null

    val isFullBleed: Boolean
        get() = hasSingleImage &&
            !hasGallery &&
            !imageHasLayout &&
            !hasText &&
            !imageSource.isNullOrEmpty() &&
            !imageHasHtmlDimensions
}

/**
 * 对应 full-page 构建的三个分支：固定版、OPF 显式标记、自动单图。
 * 先识别独立封面和同名窄版，再用 isFullBleed 筛选普通无尺寸单图。
 */
internal fun decideFullPageImage(
    chapter: EpubChapter,
    styledRoot: StyledElement,
    viewportWidth: Float,
): FullPageImageDecision? {
    val layout = chapter.layoutExtension.layout
    val properties = chapter.spineProperties
    val fixedLayout = layout == EpubLayoutType.FixedPage ||
        layout == EpubLayoutType.ComicsFrame ||
        layout == EpubLayoutType.TransverseComic
    val mode = when {
        fixedLayout -> FullPageImageDecisionMode.FixedLayout
        properties.fullScreen || properties.fitWindow -> FullPageImageDecisionMode.ExplicitOpfFlag
        else -> FullPageImageDecisionMode.AutomaticReflow
    }

    // 固定页和交互图只看可见内容。旧版显式标记和自动单图仍先按文档结构筛选。
    val visibleOnly = fixedLayout || properties.interactiveFullScreen
    val initial = analyzeFullPageImageTree(styledRoot, rendered = visibleOnly, viewportWidth = viewportWidth)
    // 独立封面可以有 SVG 设计尺寸，不受普通无尺寸单图规则限制。
    if (layout == EpubLayoutType.Reflow && initial.hasSingleImage && !initial.hasGallery &&
        !properties.fitWindow && !properties.interactiveFullScreen && !properties.spreadLeft && !properties.spreadRight
    ) {
        artworkCandidate(chapter, initial, mode)?.let { (candidate, declared) ->
            val heading = initial.imageHeading?.takeIf { declared || candidate.headingCover }
            val svgTitle = candidate.titlePageCandidate && candidate.image.tag == "image"
            if (styledRoot.isStandaloneArtwork(candidate.image, viewportWidth, declared, heading, svgTitle)) return candidate
            // 链接和受限容器中的无尺寸图片也不能再被后面的普通单图分支接管。
            if (candidate.automaticVariant && candidate.image.style.components.box.objectFit != CssObjectFit.Fill) return null
        }
    }
    if (mode == FullPageImageDecisionMode.AutomaticReflow && !initial.isFullBleed) return null
    val analysis = if (!visibleOnly && initial.isFullBleed) {
        analyzeFullPageImageTree(styledRoot, rendered = true, viewportWidth = viewportWidth)
    } else initial

    val image = analysis.image?.takeIf {
        analysis.hasSingleImage && !analysis.imageSource.isNullOrEmpty()
    } ?: return null

    if (mode == FullPageImageDecisionMode.AutomaticReflow && image.isZhangyueNote()) return null
    when (mode) {
        FullPageImageDecisionMode.FixedLayout -> if (analysis.hasText) return null
        FullPageImageDecisionMode.ExplicitOpfFlag -> {
            if (properties.interactiveFullScreen && (analysis.hasText || analysis.hasGallery)) return null
        }
        FullPageImageDecisionMode.AutomaticReflow -> if (!analysis.isFullBleed) {
            if (image.style.components.box.objectFit != CssObjectFit.Fill ||
                !styledRoot.fillsPaperThrough(image)) return null
            return FullPageImageDecision(image, false, FullPageImageAlignment.Center, mode, fill = true)
        }
    }

    // fitwindow 优先于 fullscreen；普通自动单图始终完整 contain 居中。
    val contain = mode == FullPageImageDecisionMode.AutomaticReflow ||
        properties.fitWindow || !properties.fullScreen
    val alignment = if (contain || properties.spreadLeft == properties.spreadRight) {
        FullPageImageAlignment.Center
    } else if (properties.spreadLeft) {
        FullPageImageAlignment.Left
    } else {
        FullPageImageAlignment.Right
    }
    return FullPageImageDecision(image, contain, alignment, mode)
}

private val coverName = Regex("""(?:[0-9]+[-_ ]*)?(?:cover(?:page|_page| ?image)?|titlepage|frontcover|封面|内封|卷封|扉页)[0-9]*""",
    RegexOption.IGNORE_CASE)
private val artworkTags = setOf("html", "body", "div", "section", "p", "span", "figure", "svg", "image", "img", "object")
private val artworkActions = setOf("onclick", "usemap", "data-duokan-track", "clip-path", "mask", "transform")
private val coverSeparators = Regex("""[\s_.-]+""")
private val classSeparator = Regex("""\s+""")
private val headingCoverLabel = Regex(
    """(?:(?:x|vol(?:ume)?|book|part|section)?\d+)?(?:inner|front|volume|book|part)?""" +
        """(?:cover(?:page|image)?|titlepage|封面|内封|卷封|扉页)\d*|.*(?:内封|卷封|分册封面|扉页|第.+[卷册]封面)""",
    RegexOption.IGNORE_CASE,
)

private fun String?.isCoverLabel() = this != null && headingCoverLabel.matches(replace(coverSeparators, ""))

private fun StyledElement.isFirstCover(spineIndex: Int) = spineIndex == 0 && attributes["alt"].isCoverLabel()

private fun StyledElement.isMarkedCoverHeading() = attributes["role"] == "doc-cover" ||
    attributes["id"].isCoverLabel() || attributes["epub:type"].isCoverLabel() || attributes["title"].isCoverLabel() ||
    attributes["class"]?.split(classSeparator)?.any { it.isCoverLabel() } == true

private fun artworkCandidate(
    chapter: EpubChapter, analysis: FullPageImageAnalysis, mode: FullPageImageDecisionMode,
): Pair<FullPageImageDecision, Boolean>? {
    val paths = chapter.resourcePaths ?: return null
    val image = analysis.image ?: return null
    if (image.isZhangyueNote()) return null
    val src = analysis.imageSource ?: return null
    val path = (resolveEpubImageForDisplay(chapter.path, src, paths) as? EpubImageReference.Archive)?.key ?: return null
    if (!paths.containsExact(path)) return null
    val stem = path.substringBeforeLast('.')
    val direct = stem.endsWith("~slim", true)
    val declared = paths.declaredCoverPath
    // 首章正文封面与书架封面可能分开存放。普通标题插图不能仅凭文件名占满整页。
    val headingCover = path != declared && analysis.imageHeading != null && image.tag != "object" &&
        (image.isFirstCover(chapter.spineIndex) || analysis.imageHeading.isMarkedCoverHeading())
    val cover = headingCover || path == declared || (direct && stem.dropLast(5) == declared?.substringBeforeLast('.')) ||
        coverName.matches(chapter.path.substringAfterLast('/').substringBeforeLast('.')) ||
        coverName.matches(image.attributes["alt"].orEmpty().trim()) ||
        coverName.matches((if (direct) stem.dropLast(5) else stem).substringAfterLast('/'))
    val automatic = mode == FullPageImageDecisionMode.AutomaticReflow
    val titlePage = automatic && !cover && !chapter.scanSequence && (image.tag == "img" || image.tag == "image")
    if (!cover && (!automatic || direct || !titlePage && paths.slimSiblings(path).isEmpty())) return null
    return FullPageImageDecision(image, contain = true, FullPageImageAlignment.Center, mode,
        cover = cover, automaticVariant = automatic, headingCover = headingCover, titlePageCandidate = titlePage) to (path == declared)
}

/** 纯图章节的每个顶层块必须独占一张通栏图片。先核对整章结构，避免提前消费图文混排中的图片。 */
internal fun StyledElement.consecutiveTitleImages(width: Float, checkCancellation: () -> Unit): List<StyledElement>? {
    val body = if (tag == "body") this else onlyArtworkChild() ?: return null
    if (body.tag != "body" || body.children.size < 2) return null
    if (!allowsTitleImages(width) || !body.allowsTitleImages(width)) return null
    val images = mutableListOf<StyledElement>()
    for (child in body.children) {
        checkCancellation()
        if (child.ignoredForArtwork()) continue
        val block = child as? StyledElement ?: return null
        if (block.style.display != CssDisplay.Block || block.hasDuokanGalleryClass()) return null
        val image = block.onlyArtworkChild() ?: return null
        if (!image.isTitleImage() || !block.isStandaloneArtwork(image, width, declared = false, heading = null)) return null
        images += image
    }
    return images.takeIf { it.size > 1 }
}

private fun StyledElement.allowsTitleImages(width: Float) =
    style.display == CssDisplay.Block && source == StyledElementSource.Document &&
        !hasDuokanGalleryClass() && attributes.keys.none { it in artworkActions } &&
        !hasCustomArtworkLayout(width, declared = false)

private fun StyledElement.isTitleImage() =
    tag == "img" && !isZhangyueNote() && style.width == CssLength(100f, CssLengthUnit.Percent) &&
        style.height == null && style.aspectRatio == null

private fun StyledNode.ignoredForArtwork() = when (this) {
    is StyledText -> text.isBlank()
    is StyledElement -> tag in FULL_BLEED_NO_DISPLAY_TAGS || style.display == CssDisplay.None
}

private fun StyledElement.onlyArtworkChild() =
    children.singleOrNull { !it.ignoredForArtwork() } as? StyledElement

/** 只接受单一路径。隐藏目录标题不参与排版，链接、伪元素文字与 SVG 装饰均须留在正文。 */
private fun StyledElement.isStandaloneArtwork(
    image: StyledElement, width: Float, declared: Boolean, heading: StyledElement?, svgTitle: Boolean = false,
): Boolean {
    var node = this
    var reference = width
    while (true) {
        if ((node !== heading && node.tag !in artworkTags) || node.source != StyledElementSource.Document ||
            node.attributes.keys.any { it in artworkActions } || node.hasCustomArtworkLayout(reference, declared)) return false
        if (node.tag == "svg") {
            val viewBox = node.attributes.entries.firstOrNull { it.key.equals("viewBox", true) }?.value
                ?.trim()?.split(Regex("""[\s,]+"""))?.map { it.toFloatOrNull()?.takeIf(Float::isFinite) ?: return false }
            if (viewBox == null) {
                if (!declared) return false
            } else {
                if (viewBox.size != 4 || viewBox[2] <= 0f || viewBox[3] <= 0f) return false
                if (svgTitle && !node.fillsSvgViewBox(image, viewBox)) return false
                // 内嵌 image 使用 SVG 用户坐标，不能拿设计稿宽度与手机像素比较。
                reference = viewBox[2]
            }
        }
        var child: StyledElement? = null
        for (part in node.children) when (part) {
            is StyledText -> if (part.text.isNotBlank()) return false
            is StyledElement -> {
                if (part.tag in FULL_BLEED_NO_DISPLAY_TAGS || part.style.display == CssDisplay.None) continue
                if (child != null) return false
                child = part
            }
        }
        if (node === image) return child == null
        if (svgTitle && child === image && node.tag != "svg") return false
        node = child ?: return false
    }
}

/** 独立扉页只接管通栏 SVG。设计尺寸必须覆盖整个视框，局部插图保留作者布局。 */
private fun StyledElement.fillsSvgViewBox(image: StyledElement, viewBox: List<Float>): Boolean {
    if (attributes["width"]?.trim() != "100%" || attributes["height"]?.trim() !in setOf(null, "auto", "100%")) return false
    if (viewBox[0] != 0f || viewBox[1] != 0f) return false
    fun matches(axis: String, length: Float): Boolean {
        val value = image.attributes[axis]?.trim()
        return value == "100%" || value?.toFloatOrNull() == length
    }
    return matches("width", viewBox[2]) && matches("height", viewBox[3])
}

private fun StyledElement.hasCustomArtworkLayout(width: Float, declared: Boolean): Boolean {
    val css = style
    if (css.display == CssDisplay.None || css.visibility != CssVisibility.Visible || css.opacity < 1f ||
        css.float != CssFloat.None || css.position != CssPosition.Static || css.transforms.isNotEmpty() ||
        css.filters.isNotEmpty() || css.components.decoration.box?.visible == true || css.clipPath != null || css.hasBorderRadius || css.backgroundImageUrl != null ||
        css.writingMode != CssWritingMode.HorizontalTb || css.backgroundGradient != null ||
        css.border.horizontal + css.border.vertical > 0f || css.components.box.objectPosition != null ||
        css.components.box.objectFit != null) return true
    if (tag == "html" || tag == "body") return false
    fun dimension(key: String, size: CssLength?, max: CssLength?): Float {
        val raw = attributes[key]?.trim().orEmpty()
        val value = if (raw.endsWith('%')) raw.dropLast(1).toFloatOrNull()?.let { width * it / 100f }
            else raw.removeSuffix("px").toFloatOrNull()
        return minOf(size?.resolve(width) ?: value ?: width, max?.resolve(width) ?: width, width)
    }
    val displayWidth = dimension("width", css.width, css.maxWidth)
    if (displayWidth < width * .85f || dimension("height", css.height, css.maxHeight) < displayWidth) return true
    if (tag != "svg" && tag != "image") return false
    val fit = attributes.entries.firstOrNull { it.key.equals("preserveAspectRatio", true) }?.value?.trim()?.lowercase()
    // Calibre 用 none 包裹 OPF 指定的封面。只放行外层 SVG，内部图片仍须保持默认布局。
    val coverWrapper = declared && tag == "svg" && fit == "none"
    return !coverWrapper && fit != null && fit != "xmidymid meet" && fit != "xmidymid" ||
        listOfNotNull(attributes["x"], attributes["y"]).any { it.trim().removeSuffix("px").removeSuffix("%").toFloatOrNull() != 0f }
}

/** 只有从页面根到单图的每一层都要求铺满时，才让 fill 覆盖阅读器页边距。 */
private fun StyledElement.fillsPaperThrough(image: StyledElement): Boolean {
    val full = CssLength(100f, CssLengthUnit.Percent)
    val zero = CssInsets()
    var node = this
    while (true) {
        val css = node.style
        if (css.width != full || css.height != full || css.margin != zero || css.padding != zero ||
            css.minWidth != null || css.minHeight != null || css.maxWidth != null || css.maxHeight != null ||
            css.border.horizontal + css.border.vertical > 0f || css.hasBorderRadius || css.clipPath != null ||
            css.transforms.isNotEmpty() || css.filters.isNotEmpty() || css.opacity != 1f || css.float != CssFloat.None ||
            css.position != CssPosition.Static && css.position != CssPosition.Relative) return false
        if (node === image) return true
        node = node.children.singleOrNull {
            it is StyledElement && it.style.display != CssDisplay.None && it.tag !in FULL_BLEED_NO_DISPLAY_TAGS
        } as? StyledElement ?: return false
    }
}

internal fun analyzeFullPageImageTree(
    root: StyledElement,
    rendered: Boolean,
    viewportWidth: Float,
): FullPageImageAnalysis {
    var imageCount = 0
    var image: StyledElement? = null
    var imageHeading: StyledElement? = null
    var imageSource: String? = null
    var hasText = false
    var hasGallery = false
    var imageHasHtmlDimensions = false
    var imageHasLayout = false

    fun visit(element: StyledElement, heading: StyledElement? = null) {
        if (element.source != StyledElementSource.Document || element.tag in FULL_BLEED_NO_DISPLAY_TAGS) return
        if (rendered && (element.style.display == CssDisplay.None || element.style.visibility == CssVisibility.Hidden)) return

        if (element.hasDuokanGalleryClass()) hasGallery = true

        val objectImage = element.tag == "object" &&
            (element.attributes["data"]?.trim()?.isNotEmpty() == true)
        if (element.isImage() || objectImage) {
            imageCount += 1
            if (imageCount == 1) {
                image = element
                imageHeading = heading
                imageSource = element.imageSource()
                imageHasHtmlDimensions = element.hasHtmlDimensions()
                imageHasLayout = rendered && element.hasAuthorImageLayout(viewportWidth)
            }
        }
        // <object data> 是替换叶；只有没有可用 data 时才分析备用子树。
        if (objectImage) return

        val childHeading = if (element.tag in HEADINGS) element else heading
        for (child in element.children) {
            when (child) {
                is StyledElement -> visit(child, childHeading)
                is StyledText -> if (child.text.isNotBlank()) hasText = true
            }
        }
    }

    visit(root)
    return FullPageImageAnalysis(
        imageCount = imageCount,
        image = image,
        imageHeading = imageHeading,
        imageSource = imageSource,
        hasText = hasText,
        hasGallery = hasGallery,
        imageHasHtmlDimensions = imageHasHtmlDimensions,
        imageHasLayout = imageHasLayout,
    )
}

private fun StyledElement.imageSource(): String =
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

private fun StyledElement.hasHtmlDimensions(): Boolean =
    listOf("width", "height").any { attributes[it]?.trim()?.isNotEmpty() == true }

private fun StyledElement.hasAuthorImageLayout(viewportWidth: Float): Boolean {
    val style = this.style
    val area = style.components.box
    if (area.objectFit != null || area.objectPosition != null) return true
    val fullPercent = CssLength(100f, CssLengthUnit.Percent)
    val fillsPage = style.width == fullPercent && style.height == fullPercent
    val hasSize = (!fillsPage && (style.width != null || style.height != null)) ||
        (style.maxWidth != null && style.maxWidth != fullPercent) ||
        style.maxHeight != null
    val horizontalMargin = style.margin.left.resolve(viewportWidth) + style.margin.right.resolve(viewportWidth)
    val verticalMargin = style.margin.top.resolve(viewportWidth) + style.margin.bottom.resolve(viewportWidth)
    return style.position != CssPosition.Static || style.transforms.isNotEmpty() || hasSize ||
        horizontalMargin != 0f || verticalMargin != 0f
}
