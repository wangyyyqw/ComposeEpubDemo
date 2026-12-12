package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.AnnotatedString

internal data class ReaderPaintPalette(val background: Color, val text: Color, val inkMode: Boolean = false)

internal fun inkForegroundColor(background: Color): Color =
    if (background.luminance() < .5f) Color.White else Color.Black

/** 与几何样式分开的绘制来源；背景仅描述已经实际绘制的作者色，不注入主题底色。 */
internal data class ReaderPaintStyle(val color: UInt, val background: UInt?, val explicit: Boolean) {
    fun encode(): String = "${color.toString(16)}:${background?.toString(16).orEmpty()}:${if (explicit) 1 else 0}"

    companion object {
        fun decode(value: String): ReaderPaintStyle {
            val parts = value.split(':')
            return ReaderPaintStyle(parts[0].toUInt(16), parts[1].takeIf(String::isNotEmpty)?.toUInt(16), parts[2] == "1")
        }
    }
}

internal const val ReaderPaintAnnotation = "reader-paint-source"

internal fun readerPaintBackground(under: UInt?, over: UInt?): UInt? = when {
    over == null -> under
    under == null -> over
    else -> Color(over.toInt()).compositeOver(Color(under.toInt())).toArgb().toUInt()
}

/** 镜像冻结 renderer 的普通主题策略；透明字和有作者整页背景的显式字色不被复活。 */
internal fun ReaderPaintPalette.textColor(source: ReaderPaintStyle, preserveExplicit: Boolean): Color =
    textColorOverride(source, preserveExplicit) ?: Color(source.color.toInt())

/** null 表示保留作者色；竖排装饰需要区分块级覆盖与run字色。 */
internal fun ReaderPaintPalette.textColorOverride(source: ReaderPaintStyle, preserveExplicit: Boolean): Color? {
    val original = Color(source.color.toInt())
    if (original.alpha == 0f) return null
    val backdrop = source.background?.let { Color(it.toInt()).compositeOver(background) } ?: background
    if (inkMode) return inkForegroundColor(backdrop)
    val fallback = if (backdrop.luminance() < .35f && text.luminance() >= .35f) Color(0xFFE6E6E6) else text
    if (source.explicit) {
        if (preserveExplicit || original.compositeOver(backdrop).toArgb() != backdrop.toArgb()) return null
        return fallback
    }
    if (original.luminance() <= .179f) return fallback
    val foreground = original.compositeOver(backdrop).luminance()
    val backgroundLight = backdrop.luminance()
    val contrast = (maxOf(foreground, backgroundLight) + .05f) / (minOf(foreground, backgroundLight) + .05f)
    return if (contrast < 2f) fallback else null
}

internal fun AnnotatedString.Builder.addReaderPaint(style: ReaderPaintStyle, start: Int, end: Int) {
    if (end > start) addStringAnnotation(ReaderPaintAnnotation, style.encode(), start, end)
}
