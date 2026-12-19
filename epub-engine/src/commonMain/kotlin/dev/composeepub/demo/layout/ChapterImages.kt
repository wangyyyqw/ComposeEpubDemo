package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.objectFit
import dev.composeepub.demo.css.objectPosition
import dev.composeepub.demo.css.resolveBoxHeight
import dev.composeepub.demo.css.resolveBoxWidth
import dev.composeepub.demo.epub.resolveEpubImageForDisplay
import dev.composeepub.demo.epub.EpubResourcePaths

internal fun StyledElement.isImage(): Boolean =
    tag == "img" || tag == "image" ||
        (tag == "object" && attributes["data"]?.isNotBlank() == true)

internal fun StyledElement.isZhangyueNote() = tag == "img" && !attributes["zy-footnote"].isNullOrBlank()

internal class ChapterImages(
    private val chapterPath: String,
    private val viewportHeight: Float,
    private val imageFor: (String) -> ImageBitmap?,
    private val intrinsicSizeFor: (String) -> IntSize? = { null },
    private val resourcePaths: EpubResourcePaths? = null,
) {
    private val resources = mutableMapOf<String, ImageBitmap?>()

    /** 掌阅注号采用原图宽高比，不读取普通图片的 CSS 尺寸、边框或外边距。 */
    fun noteImage(node: StyledElement): ResolvedImage {
        val path = node.attributes["src"]?.let { resolveEpubImageForDisplay(chapterPath, it, resourcePaths)?.key }
        val bitmap = path?.let(::load)
        val size = path?.let(intrinsicSizeFor)?.takeIf { it.width > 0 && it.height > 0 }
        val width = size?.width ?: bitmap?.width ?: 1
        val height = size?.height ?: bitmap?.height ?: 1
        return ResolvedImage(path, bitmap, Size(width.toFloat(), height.toFloat()))
    }

    fun resolve(node: StyledElement, containingBox: FlowBox): ResolvedImage =
        resolve(node, containingBox, resourcePath = null)

    fun resolve(node: StyledElement, containingBox: FlowBox, resourcePath: String?): ResolvedImage {
        val href = node.attributes["src"] ?: node.attributes["xlink:href"] ?: node.attributes["href"]
            ?: (if (node.tag == "object") node.attributes["data"] else null)
        val path = resourcePath?.trim() ?: href?.let { resolveEpubImageForDisplay(chapterPath, it, resourcePaths)?.key }
        val bitmap = path?.let(::load)
        val style = node.style.copy(
            width = node.style.width ?: attributeLength(node.attributes["width"]),
            height = node.style.height ?: attributeLength(node.attributes["height"]),
        )
        val horizontalInset = style.padding.left.resolve(containingBox.width) +
            style.padding.right.resolve(containingBox.width) + style.border.horizontal
        val margins = style.margin.left.resolve(containingBox.width) + style.margin.right.resolve(containingBox.width)
        // 正文自然尺寸优先使用原始头信息；解码失败且无头信息时按冻结缺图尺寸补齐。
        val intrinsicSize = path?.let(intrinsicSizeFor)?.takeIf { it.width > 0 && it.height > 0 }
        if (intrinsicSize == null && bitmap == null) return ResolvedImage(
            path, null, missingSize(style, containingBox), style.objectFit, style.objectPosition,
        )
        val naturalSize = intrinsicSize ?: checkNotNull(bitmap).let { IntSize(it.width, it.height) }
        val ratio = style.aspectRatio ?: (naturalSize.width.toFloat() / naturalSize.height)
        val naturalWidth = naturalSize.width.toFloat()
        val declaredHeight = style.height?.let { style.resolveBoxHeight(containingBox.width, 0f, containingBox.height) }
        val autoWidth = declaredHeight?.times(ratio) ?: naturalWidth
        var width = style.resolveBoxWidth(containingBox.width, autoWidth + horizontalInset + margins)
        val height = style.resolveBoxHeight(containingBox.width, width / ratio, containingBox.height)
        if (style.width == null && style.height == null && height != width / ratio) {
            width = style.resolveBoxWidth(containingBox.width, height * ratio + horizontalInset + margins)
        }
        // 替换元素延续原阅读器的整页适配；边框盒使用适配后的实际内容尺寸。
        val maxWidth = (containingBox.width - horizontalInset - margins).coerceAtLeast(0f)
        val verticalInset = style.padding.top.resolve(containingBox.width) +
            style.padding.bottom.resolve(containingBox.width) + style.border.vertical
        return ResolvedImage(
            path, bitmap, fit(width, height, maxWidth, (viewportHeight - verticalInset).coerceAtLeast(0f)),
            style.objectFit, style.objectPosition,
            Size(naturalSize.width.toFloat(), naturalSize.height.toFloat()),
        )
    }

    private fun missingSize(style: CssStyle, box: FlowBox): Size {
        val widthLimit = minOf(box.width, style.maxWidth?.resolve(box.width) ?: box.width).coerceAtLeast(0f)
        val heightLimit = minOf(viewportHeight, style.maxHeight?.resolve(viewportHeight) ?: viewportHeight).coerceAtLeast(0f)
        val declaredWidth = style.width?.let { style.resolveBoxWidth(box.width) }?.coerceAtMost(widthLimit)
        val declaredHeight = style.height?.let { style.resolveBoxHeight(box.width, 0f, viewportHeight) }?.coerceAtMost(heightLimit)
        val ratio = style.aspectRatio
        val width = (declaredWidth ?: if (declaredHeight != null && ratio != null) declaredHeight * ratio else widthLimit)
            .coerceAtMost(widthLimit)
        // 冻结无声明时为页高的六成；只有一边声明时，缺边不假定正方形。
        val height = declaredHeight ?: when {
            ratio != null -> minOf(width / ratio, heightLimit)
            declaredWidth == null -> heightLimit * .6f
            else -> minOf(width * .75f, heightLimit)
        }
        val inset = style.padding.left.resolve(box.width) + style.padding.right.resolve(box.width) + style.border.horizontal
        val margins = style.margin.left.resolve(box.width) + style.margin.right.resolve(box.width)
        val available = (box.width - inset - margins).coerceAtLeast(0f)
        val scale = if (width > available) available / width else 1f
        return Size(width * scale, height * scale)
    }

    fun background(url: String): ImageBitmap? {
        val path = resourcePath(url) ?: return null
        return load(path)
    }

    fun backgroundImage(style: CssStyle): ReaderBackgroundImage? = backgroundImage(style, ::resourcePath)

    /** 页级图层按章节路径解析，普通装饰直接使用 CSS 资源路径。 */
    fun pageBackgroundImage(style: CssStyle): ReaderBackgroundImage? = backgroundImage(style) {
        resolveEpubImageForDisplay(chapterPath, it, resourcePaths)?.key
    }

    private inline fun backgroundImage(style: CssStyle, resolve: (String) -> String?): ReaderBackgroundImage? {
        val specs = style.backgroundLayers
        if (specs.none { it.url != null }) return null
        val layers = specs.mapNotNull { spec ->
            val url = spec.url ?: return@mapNotNull spec.readerGradient()
            val path = resolve(url) ?: return@mapNotNull null
            val bitmap = load(path) ?: return@mapNotNull null
            ReaderBackgroundImage(bitmap, spec.repeat, spec.size, spec.position, path, spec)
        }
        val image = layers.firstNotNullOfOrNull { it as? ReaderBackgroundImage } ?: return null
        return if (layers.size == 1) image else image.copy(layers = layers)
    }

    fun resourcePath(url: String): String? =
        resolveEpubImageForDisplay(if (resourcePaths == null) chapterPath else "", url, resourcePaths)?.key

    fun borderImage(style: dev.composeepub.demo.css.CssStyle): ReaderBorderImage? {
        val spec = style.borderImage ?: return null
        return ReaderBorderImage(spec, background(spec.url))
    }

    private fun load(path: String): ImageBitmap? {
        if (path !in resources) resources[path] = imageFor(path)
        return resources[path]
    }

    private fun fit(width: Float, height: Float, maxWidth: Float, maxHeight: Float): Size {
        if (width <= 0f || height <= 0f) return Size.Zero
        val scale = minOf(1f, maxWidth / width, maxHeight / height)
        return Size(width * scale, height * scale)
    }
}

private fun attributeLength(value: String?): CssLength? {
    val text = value?.trim() ?: return null
    val unit = if (text.endsWith('%')) CssLengthUnit.Percent else CssLengthUnit.Px
    return text.removeSuffix("%").removeSuffix("px").toFloatOrNull()
        ?.takeIf { it.isFinite() && it >= 0f }?.let { CssLength(it, unit) }
}
