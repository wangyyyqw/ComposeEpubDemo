package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.resolveEpubPath

internal fun StyledElement.isImage(): Boolean = tag == "img" || tag == "image"

internal class ChapterImages(
    private val chapterPath: String,
    private val viewportHeight: Float,
    private val imageFor: (String) -> ImageBitmap?,
) {
    private val resources = mutableMapOf<String, ImageBitmap?>()

    fun resolve(node: StyledElement, containingBox: FlowBox, availableWidth: Float = containingBox.width): ResolvedImage {
        val href = node.attributes["src"] ?: node.attributes["href"] ?: node.attributes["xlink:href"]
        val path = href?.takeIf(String::isNotBlank)?.let { resolveEpubPath(chapterPath, it) }
        val bitmap = path?.let(::load)
        val width = (node.style.width ?: attributeLength(node.attributes["width"]))?.resolve(containingBox.width)
        val height = (node.style.height ?: attributeLength(node.attributes["height"]))?.resolve(containingBox.height)
        val ratio = if (bitmap != null) bitmap.width.toFloat() / bitmap.height else 1f
        val naturalWidth = bitmap?.width?.toFloat() ?: node.style.fontSize * 2f
        val targetWidth = width ?: height?.times(ratio) ?: naturalWidth
        val targetHeight = height ?: targetWidth / ratio
        return ResolvedImage(path, bitmap, fit(targetWidth, targetHeight, availableWidth))
    }

    private fun load(path: String): ImageBitmap? {
        if (path !in resources) resources[path] = imageFor(path)
        return resources[path]
    }

    private fun fit(width: Float, height: Float, maxWidth: Float): Size {
        if (width <= 0f || height <= 0f) return Size.Zero
        val scale = minOf(1f, maxWidth / width, viewportHeight / height)
        return Size(width * scale, height * scale)
    }
}

private fun attributeLength(value: String?): CssLength? {
    val text = value?.trim() ?: return null
    val unit = if (text.endsWith('%')) CssLengthUnit.Percent else CssLengthUnit.Px
    return text.removeSuffix("%").removeSuffix("px").toFloatOrNull()
        ?.takeIf { it.isFinite() && it >= 0f }?.let { CssLength(it, unit) }
}
