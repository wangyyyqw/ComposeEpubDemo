package dev.composeepub.demo.ui

/** 纸面内部的正文边距，单位为 CSS px；不包含安全区、纸外框或页眉页脚。 */
internal data class ReaderContentMargins(
    val left: Float = 20f,
    val top: Float = 16f,
    val right: Float = 20f,
    val bottom: Float = 16f,
) {
    init {
        left.requireWithin(HorizontalRange, "左边距")
        right.requireWithin(HorizontalRange, "右边距")
        top.requireWithin(VerticalRange, "上边距")
        bottom.requireWithin(VerticalRange, "下边距")
    }

    companion object {
        val HorizontalRange = 0f..48f
        val VerticalRange = 0f..60f
    }
}

/** 正文排版的持久设置；作者字号基准与用户目标字号分开传入 CSS。 */
internal data class ReaderPreferences(
    val fontSizePx: Float = 17f,
    val lineHeightMultiplier: Float = 1.6f,
    val margins: ReaderContentMargins = ReaderContentMargins(),
    val paragraphSpacingPx: Float = DefaultParagraphSpacing,
    val appearance: ReaderAppearance = ReaderAppearance(),
    val fullScreenTapNext: Boolean = false,
    val keepScreenOn: Boolean = false,
    val volumeKeyPaging: Boolean = false,
) {
    init {
        fontSizePx.requireWithin(FontSizeRange, "字号")
        lineHeightMultiplier.requireWithin(LineHeightRange, "行高")
        paragraphSpacingPx.requireWithin(ParagraphSpacingRange, "段距")
    }

    companion object {
        const val DefaultParagraphSpacing = 10f
        val ParagraphSpacingRange = 0f..40f
        val FontSizeRange = 12f..32f
        val LineHeightRange = 1.2f..3f
    }

    fun resetTypography(): ReaderPreferences = copy(fontSizePx = 17f, lineHeightMultiplier = 1.6f,
        margins = ReaderContentMargins(), paragraphSpacingPx = DefaultParagraphSpacing)
}

private fun Float.requireWithin(range: ClosedFloatingPointRange<Float>, label: String) {
    require(isFinite() && this in range) { "$label 必须在 ${range.start} 到 ${range.endInclusive} 之间" }
}
