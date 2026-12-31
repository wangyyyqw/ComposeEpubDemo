package dev.composeepub.engine

import dev.composeepub.demo.css.DEFAULT_LINE_HEIGHT

/**
 * 阅读字号和段距以 CSS 像素计。文档边距和表格沿用书内字号基准，普通正文使用阅读字号。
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

    internal var typography: ReaderTypography? = null
        private set

    /** 返回新样式，保留原构造参数。空值沿用书内声明，范围重叠时后写的样式优先。 */
    fun withTypography(
        letterSpacingEm: Float? = null,
        firstLineIndentEm: Float? = null,
        overlays: List<EpubTextOverlay> = emptyList(),
    ): EpubTextStyle {
        require(letterSpacingEm == null || letterSpacingEm.isFinite()) { "字距必须为有限数值" }
        require(firstLineIndentEm == null || firstLineIndentEm.isFinite()) { "首行缩进必须为有限数值" }
        val result = EpubTextStyle(fontSize, lineHeightMultiplier, paragraphSpacing, defaultFontFamilies, justifyUnspecifiedProse)
        if (letterSpacingEm != null || firstLineIndentEm != null || overlays.isNotEmpty()) {
            result.typography = ReaderTypography(letterSpacingEm, firstLineIndentEm, overlays.toList())
        }
        return result
    }

    internal val style = EpubReaderStyle(
        this.defaultFontFamilies, lineHeightMultiplier, justifyUnspecifiedProse, fontSize, paragraphSpacing,
    )
}

/** 同章原文的半开区间。起止均为点 CFI，字号倍率相对命中处字号，字距相对最终字号。 */
data class EpubTextOverlay(
    val startCfi: String,
    val endCfi: String,
    val fontSizeScale: Float = 1f,
    val letterSpacingEm: Float? = null,
    val fontWeight: Int? = null,
    val italic: Boolean? = null,
    val fontFamily: String? = null,
) {
    init {
        require(startCfi.isNotBlank() && endCfi.isNotBlank()) { "局部样式需要起止 CFI" }
        require(fontSizeScale in .75f..2f) { "局部字号倍率须在 0.75 到 2 之间" }
        require(letterSpacingEm == null || letterSpacingEm in -0.05f..0.2f) { "局部字距须在 -0.05 到 0.2 em 之间" }
        require(fontWeight == null || fontWeight in 1..1000) { "字重须在 1 到 1000 之间" }
        require(fontFamily == null || fontFamily.isNotBlank()) { "字体名称不能为空白" }
    }
}

internal data class ReaderTypography(
    val letterSpacingEm: Float?,
    val firstLineIndentEm: Float?,
    val overlays: List<EpubTextOverlay>,
) {
    fun appendFingerprint(output: StringBuilder) = with(output) {
        append(";em=").append(letterSpacingEm).append('/').append(firstLineIndentEm)
        for (range in overlays) {
            for (key in listOf(range.startCfi, range.endCfi, range.fontFamily.orEmpty())) {
                append(';').append(key.length).append(':').append(key)
            }
            append(';').append(range.fontSizeScale).append('/').append(range.letterSpacingEm)
            append('/').append(range.fontWeight).append('/').append(range.italic)
        }
    }
}
