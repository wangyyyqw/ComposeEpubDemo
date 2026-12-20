package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.CssObjectFit
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.hasCssToken
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubLayoutType

internal data class FullPageImageDecision(
    val image: StyledElement,
    val contain: Boolean,
    val horizontalAlignment: FullPageImageAlignment,
    val mode: FullPageImageDecisionMode,
    val fill: Boolean = false,
)

internal enum class FullPageImageDecisionMode { FixedLayout, ExplicitOpfFlag, AutomaticReflow }

internal enum class FullPageImageAlignment { Center, Left, Right }

internal data class FullPageImageAnalysis(
    val imageCount: Int,
    val image: StyledElement?,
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
 * 自动分支复用结构首扫的 isFullBleed 门槛，再消费按样式过滤的二次扫描结果。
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
            if (image.style.backgroundPosition.area.objectFit != CssObjectFit.Fill ||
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
    var imageSource: String? = null
    var hasText = false
    var hasGallery = false
    var imageHasHtmlDimensions = false
    var imageHasLayout = false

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
                imageHasHtmlDimensions = element.hasHtmlDimensions()
                imageHasLayout = rendered && element.hasAuthorImageLayout(viewportWidth)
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
    val area = style.backgroundPosition.area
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
