package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssTextJustify

/** Unicode 字簇的 UTF-16 边界，包含首尾；平台复用已存在的 ICU。 */
internal expect fun justifyGraphemeBoundaries(text: String, checkCancellation: () -> Unit): List<Int>

/** 与字体逐簇投影、标点挤压共用的字簇结束偏移；不含开头的 0。 */
internal fun graphemeClusterEnds(text: String, checkCancellation: () -> Unit = {}): List<Int> =
    justifyGraphemeBoundaries(text, checkCancellation).drop(1)

/** 整行都在此范围内时，一个 UTF-16 码元就是一个字簇。 */
internal fun Char.isSimpleGrapheme(): Boolean =
    this in '\u0020'..'\u007e' || this in '\u3000'..'\u3029' || this in '\u3400'..'\u9fff' ||
        this in '\uff01'..'\uff60' || this in '\uffe0'..'\uffe6'

/** 冻结返回 gap 左字簇起点；复杂左字簇不施加可能累计多次的 letterSpacing。 */
internal fun cjkJustifyGapOffsets(
    source: String, mode: CssTextJustify = CssTextJustify.Auto, checkCancellation: () -> Unit = {},
): List<Int> {
    val text = source.trimEnd { it in '\u0009'..'\u000d' || it == '\u0020' || it == '\u0085' || it == '\u00a0' ||
        it == '\u1680' || it in '\u2000'..'\u200a' || it in '\u2028'..'\u2029' || it == '\u202f' ||
        it == '\u205f' || it == '\u3000' || it == '\ufeff' }
    if (text.length < 2) return emptyList()
    val simple = text.all {
        checkCancellation()
        it.isSimpleGrapheme()
    }
    val boundaries = if (simple) (0..text.length).toList() else justifyGraphemeBoundaries(text, checkCancellation)
    val hasCjk = text.indices.any { checkCancellation(); text.justifyCodePointAt(it).isJustifyCjk() }
    return buildList {
        for (index in 0 until boundaries.size - 2) {
            checkCancellation()
            val start = boundaries[index]
            val next = boundaries[index + 1]
            val left = text.justifyCodePointAt(start)
            val right = text.justifyCodePointAt(next)
            if (next - start != if (left > 0xffff) 2 else 1) continue
            if (left.isJustifyBoundary() || right.isJustifyBoundary()) continue
            val stretch = when (mode) {
                CssTextJustify.InterWord -> left == 0x20
                CssTextJustify.InterCharacter, CssTextJustify.Distribute -> true
                CssTextJustify.Auto, CssTextJustify.JustifyAll ->
                    if (hasCjk) !(left.isJustifyWordPart() && right.isJustifyWordPart()) else left == 0x20
            }
            if (stretch) add(start)
        }
    }
}

internal fun String.justifyCodePointAt(offset: Int): Int {
    val first = this[offset]
    val second = getOrNull(offset + 1)
    return if (first.isHighSurrogate() && second?.isLowSurrogate() == true) {
        0x10000 + ((first.code - 0xd800) shl 10) + second.code - 0xdc00
    } else first.code
}

private fun Int.isJustifyBoundary() = this == 0x0a || this == 0x0d || this == 0xfffc || this == 0x200b

internal fun Int.isJustifyWordPart() = this in 0x21..0x7e || this in 0xc0..0x24f ||
    this in 0x370..0x4ff || this == 0x2019

private fun Int.isJustifyCjk() = this in 0x4e00..0x9fff || this in 0x3400..0x4dbf ||
    this in 0xf900..0xfaff || this in 0x20000..0x2fa1f || this in 0x3000..0x30ff ||
    this in 0xac00..0xd7af || this in 0xff00..0xffef
