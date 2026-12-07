package dev.composeepub.demo.css

enum class CssBoxSizing { ContentBox, BorderBox }

enum class CssBorderStyle { None, Hidden, Solid, Double, Dotted, Dashed, Groove, Ridge, Inset, Outset }

/** `border-image-repeat` 的边条填充方式（CSS Backgrounds §6.3）。 */
enum class CssBorderImageRepeat { Stretch, Repeat, Round, Space }

/**
 * `border-image` 的九宫格边图。
 *
 * 真书常见 `border: 20px solid transparent; border-image: url(frame.png)
 * 50 repeat` 做章首花纹框。切割量为像素；[slicePercent] 为 true 时是 0..1
 * 的图片尺寸比例。
 */
data class CssBorderImage(
    val url: String,
    val sliceTop: Float,
    val sliceRight: Float,
    val sliceBottom: Float,
    val sliceLeft: Float,
    val slicePercent: Boolean = false,
    val repeat: CssBorderImageRepeat = CssBorderImageRepeat.Stretch,
    val fill: Boolean = false,
)

data class CssBorderSide(
    val width: Float = 3f,
    val style: CssBorderStyle = CssBorderStyle.None,
    /** ARGB；直接构造时的 null 跟随本元素文字色，计算样式会解算 currentColor。 */
    val color: UInt? = null,
) {
    val effectiveWidth: Float get() = if (style == CssBorderStyle.None || style == CssBorderStyle.Hidden) 0f else width
}

data class CssBorders(
    val top: CssBorderSide = CssBorderSide(),
    val right: CssBorderSide = CssBorderSide(),
    val bottom: CssBorderSide = CssBorderSide(),
    val left: CssBorderSide = CssBorderSide(),
) {
    val horizontal: Float get() = left.effectiveWidth + right.effectiveWidth
    val vertical: Float get() = top.effectiveWidth + bottom.effectiveWidth
}

/**
 * 以包含块宽度解算内容盒宽，availableWidth 为尚未扣除此盒外边距的可用宽。
 * 作者显式宽度可以溢出；min/max 先限上界、再限下界，与原引擎一致。
 */
fun CssStyle.resolveBoxWidth(containingWidth: Float, availableWidth: Float = containingWidth): Float {
    val inset = padding.left.resolve(containingWidth) + padding.right.resolve(containingWidth) + border.horizontal
    val auto = availableWidth - margin.left.resolve(containingWidth) - margin.right.resolve(containingWidth) - inset
    return CssBoxAxis(containingWidth, inset, boxSizing).resolve(width, auto, minWidth, maxWidth)
}

/** 百分比内边距基于包含块宽；未确定的包含块高度沿用原引擎的宽度基准。 */
fun CssStyle.resolveBoxHeight(containingWidth: Float, measuredHeight: Float, containingHeight: Float? = null): Float {
    val inset = padding.top.resolve(containingWidth) + padding.bottom.resolve(containingWidth) + border.vertical
    return CssBoxAxis(containingHeight ?: containingWidth, inset, boxSizing, containingWidth).resolve(height, measuredHeight, minHeight, maxHeight)
}

private class CssBoxAxis(
    private val reference: Float, private val inset: Float, private val sizing: CssBoxSizing,
    private val calcReference: Float = reference,
) {
    fun resolve(declared: CssLength?, auto: Float, minimum: CssLength?, maximum: CssLength?): Float {
        var result = declared?.let(::bound) ?: auto.coerceAtLeast(0f)
        maximum?.let(::bound)?.let { result = minOf(result, it) }
        minimum?.let(::bound)?.let { result = maxOf(result, it) }
        return result
    }

    private fun bound(length: CssLength): Float? = length.resolveOrNull(if (length.calculation == null) reference else calcReference)?.let { value ->
        (value - if (sizing == CssBoxSizing.BorderBox) inset else 0f).coerceAtLeast(0f)
    }
}
