package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import dev.composeepub.demo.css.CssBoxShadow
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.textShadows

private const val TEXT_SHADOW_LAYERS = "reader-text-shadow-layers"

/** 首层仍写入 SpanStyle.shadow；后续层按区间记录，绘制时垫在首层与文字下方。 */
internal fun AnnotatedString.Builder.addTextShadowLayers(css: CssStyle?, start: Int, end: Int) {
    val extra = css?.textShadows?.drop(1).orEmpty()
    if (extra.isEmpty() || start >= end) return
    addStringAnnotation(TEXT_SHADOW_LAYERS, extra.joinToString(";") { it.encode() }, start, end)
}

private fun CssBoxShadow.encode(): String = "$x,$y,$blur,${color.toString(16)}"

private fun decodeTextShadow(value: String): CssBoxShadow? {
    val parts = value.split(',')
    if (parts.size != 4) return null
    val x = parts[0].toFloatOrNull() ?: return null
    val y = parts[1].toFloatOrNull() ?: return null
    val blur = parts[2].toFloatOrNull() ?: return null
    val color = parts[3].toUIntOrNull(16) ?: return null
    return CssBoxShadow(x, y, blur, 0f, color, false)
}

internal fun DrawScope.drawReaderTextShadowLayers(layout: TextLayoutResult, origin: Offset, blendMode: BlendMode) {
    val text = layout.layoutInput.text
    val layers = text.getStringAnnotations(TEXT_SHADOW_LAYERS, 0, text.length)
    if (layers.isEmpty()) return
    for (range in layers) {
        val shadows = range.item.split(';').mapNotNull(::decodeTextShadow)
        if (shadows.isEmpty()) continue
        val path = layout.getPathForRange(range.start, range.end)
        if (path.getBounds().isEmpty) continue
        for (shadow in shadows.asReversed()) {
            val shift = Offset(origin.x + shadow.x, origin.y + shadow.y)
            val moved = Path().apply { addPath(path, shift) }
            val color = Color(shadow.color.toInt())
            if (shadow.blur > 0f) {
                val bounds = moved.getBounds().inflate(shadow.blur * 2f + 2f)
                drawBlurFilterLayer(this, bounds, shadow.blur / 2f) {
                    drawPath(moved, color, blendMode = blendMode)
                }
            } else {
                drawPath(moved, color, blendMode = blendMode)
            }
        }
    }
}
