package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.css.CssBoxSizing
import dev.composeepub.demo.css.CssRatioBox
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.objectFit
import dev.composeepub.demo.css.objectPosition
import dev.composeepub.demo.css.preferIntrinsicRatio
import dev.composeepub.demo.css.resolveBoxHeight
import dev.composeepub.demo.css.resolveBoxWidth
import dev.composeepub.demo.css.resolveContentWidth
import dev.composeepub.demo.css.withHeightBasis
import dev.composeepub.demo.epub.EpubImageReference
import dev.composeepub.demo.epub.resolveEpubImageForDisplay
import dev.composeepub.demo.epub.EpubResourcePaths

internal fun StyledElement.isImage(): Boolean =
    tag == "img" || tag == "image" || (tag == "svg" && isPathIcon()) ||
        (tag == "object" && attributes["data"]?.isNotBlank() == true)

internal fun StyledElement.isInlineNoteImage(): Boolean {
    if (tag != "img") return false
    if (!attributes["zy-footnote"].isNullOrBlank()) return true
    if (attributes["alt"].isNullOrBlank() && attributes["title"].isNullOrBlank()) return false
    return attributes["class"]?.split(' ', '\t', '\n', '\r')?.any { it.equals("qqreader-footnote", true) } == true
}

private val fallbackNoteIcon by lazy {
    val bubble = PathParser().parsePathString("M1 1H19V15H9L4 19V15H1Z").toPath()
    val lines = PathParser().parsePathString("M4 5H16V7H4ZM4 9H13V11H4Z").toPath()
    SvgPathIcon(Rect(0f, 0f, 20f, 20f), listOf(SvgShape(bubble, Color(0xFF487CA5)), SvgShape(lines, Color.White)))
}

internal class ChapterImages(
    private val chapterPath: String,
    private val viewportHeight: Float,
    private val imageFor: (String) -> ImageBitmap?,
    private val intrinsicSizeFor: (String) -> IntSize? = { null },
    private val resourcePaths: EpubResourcePaths? = null,
) {
    private val resources = mutableMapOf<String, ImageBitmap?>()

    /** 行内注号采用原图宽高比，不读取普通图片的 CSS 尺寸、边框或外边距。 */
    fun noteImage(node: StyledElement): ResolvedImage {
        val path = node.attributes["src"]?.let { resolveEpubImageForDisplay(chapterPath, it, resourcePaths)?.key }
        val bitmap = path?.let(::load)
        val size = path?.let(intrinsicSizeFor)?.takeIf { it.width > 0 && it.height > 0 }
            ?: bitmap?.let { IntSize(it.width, it.height) }
            ?: return ResolvedImage(null, null, fallbackNoteIcon.viewBox.size, icon = fallbackNoteIcon)
        return ResolvedImage(path, bitmap, Size(size.width.toFloat(), size.height.toFloat()))
    }

    fun resolve(node: StyledElement, containingBox: FlowBox): ResolvedImage {
        val style = node.style
        val rounded = if (style.hasBorderRadius) style.readerBackgroundBox(containingBox.width) else null
        if (node.tag == "svg") {
            val icon = node.svgPathIcon() ?: return ResolvedImage(null, null, Size.Zero)
            val size = imageSize(node.style, containingBox, icon.viewBox.size)
            return ResolvedImage(null, null, size, intrinsicSize = icon.viewBox.size, icon = icon, roundedBox = rounded)
        }
        val href = node.attributes["src"] ?: node.attributes["xlink:href"] ?: node.attributes["href"]
            ?: (if (node.tag == "object") node.attributes["data"] else null)
        val reference = href?.let { resolveEpubImageForDisplay(chapterPath, it, resourcePaths) }
        val path = reference?.key
        val bitmap = path?.let(::load)
        // HTML 尺寸已作为表现提示参与级联，不能在作者指定 auto 后重新读取属性。
        // 优先使用图片头的原始尺寸，采样位图的宽高不参与作者比例的判断。
        val natural = path?.let(intrinsicSizeFor)?.takeIf { it.width > 0 && it.height > 0 }
            ?: bitmap?.let { IntSize(it.width, it.height) }
        val intrinsic = natural?.let { Size(it.width.toFloat(), it.height.toFloat()) }
        // 仅在归档确认缺失时收起装饰图。资源存在但解码失败时仍保留原占位。
        val missingDecoration = intrinsic == null && node.tag == "img" && node.attributes["alt"] == "" &&
            style.height == null && style.minHeight == null && style.aspectRatio == null &&
            reference is EpubImageReference.Archive && resourcePaths?.containsExact(reference.key) == false
        val size = if (missingDecoration) Size.Zero else imageSize(style, containingBox, intrinsic)
        return ResolvedImage(path, bitmap, size, style.objectFit,
            style.objectPosition, intrinsic, roundedBox = rounded)
    }

    /** 出血改变可用宽度时复用原有的资源路径、位图和原图尺寸。 */
    fun imageSize(style: CssStyle, box: FlowBox, intrinsic: Size?): Size {
        val authored = style.aspectRatio?.takeUnless { intrinsic != null && style.preferIntrinsicRatio }
        val ratio = authored ?: intrinsic?.let { it.width / it.height } ?: return missingSize(style, box)
        // 有比例的图片只按确定的包含块解算百分比。缺图占位沿用独立的版心降级规则。
        return ratioSize(style.withHeightBasis(box.definiteHeight), box, intrinsic?.width, ratio, authored != null)
    }

    private fun ratioSize(
        style: CssStyle, box: FlowBox, naturalWidth: Float?, ratio: Float, authored: Boolean,
    ): Size {
        val horizontal = style.padding.left.resolve(box.width) + style.padding.right.resolve(box.width) + style.border.horizontal
        val vertical = style.padding.top.resolve(box.width) + style.padding.bottom.resolve(box.width) + style.border.vertical
        val margins = style.margin.left.resolve(box.width) + style.margin.right.resolve(box.width)
        val available = (box.width - horizontal - margins).coerceAtLeast(0f)
        // 固有比例始终基于内容盒。只有明确指定的比例才遵循 box-sizing。
        val sizing = if (authored) style.boxSizing else CssBoxSizing.ContentBox
        val dimensions = CssRatioBox(ratio, sizing, horizontal, vertical)
        val declaredHeight = style.height?.let { style.resolveBoxHeight(box.width, 0f, box.definiteHeight) }
        val autoWidth = declaredHeight?.let(dimensions::widthFrom) ?: naturalWidth ?: available
        var width = style.resolveContentWidth(box.width, horizontal, autoWidth)
        val autoHeight = dimensions.heightFrom(width)
        val height = declaredHeight ?: style.resolveBoxHeight(box.width, autoHeight, box.definiteHeight)
        if (style.width == null && style.height == null && height != autoHeight) {
            width = style.resolveContentWidth(box.width, horizontal, dimensions.widthFrom(height))
        }
        return fit(width, height, available, (viewportHeight - vertical).coerceAtLeast(0f))
    }

    private fun missingSize(style: CssStyle, box: FlowBox): Size {
        val widthLimit = minOf(box.width, style.maxWidth?.resolveOrNull(box.width) ?: box.width).coerceAtLeast(0f)
        val heightLimit = minOf(viewportHeight, style.maxHeight?.resolve(viewportHeight) ?: viewportHeight).coerceAtLeast(0f)
        val declaredWidth = style.width?.let { style.resolveBoxWidth(box.width) }?.coerceAtMost(widthLimit)
        val declaredHeight = style.height?.let { style.resolveBoxHeight(box.width, 0f, viewportHeight) }?.coerceAtMost(heightLimit)
        val width = declaredWidth ?: widthLimit
        // 冻结无声明时为页高的六成；只有一边声明时，缺边不假定正方形。
        val height = declaredHeight ?: when {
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

    fun load(path: String): ImageBitmap? {
        if (path !in resources) resources[path] = imageFor(path)
        return resources[path]
    }

    private fun fit(width: Float, height: Float, maxWidth: Float, maxHeight: Float): Size {
        if (width <= 0f || height <= 0f) return Size.Zero
        val scale = minOf(1f, maxWidth / width, maxHeight / height)
        return Size(width * scale, height * scale)
    }
}
