package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssListStyleType
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssDisplay

/** 是否禁裁由实际marker决定；没有marker的list-item与普通文字共用裁边资格。 */
internal fun CssStyle.listTextEdgeStyle(): CssStyle = if (display == CssDisplay.ListItem) copy(display = CssDisplay.Block) else this

/** 标记只属于实际首行，不占正文码元；测量和正式绘制共用同一个载荷。 */
internal data class ReaderListMarker(
    val text: String,
    val ownerPath: List<Int>?,
    val layout: TextLayoutResult,
    val shape: CssListStyleType?,
    val paint: ReaderPaintStyle,
    val image: ImageBitmap? = null,
    val outsideInset: Float = 0f,
) {
    val insideIndent: Float get() = (if (shape != null) layout.layoutInput.style.fontSize.value * 1.067f
        else layout.multiParagraph.getLineWidth(0)) + layout.layoutInput.style.fontSize.value * .333f
}

/** 冻结列表从1起算；start/value/reversed没有参与冻结计数，不能额外改写序号。 */
internal class ListMarkerContext(val ordered: Boolean, val depth: Int) {
    private var counter = 0

    fun next(style: CssStyle): String {
        if (ordered) counter++
        return when (style.listStyleType) {
            CssListStyleType.None -> ""
            CssListStyleType.Custom -> style.listStyleString.orEmpty()
            CssListStyleType.LowerRoman -> roman(if (ordered) counter else ++counter).lowercase() + "."
            CssListStyleType.UpperRoman -> roman(if (ordered) counter else ++counter) + "."
            CssListStyleType.LowerAlpha -> alpha(if (ordered) counter else ++counter).lowercase() + "."
            CssListStyleType.UpperAlpha -> alpha(if (ordered) counter else ++counter) + "."
            CssListStyleType.Circle -> if (ordered) "○$counter." else "○"
            CssListStyleType.Square -> if (ordered) "▪$counter." else "▪"
            CssListStyleType.Decimal -> "${if (ordered) counter else ++counter}."
            CssListStyleType.Disc -> if (ordered) "$counter." else listOf("•", "○", "▪")[depth.coerceIn(0, 2)]
        }
    }
}

internal class ListMarkerLayout(
    private val measurer: TextMeasurer,
    private val fontFamilyFor: (List<String>) -> FontFamily?,
) {
    fun prepare(text: String, ownerPath: List<Int>?, style: CssStyle, background: UInt?, image: ImageBitmap?): ReaderListMarker {
        val resolver = fontFamilyFor as? FontRunResolver
        val family = if (resolver != null) resolver.resolve(style.fontFamilies, style.fontStretch)
            else fontFamilyFor(style.fontFamilies)
        val weight = FontWeight(style.fontWeight)
        val fontStyle = if (style.italic) FontStyle.Italic else FontStyle.Normal
        val usedSize = if (style.fontSizeAdjust == null) style.fontSize else style.usedFontSize(
            resolver?.xHeightRatio(style.fontFamilies, weight, fontStyle))
        val projected = (resolver as? FontSubsetResolver)?.project(text, style) ?: AnnotatedString(text)
        val layout = withTextStyleCache { measurer.measure(
            projected, TextStyle(
                fontFamily = family ?: style.fontFamilies.composeFamily(),
                fontSize = usedSize.sp, fontWeight = weight, fontStyle = fontStyle,
                fontFeatureSettings = style.fontFeatureSettings(),
                lineHeight = style.lineHeight?.sp ?: TextUnit.Unspecified,
                lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
                letterSpacing = style.letterSpacing.sp,
            ), softWrap = false, density = cssDensity, layoutDirection = LayoutDirection.Ltr,
        ) }
        val shape = if (style.listStyleType == CssListStyleType.Custom) null else when (text) {
            "•" -> CssListStyleType.Disc
            "○" -> CssListStyleType.Circle
            "▪" -> CssListStyleType.Square
            else -> null
        }
        return ReaderListMarker(text, ownerPath, layout, shape,
            ReaderPaintStyle(style.color ?: 0xff24211eu, background, style.hasExplicitTextColor), image)
    }
}

internal fun List<MeasuredLine>.withListMarker(marker: ReaderListMarker?): List<MeasuredLine> {
    if (marker == null) return this
    return mapIndexed { index, measured -> measured.copy(
        line = if (index == 0) measured.line.copy(listMarker = marker) else measured.line,
        box = measured.box.copy(trimTop = 0f, bottomEdge = null, trimMargin = false),
    ) }
}

/** 文字标记与首行缩进共用实测字宽和间隔，几何符号保留原有的 20px 槽宽。 */
internal fun DrawScope.drawReaderListMarker(line: ReaderLine, marker: ReaderListMarker, palette: ReaderPaintPalette?, preserveExplicit: Boolean) {
    val size = marker.layout.layoutInput.style.fontSize.value
    val color = palette?.textColor(marker.paint, preserveExplicit) ?: Color(marker.paint.color.toInt())
    val image = marker.image
    if (image != null) {
        val scale = minOf(size / image.width, size / image.height)
        val left = maxOf(1f, line.rect.left - image.width * scale)
        val top = line.rect.top + (line.rect.height - image.height * scale) / 2
        withTransform({ translate(left, top); scale(scale, scale, Offset.Zero) }) { drawImage(image) }
        return
    }
    val top = line.rect.top + (line.rect.height - marker.layout.size.height) / 2f
    if (marker.shape == null) {
        val left = line.rect.left - marker.outsideInset - marker.insideIndent
        withTextStyleCache { drawText(marker.layout, color = color, topLeft = Offset(left, top)) }
        return
    }
    val left = maxOf(1f, line.rect.left - 20f)
    val diameter = size * .4f
    // 几何标记用实际字母基线，扣除整数行框与字形上沿的偏移。
    val cursor = marker.layout.getCursorRect(0)
    val baseline = top + marker.layout.firstBaseline - cursor.top
    val corner = Offset(left, baseline - size * .43f - diameter / 2)
    val bounds = Size(diameter, diameter)
    // 与正文共用分片覆盖，保留小数裁剪对椭圆抗锯齿的影响。
    clipRect(top = line.rect.top, bottom = line.rect.bottom) {
        when (marker.shape) {
            CssListStyleType.Disc -> drawOval(color, corner, bounds)
            CssListStyleType.Circle -> drawOval(color, corner, bounds, style = Stroke(maxOf(1f, size / 16)))
            CssListStyleType.Square -> drawRect(color, corner, bounds)
            else -> Unit
        }
    }
}

private fun alpha(value: Int): String = buildString {
    var count = value
    while (count > 0) { count--; append('A' + count % 26); count /= 26 }
}.reversed()

private fun roman(value: Int): String {
    if (value !in 1..3999) return value.toString()
    var count = value
    return buildString {
        for ((amount, symbol) in listOf(1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC",
            50 to "L", 40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I")) {
            while (count >= amount) { append(symbol); count -= amount }
        }
    }
}
