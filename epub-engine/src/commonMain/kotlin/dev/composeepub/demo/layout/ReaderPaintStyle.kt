package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.AnnotatedString
import kotlin.math.abs

data class ReaderPaintPalette(val background: Color, val text: Color, val inkMode: Boolean = false)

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

private fun ReaderPaintPalette.backdrop(local: UInt?): Color =
    local?.let { Color(it.toInt()).compositeOver(background) } ?: background

internal fun ReaderPaintPalette.inkColor(local: UInt?): Color = inkForegroundColor(backdrop(local))

/** 镜像冻结 renderer 的普通主题策略；透明字和有作者整页背景的显式字色不被复活。 */
internal fun ReaderPaintPalette.textColor(source: ReaderPaintStyle, preserveExplicit: Boolean): Color =
    textColorOverride(source, preserveExplicit) ?: Color(source.color.toInt())

/** null 表示保留作者色；竖排装饰需要区分块级覆盖与run字色。 */
internal fun ReaderPaintPalette.textColorOverride(source: ReaderPaintStyle, preserveExplicit: Boolean): Color? {
    val original = Color(source.color.toInt())
    if (original.alpha == 0f) return null
    if (inkMode) return inkColor(source.background)
    val backdrop = backdrop(source.background)
    if (source.explicit && preserveExplicit) return null
    val light = backdrop.luminance()
    val dark = light < .35f
    val theme = text.luminance()
    fun contrast(value: Float) = (maxOf(value, light) + .05f) / (minOf(value, light) + .05f)
    val fallback = when {
        contrast(theme) < 2f -> inkForegroundColor(backdrop)
        dark && theme >= .35f -> Color(0xFFE6E6E6)
        else -> text
    }
    val darkText = original.luminance() <= .179f
    if (!source.explicit && darkText) return fallback
    val foreground = original.compositeOver(backdrop)
    if (source.explicit) {
        if (foreground.toArgb() == backdrop.toArgb()) return fallback
        // 只纠正深色中性字，保留作者彩色强调。透明及整页作者色已在上面排除。
        val neutral = abs(original.red - original.green) < .02f && abs(original.green - original.blue) < .02f
        if (!dark || !darkText || !neutral) return null
    }
    return if (contrast(foreground.luminance()) < 2f) fallback else null
}

internal fun AnnotatedString.Builder.addReaderPaint(style: ReaderPaintStyle, start: Int, end: Int) {
    if (end > start) addStringAnnotation(ReaderPaintAnnotation, style.encode(), start, end)
}
