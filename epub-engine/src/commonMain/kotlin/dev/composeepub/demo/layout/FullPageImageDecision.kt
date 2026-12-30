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
import dev.composeepub.demo.css.hasCssToken
import dev.composeepub.demo.css.objectFit
import dev.composeepub.demo.css.positionOffsets
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubLayoutType

internal data class FullPageImageDecision(
    val image: StyledElement,
    val contain: Boolean,
    val horizontalAlignment: FullPageImageAlignment,
    val mode: FullPageImageDecisionMode,
    val fill: Boolean = false,
)

internal enum class FullPageImageDecisionMode {
    FixedLayout, ExplicitOpfFlag, CssFullPage, FloatingCover;

    val standalone get() = this == CssFullPage || this == FloatingCover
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
): FullPageImageDecision? {
    val layout = chapter.layoutExtension.layout
    val properties = chapter.spineProperties
    val fixedLayout = layout == EpubLayoutType.FixedPage ||
        layout == EpubLayoutType.ComicsFrame ||
        layout == EpubLayoutType.TransverseComic
    val mode = when {
        fixedLayout -> FullPageImageDecisionMode.FixedLayout
        properties.fullScreen || properties.fitWindow -> FullPageImageDecisionMode.ExplicitOpfFlag
        layout == EpubLayoutType.Reflow -> return styledRoot.standaloneImage(chapter)
        else -> return null
    }
    val visibleOnly = fixedLayout || properties.interactiveFullScreen
    val analysis = analyzeFullPageImageTree(styledRoot, rendered = visibleOnly)
    val image = analysis.image?.takeIf {
        analysis.hasSingleImage && !analysis.imageSource.isNullOrEmpty()
    } ?: return null

    if (fixedLayout && analysis.hasText) return null
    if (properties.interactiveFullScreen && (analysis.hasText || analysis.hasGallery)) return null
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
private val coverContainers = setOf("html", "body", "section", "div", "p", "span", "figure") + HEADINGS
private val coverSeparators = Regex("""[\s_.-]+""")
private val coverLabel = Regex(
    """(?:(?:x|vol(?:ume)?|book|part|section)?\d+)?(?:inner|front|volume|book|part)?""" +
        """(?:cover(?:page|image)?|titlepage|封面|内封|卷封|扉页)\d*|.*(?:内封|卷封|分册封面|扉页|第.+[卷册]封面)""",
    RegexOption.IGNORE_CASE,
)

private fun String?.isCoverLabel() = this != null && coverLabel.matches(replace(coverSeparators, ""))

private fun StyledElement.isFirstCover(index: Int) = index == 0 && attributes["alt"].isCoverLabel()

private fun StyledElement.isMarkedCoverHeading() = attributes["title"].isCoverLabel() ||
    attributes["epub:type"].isCoverLabel() || attributes["role"].hasCssToken("doc-cover")

/** OPF 封面和首章标注的封面允许低分辨率原图，其他卷封须为大图。 */
internal fun FullPageImageDecision.acceptsCoverSize(size: IntSize, index: Int): Boolean =
    size.width <= size.height * .9 && (image.tag == "image" || image.isFirstCover(index) || minOf(size.width, size.height) >= 600)

/** 只沿唯一可见内容向下查找，遇到混排、生成内容或交互元素立即保留原文流。 */
private fun StyledElement.standaloneImage(chapter: EpubChapter): FullPageImageDecision? {
    var node = this
    var heading: StyledElement? = null
    var simple = true
    while (node.tag != "img") {
        if (node.tag == "svg") return if (simple) node.declaredSvgCover(chapter) else null
        if (!node.isPlainImageContainer()) return null
        if (node.tag in HEADINGS) {
            if (heading != null) return null
            heading = node
        }
        simple = simple && node.tag in coverContainers && node.style.position == CssPosition.Static &&
            node.style.writingMode == CssWritingMode.HorizontalTb
        node = node.onlyVisibleChild() ?: return null
    }
    return node.standaloneHtmlImage(chapter.spineIndex, heading, simple)
}

private fun StyledElement.standaloneHtmlImage(index: Int, heading: StyledElement?, simple: Boolean): FullPageImageDecision? {
    if (attributes["src"].isNullOrBlank() || "width" in attributes || "height" in attributes || isZhangyueNote()) return null
    if (style.position != CssPosition.Static || !allowsFullPageImage()) return null
    val mode = when {
        style.width == fullSize && style.height == fullSize && (heading == null || heading.style.margin == zeroInsets) ->
            FullPageImageDecisionMode.CssFullPage
        simple && heading != null && (isFirstCover(index) || heading.isMarkedCoverHeading()) &&
            (style.width == null || style.width == fullSize) && (style.height == null || style.height == fullSize) &&
            style.objectFit != CssObjectFit.Cover -> FullPageImageDecisionMode.FloatingCover
        else -> return null
    }
    return FullPageImageDecision(this, true, FullPageImageAlignment.Center, mode)
}

/** 只有单图占满整个视框时才可去掉 SVG 包装。局部插图、叠图和裁切仍由原文流排版。 */
private fun StyledElement.declaredSvgCover(chapter: EpubChapter): FullPageImageDecision? {
    val image = onlyVisibleChild()?.takeIf { it.tag == "image" } ?: return null
    if (chapter.resourcePaths?.matchesDeclaredCover(chapter.path, image.imageSource()) != true) return null
    if (style.width != fullSize || style.height != null && style.height != fullSize) return null
    if (!isPlainSvgLayer() || !image.isPlainSvgLayer()) return null
    val box = svgViewBox() ?: return null
    if (box.left != 0f || box.top != 0f) return null
    if (image.style.width?.resolveOrNull(box.width) != box.width ||
        image.style.height?.resolveOrNull(box.height) != box.height) return null
    return FullPageImageDecision(image, true, FullPageImageAlignment.Center, FullPageImageDecisionMode.FloatingCover)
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

private fun StyledElement.allowsFullPageImage(): Boolean {
    if (style.display == CssDisplay.None || style.visibility != CssVisibility.Visible || style.float != CssFloat.None) return false
    if ("onclick" in attributes || "usemap" in attributes || "data-duokan-track" in attributes) return false
    // 标题的默认上下外边距不限制封面宽度，普通图片及容器仍保留四边约束。
    val margin = style.margin
    if (margin != zeroInsets && (tag !in HEADINGS || margin.left != zeroInsets.left || margin.right != zeroInsets.right)) return false
    return !style.constrainsPageImage() && !style.hasImageDecoration()
}

private fun CssStyle.constrainsPageImage(): Boolean =
    minWidth != null || minHeight != null || maxHeight != null || maxWidth != null && maxWidth != fullSize ||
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
