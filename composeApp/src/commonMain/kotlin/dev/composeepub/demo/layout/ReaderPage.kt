package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextDecoration
import dev.composeepub.demo.css.CssGradient
import dev.composeepub.demo.css.CssWritingMode

/** 章内坐标是可见原文的 UTF-16 半开区间。所有几何都是页内 CSS 像素。 */
class ReaderPage internal constructor(
    val spineIndex: Int,
    val chapterPath: String,
    val viewportWidth: Int,
    val viewportHeight: Int,
    val firstOffset: Int,
    val endOffset: Int,
    /** 当前页面的章锚点片段，长度等于 [endOffset] 减 [firstOffset]。 */
    val sourceText: String,
    val firstCfi: String?,
    val endCfi: String?,
    val lines: List<ReaderLine>,
    val images: List<ReaderImage>,
    internal val backgrounds: List<ReaderBackground>,
    internal val textSlices: List<ReaderTextSlice>,
    internal val borders: List<ReaderBorder> = emptyList(),
    /** 仅来自书籍真实 body 的非透明背景，用户主题或用户背景不设置此值。 */
    internal val authorPageBackground: Color? = null,
    /** 仅来自书籍真实 body 的渐变背景。 */
    internal val authorPageGradient: CssGradient? = null,
    /** 仅来自书籍真实 body 的背景图。 */
    internal val authorPageBackgroundImage: ReaderBackgroundImage? = null,
    internal val rubies: List<ReaderRuby> = emptyList(),
    /** 表格格内正文；只参与定位和命中，绘制由已裁切的 textSlices 完成。 */
    internal val tableLines: List<ReaderLine> = emptyList(),
)

/** [layoutStart] 和 [layoutEnd] 是 [textLayout] 内的 UTF-16 位置。 */
data class ReaderLine internal constructor(
    val firstOffset: Int,
    val endOffset: Int,
    val rect: Rect,
    val baseline: Float,
    val sourceRuns: List<ReaderSourceRun>,
    val sourceMarkers: List<ReaderSourceMarker>,
    val hardBreak: Boolean,
    val firstCfi: String?,
    val endCfi: String?,
    val layoutStart: Int,
    val layoutEnd: Int,
    val textLayout: TextLayoutResult,
    val layoutOrigin: Offset,
    val writingMode: CssWritingMode = CssWritingMode.HorizontalTb,
    val verticalGlyphs: List<ReaderVerticalGlyph> = emptyList(),
    val verticalRubies: List<ReaderVerticalRuby> = emptyList(),
    internal val emphasisRuns: List<androidx.compose.ui.text.AnnotatedString.Range<ReaderTextEmphasis>> = emptyList(),
)

/** [rect] 是 advance 占位格；先平移 [origin]，再绕零点旋转、缩放后绘制 [layout]。 */
data class ReaderVerticalGlyph internal constructor(
    val layoutStart: Int,
    val layoutEnd: Int,
    val rect: Rect,
    val layout: TextLayoutResult,
    val origin: Offset,
    val rotationDegrees: Float,
    val scale: Float = 1f,
    val combined: Boolean = false,
    val decoration: TextDecoration? = null,
    internal val emphasis: ReaderTextEmphasis? = null,
)

/** 注音范围属于宿主段落；[glyphs] 的 UTF-16 位置只属于注音串，不构造正文来源。 */
data class ReaderVerticalRuby internal constructor(
    val baseStart: Int,
    val baseEnd: Int,
    val glyphs: List<ReaderVerticalGlyph>,
)

/** 翻页和试排只复制几何，真实 TLR 及来源保持共享。 */
internal fun ReaderLine.translated(delta: Offset): ReaderLine = copy(
    rect = rect.translate(delta), baseline = baseline + delta.y, layoutOrigin = layoutOrigin + delta,
    verticalGlyphs = verticalGlyphs.map { it.translated(delta) },
    verticalRubies = verticalRubies.map { ruby -> ruby.copy(glyphs = ruby.glyphs.map { it.translated(delta) }) },
)

private fun ReaderVerticalGlyph.translated(delta: Offset) = copy(rect = rect.translate(delta), origin = origin + delta)

/** [domPath] 以 EPUB 根元素为起点，使用原始子节点的零基下标。折叠空格可覆盖多个原始码元。 */
data class ReaderSourceRun internal constructor(
    val layoutStart: Int,
    val layoutEnd: Int,
    val firstOffset: Int,
    val endOffset: Int,
    val domPath: List<Int>,
    val domStart: Int,
    val domEnd: Int,
    /** 同一显示空格的其他原文片段，不增加显示或章内字符。 */
    val aliases: List<ReaderSourceAlias> = emptyList(),
)

/** [layoutOffset] 指向所属段落内的一个折叠空格；原文区间仍按各节点独立保存。 */
data class ReaderSourceAlias internal constructor(
    val layoutOffset: Int,
    val domPath: List<Int>,
    val domStart: Int,
    val domEnd: Int,
)

enum class ReaderSourceMarkerKind { Image, HardBreak }

/** 图片占位和硬换行的章内范围。单独成块的图片及段首的 br 可以是零长度锚点。 */
data class ReaderSourceMarker internal constructor(
    val kind: ReaderSourceMarkerKind,
    val layoutOffset: Int,
    val firstOffset: Int,
    val endOffset: Int,
    val domPath: List<Int>?,
    val domStart: Int? = null,
    val domEnd: Int? = null,
)

/** 图片锚定在占位符之前或当前原文插入点。 */
data class ReaderImage internal constructor(
    val anchorOffset: Int,
    val domPath: List<Int>?,
    val cfi: String?,
    val resourcePath: String?,
    val rect: Rect,
    internal val bitmap: ImageBitmap?,
)

internal data class ReaderBackground(
    val color: Color?,
    val rect: Rect,
    val gradient: CssGradient? = null,
    val image: ReaderBackgroundImage? = null,
)

internal data class ReaderTextSlice(
    val layout: TextLayoutResult,
    val origin: Offset,
    val top: Float,
    val bottom: Float,
)

/** 基文范围属于该页 [lineIndex] 行的最终 TLR；注音没有独立的原文/选区位置。 */
internal data class ReaderRuby(
    val layout: TextLayoutResult,
    val origin: Offset,
    val baseStart: Int,
    val baseEnd: Int,
    val lineIndex: Int,
)

/** 在已经转换为 CSS 像素的 Canvas 中绘制页面。 */
fun DrawScope.drawReaderPage(page: ReaderPage) = drawReaderPage(page, null)

internal fun DrawScope.drawReaderPage(page: ReaderPage, paint: ReaderPagePaint?, paintAuthorBackground: Boolean = true) {
    clipRect(right = page.viewportWidth.toFloat(), bottom = page.viewportHeight.toFloat()) {
        if (paintAuthorBackground) {
            drawAuthorPageBackground(page.authorPageBackground, page.authorPageGradient, page.authorPageBackgroundImage)
        }
        for (background in page.backgrounds) {
            background.color?.let { drawRect(it, background.rect.topLeft, background.rect.size) }
            background.image?.let { drawReaderBackgroundImage(it, background.rect) }
            background.gradient?.let { drawReaderGradient(it, background.rect) }
        }
        for (border in page.borders) drawReaderBorder(border)
        for (slice in page.textSlices) {
            clipRect(top = slice.top, bottom = slice.bottom, right = page.viewportWidth.toFloat()) {
                drawText(paint?.layoutFor(slice.layout) ?: slice.layout, topLeft = slice.origin)
            }
        }
        drawReaderTextEmphasis(page, paint)
        for (line in page.lines) for (glyph in line.verticalGlyphs) drawReaderVerticalGlyph(glyph, paint)
        // 注音不受正文单行裁片限制，仍与正文共用整页 viewport 裁切。
        for (ruby in page.rubies) drawText(paint?.layoutFor(ruby.layout) ?: ruby.layout, topLeft = ruby.origin)
        for (line in page.lines) for (ruby in line.verticalRubies) {
            for (glyph in ruby.glyphs) drawReaderVerticalGlyph(glyph, paint)
        }
        for (image in page.images) drawReaderImage(image, paint?.palette)
    }
}

private fun DrawScope.drawReaderVerticalGlyph(glyph: ReaderVerticalGlyph, paint: ReaderPagePaint?) {
    val layout = paint?.layoutFor(glyph.layout) ?: glyph.layout
    withTransform({
        translate(glyph.origin.x, glyph.origin.y)
        rotate(glyph.rotationDegrees, pivot = Offset.Zero)
        scale(glyph.scale, glyph.scale, pivot = Offset.Zero)
    }) { drawText(layout, topLeft = Offset.Zero) }
    if (glyph.emphasis != null) drawReaderVerticalEmphasis(glyph, paint)
    val decoration = glyph.decoration ?: return
    val rect = glyph.rect
    val color = layout.layoutInput.text.spanStyles.lastOrNull {
        it.start == 0 && it.end > 0 && it.item.color != Color.Unspecified
    }?.item?.color ?: layout.layoutInput.style.color
    val stroke = maxOf(1f, layout.layoutInput.style.fontSize.value / 16f)
    if (decoration.contains(TextDecoration.Underline)) {
        val x = rect.left + rect.width * .13f
        drawLine(color, Offset(x, rect.top), Offset(x, rect.bottom), strokeWidth = stroke)
    }
    if (decoration.contains(TextDecoration.LineThrough)) {
        drawLine(color, Offset(rect.center.x, rect.top), Offset(rect.center.x, rect.bottom), strokeWidth = stroke)
    }
}

private fun DrawScope.drawReaderImage(image: ReaderImage, palette: ReaderPaintPalette?) {
    val rect = image.rect
    val bitmap = image.bitmap
    if (bitmap == null) {
        drawRect(palette?.text?.copy(alpha = .094f) ?: Color(0x18000000), rect.topLeft, rect.size)
    } else {
        withTransform({
            translate(rect.left, rect.top)
            scale(rect.width / bitmap.width, rect.height / bitmap.height, pivot = Offset.Zero)
        }) {
            drawImage(bitmap)
        }
    }
}
