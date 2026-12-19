package dev.composeepub.demo.css

import dev.composeepub.demo.css.CssProperty.*

internal data class CssBoxShadow(
    val x: Float, val y: Float, val blur: Float, val spread: Float, val color: UInt, val inset: Boolean,
)

internal data class CssBoxDecoration(
    val shadow: CssBoxShadow?, val outline: CssBorderSide, val offset: Float,
) {
    val visible get() = shadow != null || outline.effectiveWidth > 0f
}

private data class ShadowSpec(val lengths: List<CssMeasure>, val color: Any, val inset: Boolean) {
    fun resolve(font: Float, root: Float, current: UInt): CssBoxShadow {
        fun px(index: Int) = lengths.getOrNull(index)?.length(font, root)?.value ?: 0f
        return CssBoxShadow(px(0), px(1), px(2).coerceAtLeast(0f), px(3), color as? UInt ?: current, inset)
    }
}

internal fun cssDecorationLength(word: String) =
    cssMeasure(word)?.takeUnless { it.unit == CssUnit.Percent || it.calculation?.hasPercent == true }

/** CSS 文本/盒阴影按逗号分层；文本阴影保留全部层，盒阴影仍只绘制首层。 */
internal fun cssBoxShadow(value: String, text: Boolean = false): Any? {
    if (value == "none") return CssKeyword.None
    if (!text) return parseShadowLayer(value.cssSplit(",").first(), text = false)
    val layers = value.cssSplit(",")
    val parsed = layers.map { parseShadowLayer(it, text = true) ?: return null }
    return parsed
}

private fun parseShadowLayer(value: String, text: Boolean): ShadowSpec? {
    val lengths = mutableListOf<CssMeasure>()
    var inset = false
    var color: Any? = null
    for (word in value.cssWords()) {
        val length = cssDecorationLength(word)
        when {
            word == "inset" && !inset && !text -> inset = true
            length != null -> lengths.add(length)
            color == null -> color = cssColor(word) ?: return null
            else -> return null
        }
    }
    if (lengths.size !in 2..4) return null
    if (text && (lengths.size > 3 || (lengths.getOrNull(2)?.value ?: 0f) < 0f)) return null
    return ShadowSpec(lengths, color ?: if (text) CssKeyword.CurrentColor else 0xFF000000u, inset)
}

internal fun CssCascade.textShadows(parent: List<CssBoxShadow>, color: UInt?, font: Float, root: Float): List<CssBoxShadow> {
    val declaration = winner(TextShadow)
    if (declaration.inherits(TextShadow)) return parent
    val layers = declaration?.value as? List<*> ?: return emptyList()
    return layers.filterIsInstance<ShadowSpec>().map { it.resolve(font, root, color ?: 0xFF000000u) }
}

internal fun CssCascade.boxDecoration(parent: CssBoxDecoration?, color: UInt?, font: Float, root: Float): CssBoxDecoration? {
    val rawShadow = winner(BoxShadow)?.value
    val width = winner(OutlineWidth)?.value
    val style = winner(OutlineStyle)?.value
    val ink = winner(OutlineColor)?.value
    val offset = winner(OutlineOffset)?.value
    if (rawShadow == null && width == null && style == null && ink == null && offset == null) return null
    val current = color ?: 0xFF000000u
    val shadow = when (rawShadow) {
        CssKeyword.Inherit -> parent?.shadow
        is ShadowSpec -> rawShadow.resolve(font, root, current)
        else -> null
    }
    fun length(value: Any?, inherited: Float?, default: Float) = when (value) {
        CssKeyword.Inherit -> inherited ?: default
        is CssMeasure -> value.length(font, root).value
        else -> default
    }
    val line = CssBorderSide(
        length(width, parent?.outline?.width, 3f).coerceAtLeast(0f),
        (if (style == CssKeyword.Inherit) parent?.outline?.style else style as? CssBorderStyle) ?: CssBorderStyle.None,
        (if (ink == CssKeyword.Inherit) parent?.outline?.color else ink as? UInt) ?: current,
    )
    return CssBoxDecoration(shadow, line, length(offset, parent?.offset, 0f))
}
