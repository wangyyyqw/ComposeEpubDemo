package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubLayoutType

internal data class FullPageImageDecision(
    val image: StyledElement,
    val contain: Boolean,
    val horizontalAlignment: FullPageImageAlignment,
)

internal enum class FullPageImageAlignment { Center, Left, Right }

/**
 * 只对明确声明固定版或多看整页标记的章节作保守判定；普通 reflow 自动单图页留给后续规则。
 */
internal fun decideFullPageImage(
    chapter: EpubChapter,
    styledRoot: StyledElement,
): FullPageImageDecision? {
    val layout = chapter.layoutExtension.layout
    if (layout == EpubLayoutType.VerticalComic) return null

    val properties = chapter.spineProperties
    val fixedLayout = layout == EpubLayoutType.FixedPage ||
        layout == EpubLayoutType.ComicsFrame ||
        layout == EpubLayoutType.TransverseComic
    if (!fixedLayout && !properties.fullScreen && !properties.fitWindow) return null

    var visibleImage: StyledElement? = null
    var visibleImageCount = 0
    var hasVisibleText = false

    fun visit(element: StyledElement) {
        if (element.style.display == CssDisplay.None) return

        if (element.isImage() && element.style.visibility == CssVisibility.Visible) {
            visibleImageCount += 1
            if (visibleImageCount == 1) visibleImage = element
        }

        for (child in element.children) {
            when (child) {
                is StyledElement -> visit(child)
                is StyledText -> if (
                    element.style.visibility == CssVisibility.Visible && child.text.isNotBlank()
                ) {
                    // 生成文本同样是可见内容；缺少 sourcePath 不能作为吞掉它的理由。
                    hasVisibleText = true
                }
            }
        }
    }

    visit(styledRoot)
    val image = visibleImage?.takeIf {
        visibleImageCount == 1 && !hasVisibleText && it.hasImageReference()
    } ?: return null

    // fitwindow 高于 fullscreen；spread 对齐只影响真正铺满裁切的图片。
    val contain = properties.fitWindow || !properties.fullScreen
    val alignment = if (contain || properties.spreadLeft == properties.spreadRight) {
        FullPageImageAlignment.Center
    } else if (properties.spreadLeft) {
        FullPageImageAlignment.Left
    } else {
        FullPageImageAlignment.Right
    }
    return FullPageImageDecision(image, contain, alignment)
}

private fun StyledElement.hasImageReference(): Boolean =
    listOf("src", "href", "xlink:href").any { attributes[it]?.isNotBlank() == true }
