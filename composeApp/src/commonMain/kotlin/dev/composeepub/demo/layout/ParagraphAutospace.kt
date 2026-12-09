package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssStyle

/** 与冻结 layoutFingerprint 一样比较段落根，不因 run 覆盖全文而改用其自身作基准。 */
internal class ParagraphAutospace(private val style: CssStyle, private val width: Float) {
    var allowed: Boolean = true
        private set
    private var previousRun: CssStyle? = null

    fun include(run: CssStyle) {
        if (!allowed || run === previousRun) return
        previousRun = run
        if (run.verticalAlignShift(style.fontSize, run.lineHeight ?: run.fontSize) != 0f ||
            !run.sameAutospaceLayout(style, width)) allowed = false
    }
}

/** 仅保留现有 CSS 模型中对应冻结文字指纹的输入；颜色、装饰与背景不参与。 */
private fun CssStyle.sameAutospaceLayout(other: CssStyle, width: Float): Boolean =
    fontSize == other.fontSize && lineHeight == other.lineHeight &&
        letterSpacing == other.letterSpacing && wordSpacing == other.wordSpacing &&
        textAlign == other.textAlign && textIndentLength.resolve(width) == other.textIndentLength.resolve(width) &&
        textTransform == other.textTransform && whiteSpace == other.whiteSpace &&
        fontWeight == other.fontWeight && italic == other.italic && fontFamilies == other.fontFamilies &&
        fontVariantCaps == other.fontVariantCaps && fontKerning == other.fontKerning &&
        fontVariantLigatures == other.fontVariantLigatures && fontFeatureSettings == other.fontFeatureSettings &&
        fontStretch == other.fontStretch && (fontSizeAdjust ?: 0f) == (other.fontSizeAdjust ?: 0f) &&
        textLayoutDisplay == other.textLayoutDisplay && visibility == other.visibility &&
        textAutospace == other.textAutospace && textSpacingTrim == other.textSpacingTrim && textJustify == other.textJustify &&
        textAlignLast == other.textAlignLast && initialLetterLines == other.initialLetterLines &&
        tabSize == other.tabSize && lineBreak == other.lineBreak && textCombineUpright == other.textCombineUpright &&
        writingMode == other.writingMode && textOrientation == other.textOrientation &&
        hyphens == other.hyphens && wordBreak == other.wordBreak && overflowWrap == other.overflowWrap &&
        direction == other.direction
