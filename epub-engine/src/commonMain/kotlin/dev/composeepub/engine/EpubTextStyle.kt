package dev.composeepub.engine

import dev.composeepub.demo.css.DEFAULT_LINE_HEIGHT

/**
 * 阅读字号和段距以 CSS 像素计。书内固定字号和排版间距乘以 fontSize / 16，字号为空时不缩放。
 * 正文行高倍率和段距为空时沿用书内声明，未声明行高时按字体度量。
 */
class EpubTextStyle(
    val fontSize: Float? = null,
    val lineHeightMultiplier: Float? = DEFAULT_LINE_HEIGHT,
    val paragraphSpacing: Float? = null,
    defaultFontFamilies: List<String> = listOf("serif"),
    val justifyUnspecifiedProse: Boolean = true,
) {
    val defaultFontFamilies: List<String> = defaultFontFamilies.toList()

    init {
        require(fontSize == null || fontSize.isFinite() && fontSize > 0f) { "字号必须为正数" }
        require(lineHeightMultiplier == null || lineHeightMultiplier.isFinite() && lineHeightMultiplier > 0f) {
            "行高倍率必须为正数"
        }
        require(paragraphSpacing == null || paragraphSpacing.isFinite() && paragraphSpacing >= 0f) {
            "段距必须为非负数"
        }
        require(defaultFontFamilies.none(String::isBlank)) { "字体名称不能为空白" }
    }

    internal val style = EpubReaderStyle(
        this.defaultFontFamilies, lineHeightMultiplier, justifyUnspecifiedProse, fontSize, paragraphSpacing,
    )
}
