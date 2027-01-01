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

/** 自动外边距需要最终边框盒宽度。仅知道百分比基准时尚无确定值，预测宽度时贡献为零。 */
private enum class DeferredLength : CssCalcExpression {
    AutoMargin, FitContent;

    override val hasPercent = false
    override fun evaluate(font: Float, root: Float, percent: Float): Float? = null
}

internal val autoMargin = CssLength(0f, CssLengthUnit.Px, CssCalculation(DeferredLength.AutoMargin, 0f, 0f))
// 与自动外边距一样，内容宽度须等段落测量后才能确定。
internal val fitContentWidth = CssLength(0f, CssLengthUnit.Px, CssCalculation(DeferredLength.FitContent, 0f, 0f))

internal fun CssStyle.resolveBlockMargins(containingWidth: Float, borderWidth: Float, replaced: Boolean): CssInsets {
    val leftAuto = margin.left == autoMargin
    val rightAuto = margin.right == autoMargin
    if (!leftAuto && !rightAuto) return margin
    if (!allowsAutoMargins(replaced)) return margin
    val remaining = containingWidth - borderWidth
    val share = when {
        leftAuto && rightAuto -> CssLength(remaining.coerceAtLeast(0f) / 2f)
        leftAuto -> CssLength((remaining - margin.right.resolve(containingWidth)).coerceAtLeast(0f))
        else -> CssLength((remaining - margin.left.resolve(containingWidth)).coerceAtLeast(0f))
    }
    return margin.copy(left = if (leftAuto) share else margin.left, right = if (rightAuto) share else margin.right)
}

private fun CssStyle.allowsAutoMargins(replaced: Boolean): Boolean {
    if (float != CssFloat.None || position == CssPosition.Absolute || position == CssPosition.Fixed) return false
    return when (display) {
        CssDisplay.Block, CssDisplay.ListItem, CssDisplay.Table, CssDisplay.Flex, CssDisplay.Grid, CssDisplay.TableCaption -> true
        // 只有独立成块的自然宽图片在此参与分配，普通行内图片由段落排版。
        CssDisplay.Inline, CssDisplay.InlineBlock -> replaced && width == null
        else -> false
    }
}

/**
 * 以包含块宽度解算内容盒宽，availableWidth 为尚未扣除此盒外边距的可用宽。
 * 作者显式宽度可以溢出；min/max 先限上界、再限下界，与原引擎一致。
 */
fun CssStyle.resolveBoxWidth(containingWidth: Float, availableWidth: Float = containingWidth): Float {
    val inset = padding.left.resolve(containingWidth) + padding.right.resolve(containingWidth) + border.horizontal
    val auto = availableWidth - margin.left.resolve(containingWidth) - margin.right.resolve(containingWidth) - inset
    return resolveContentWidth(containingWidth, inset, auto)
}

/** 只收紧双侧居中盒。百分宽面板由内距挤出版心时收紧，作者明确超宽或裁剪的盒子仍保留原宽。 */
internal fun CssStyle.resolveFlowWidth(containingWidth: Float): Float {
    val content = resolveBoxWidth(containingWidth)
    if (!usesReaderStyle || width == null || margin.left != autoMargin ||
        margin.right != autoMargin || writingMode != CssWritingMode.HorizontalTb ||
        display != CssDisplay.Block && display != CssDisplay.ListItem || !allowsAutoMargins(false)
    ) return content
    val inset = padding.left.resolve(containingWidth) + padding.right.resolve(containingWidth) + border.horizontal
    if (width.isPercentBased() && (width.unit != CssLengthUnit.Percent || width.value > 100f ||
            clipOverflow || borderImage != null || position != CssPosition.Static || inset >= containingWidth)
    ) return content
    val available = (containingWidth - inset).coerceAtLeast(0f)
    if (content <= available) return content
    val minimum = minWidth?.let { CssBoxAxis(containingWidth, inset, boxSizing).bound(it) }
    return maxOf(available, minimum ?: 0f)
}

internal fun CssStyle.resolveContentWidth(containingWidth: Float, inset: Float, auto: Float): Float =
    CssBoxAxis(containingWidth, inset, boxSizing).resolve(width, auto, minWidth, maxWidth)

/** 比例转换以内容尺寸为输入和输出，作者声明的边框盒先补齐两轴的内边距与边框。 */
internal class CssRatioBox(
    private val ratio: Float, sizing: CssBoxSizing, horizontal: Float, vertical: Float,
) {
    private val x = if (sizing == CssBoxSizing.BorderBox) horizontal else 0f
    private val y = if (sizing == CssBoxSizing.BorderBox) vertical else 0f

    fun widthFrom(height: Float): Float = ((height + y) * ratio - x).coerceAtLeast(0f)
    fun heightFrom(width: Float): Float = ((width + x) / ratio - y).coerceAtLeast(0f)
}

/** 阅读文字按实测行框保留空间。定位、浮动和显式裁剪仍由作者控制。 */
internal val CssStyle.canGrowForReaderText: Boolean
    get() = usesReaderStyle && position == CssPosition.Static && float == CssFloat.None &&
        writingMode == CssWritingMode.HorizontalTb && !overflow.clipsY && clipPath == null &&
        (height != null || maxHeight != null)

internal fun CssLength?.isPercentBased() = this?.unit == CssLengthUnit.Percent || this?.calculation?.hasPercent == true

/** 普通流的百分比高度只沿确定高度链求值，自动高度中间盒切断该链。 */
internal fun CssStyle.withHeightBasis(containingHeight: Float?): CssStyle {
    if (containingHeight != null ||
        !height.isPercentBased() && !minHeight.isPercentBased() && !maxHeight.isPercentBased()
    ) return this
    return copy(
        height = height.takeUnless { it.isPercentBased() },
        minHeight = minHeight.takeUnless { it.isPercentBased() },
        maxHeight = maxHeight.takeUnless { it.isPercentBased() },
    )
}

/** 百分比内边距仍基于包含块宽，缺少高度基准时按内容高度布局。 */
fun CssStyle.resolveBoxHeight(containingWidth: Float, measuredHeight: Float, containingHeight: Float? = null): Float {
    val inset = padding.top.resolve(containingWidth) + padding.bottom.resolve(containingWidth) + border.vertical
    val sizing = withHeightBasis(containingHeight)
    return CssBoxAxis(containingHeight ?: 0f, inset, boxSizing)
        .resolve(sizing.height, measuredHeight, sizing.minHeight, sizing.maxHeight)
}

internal class CssBoxAxis(
    private val reference: Float, private val inset: Float, private val sizing: CssBoxSizing,
) {
    fun resolve(declared: CssLength?, auto: Float, minimum: CssLength?, maximum: CssLength?): Float {
        var result = declared?.let(::bound) ?: auto.coerceAtLeast(0f)
        maximum?.let(::bound)?.let { result = minOf(result, it) }
        minimum?.let(::bound)?.let { result = maxOf(result, it) }
        return result
    }

    fun bound(length: CssLength): Float? = length.resolveOrNull(reference)?.let { value ->
        (value - if (sizing == CssBoxSizing.BorderBox) inset else 0f).coerceAtLeast(0f)
    }
}
