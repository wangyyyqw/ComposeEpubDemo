package dev.composeepub.demo.css

import dev.composeepub.demo.css.CssProperty.*

internal data class CssBoxShadow(
    val x: Float, val y: Float, val blur: Float, val spread: Float, val color: UInt, val inset: Boolean,
    val usesCurrentColor: Boolean,
) {
    val visibleOnBox = color shr 24 != 0u && (x != 0f || y != 0f || blur != 0f || spread != 0f)
}

internal data class CssBoxDecoration(
    val shadows: List<CssBoxShadow>, val outline: CssBorderSide, val offset: Float,
) {
    val visible get() = shadows.isNotEmpty() || outline.effectiveWidth > 0f
}

private data class ShadowSpec(val lengths: List<CssMeasure>, val color: UInt?, val inset: Boolean) {
    fun resolve(font: Float, root: Float, current: UInt): CssBoxShadow {
        fun px(index: Int) = lengths.getOrNull(index)?.length(font, root)?.value ?: 0f
        return CssBoxShadow(px(0), px(1), px(2).coerceAtLeast(0f), px(3), color ?: current, inset, color == null)
    }
}

internal fun cssDecorationLength(word: String) =
    cssMeasure(word)?.takeUnless { it.unit == CssUnit.Percent || it.calculation?.hasPercent == true }

private data class ShadowList(val layers: List<ShadowSpec>) {
    fun resolve(font: Float, root: Float, current: UInt) = layers.map { it.resolve(font, root, current) }
}

/** 声明按整组级联，任一层无效时保留上一条有效声明。 */
internal fun cssBoxShadow(value: String, text: Boolean = false): Any? {
    if (value == "none") return CssKeyword.None
    return ShadowList(value.cssSplit(",").map { parseShadowLayer(it, text) ?: return null })
}

private fun parseShadowLayer(value: String, text: Boolean): ShadowSpec? {
    val lengths = mutableListOf<CssMeasure>()
    var inset = false
    var color: Any? = null
    var ended = false
    for (word in value.cssWords()) {
        val length = cssDecorationLength(word)
        if (length != null) {
            if (ended) return null
            lengths.add(length)
            continue
        }
        ended = lengths.isNotEmpty()
        if (!text && word == "inset" && !inset) inset = true
        else if (color == null) color = cssColor(word) ?: return null
        else return null
    }
    val limit = if (text) 3 else 4
    if (lengths.size !in 2..limit || (lengths.getOrNull(2)?.value ?: 0f) < 0f) return null
    return ShadowSpec(lengths, color as? UInt, inset)
}

/** 继承计算后的长度。仅在当前色变化时复制列表，显式同色的层保持不变。 */
private fun List<CssBoxShadow>.inheritShadows(current: UInt): List<CssBoxShadow> {
    var changed: MutableList<CssBoxShadow>? = null
    for (i in indices) {
        val layer = this[i]
        if (!layer.usesCurrentColor || layer.color == current) continue
        if (changed == null) changed = toMutableList()
        changed[i] = layer.copy(color = current)
    }
    return changed ?: this
}

internal fun CssCascade.textShadows(parent: List<CssBoxShadow>, color: UInt?, font: Float, root: Float): List<CssBoxShadow> {
    val declaration = winner(TextShadow)
    val current = color ?: 0xFF000000u
    if (declaration.inherits(TextShadow)) return parent.inheritShadows(current)
    return (declaration?.value as? ShadowList)?.resolve(font, root, current).orEmpty()
}

internal fun CssCascade.boxDecoration(parent: CssBoxDecoration?, color: UInt?, font: Float, root: Float): CssBoxDecoration? {
    val rawShadow = winner(BoxShadow)?.value
    val width = winner(OutlineWidth)?.value
    val style = winner(OutlineStyle)?.value
    val ink = winner(OutlineColor)?.value
    val offset = winner(OutlineOffset)?.value
    if (rawShadow == null && width == null && style == null && ink == null && offset == null) return null
    val current = color ?: 0xFF000000u
    val shadows = when (rawShadow) {
        CssKeyword.Inherit -> parent?.shadows.orEmpty().inheritShadows(current)
        is ShadowList -> rawShadow.resolve(font, root, current)
        else -> emptyList()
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
    return CssBoxDecoration(shadows, line, length(offset, parent?.offset, 0f))
}
