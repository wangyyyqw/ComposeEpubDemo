package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Size
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.resolveFootnoteImagePath
import dev.composeepub.demo.layout.ChapterImages
import dev.composeepub.demo.layout.FlowBox

internal const val ReaderFootnoteInlineImageTag = "dev.composeepub.footnote.inline-image"
internal const val ReaderFootnoteParagraphTag = "dev.composeepub.footnote.paragraph"
internal const val ComposeInlineContentTag = "androidx.compose.foundation.text.inlineContent"

internal data class ReaderFootnoteInlineImage(
    val path: String,
    val width: Float,
    val height: Float,
    val alignment: CssVerticalAlign,
)

internal sealed interface ReaderFootnoteProjectedItem
internal data class ReaderFootnoteProjectedText(val text: String, val style: CssStyle) : ReaderFootnoteProjectedItem
internal data class ReaderFootnoteProjectedImage(val image: ReaderFootnoteInlineImage) : ReaderFootnoteProjectedItem

internal data class ReaderFootnoteProjectedLine(
    val style: CssStyle,
    val items: List<ReaderFootnoteProjectedItem>,
)

/** 仅把作者明确指定尺寸的行内注图交给弹窗；未声明尺寸的图片继续走原有全宽展示。 */
internal fun resolveFootnoteInlineImages(
    display: ReaderFootnoteDisplay,
    chapter: EpubChapter,
    book: EpubBook,
    availableWidth: Float,
    checkCancellation: () -> Unit,
): List<ReaderFootnoteProjectedLine> {
    val images = ChapterImages(chapter.path, 100_000f, { null })
    val box = FlowBox(0f, availableWidth.coerceAtLeast(1f), 100_000f, trimTextEdges = true)
    return display.lines.mapNotNull { line ->
        val items = line.items.mapNotNull { item ->
            when (item) {
                is ReaderFootnoteDisplayText -> ReaderFootnoteProjectedText(item.text, item.style)
                is ReaderFootnoteDisplayImage -> {
                    checkCancellation()
                    if (!item.style.isAuthoredInlineNoteImage(box.width)) return@mapNotNull null
                    val path = resolveFootnoteImagePath(chapter.path, item.src)
                    val intrinsic = book.footnoteImageMetadata(path).intrinsicSize?.let {
                        Size(it.width.toFloat(), it.height.toFloat())
                    }
                    val size = images.imageSize(item.style, box, intrinsic)
                    if (size.width <= 0f || size.height <= 0f) null else ReaderFootnoteProjectedImage(
                        ReaderFootnoteInlineImage(path, size.width, size.height, item.alignment),
                    )
                }
            }
        }
        items.takeIf { it.isNotEmpty() }?.let { ReaderFootnoteProjectedLine(line.style, it) }
    }
}

private fun CssStyle.isAuthoredInlineNoteImage(reference: Float): Boolean {
    if (display != CssDisplay.Inline && display != CssDisplay.InlineBlock) return false
    if (float != CssFloat.None || position != CssPosition.Static) return false
    if (width == null && height == null) return false
    val margins = margin.top.resolve(reference) + margin.right.resolve(reference) +
        margin.bottom.resolve(reference) + margin.left.resolve(reference)
    val paddings = padding.top.resolve(reference) + padding.right.resolve(reference) +
        padding.bottom.resolve(reference) + padding.left.resolve(reference)
    return margins == 0f && paddings == 0f && border.horizontal == 0f && border.vertical == 0f
}
