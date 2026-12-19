package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.textShadows
import kotlin.concurrent.Volatile

private const val TEXT_SHADOW_LAYERS = "reader-text-shadow-layers"

/** 首层随正文绘制。其余层保留原文区间，隐藏的文字不投影。 */
internal fun AnnotatedString.Builder.addTextShadowLayers(css: CssStyle?, start: Int, end: Int) {
    if (css == null || css.visibility != CssVisibility.Visible || css.textShadows.size < 2 || start >= end) return
    val extra = css.textShadows.drop(1).joinToString(";") { "${it.x},${it.y},${it.blur},${it.color}" }
    addStringAnnotation(TEXT_SHADOW_LAYERS, extra, start, end)
}

internal expect fun textShadowBlur(radius: Float, density: Float): Float

internal fun TextLayoutResult.textShadowPaint(strokes: List<ReaderUnderline> = emptyList()): ReaderTextShadowPaint? {
    val text = layoutInput.text
    val extra = text.hasStringAnnotations(TEXT_SHADOW_LAYERS, 0, text.length)
    val needed = extra || text.spanStyles.any { range ->
        val shadow = range.item.shadow ?: return@any false
        shadow.blurRadius > 0f || strokes.isNotEmpty()
    }
    return if (needed) ReaderTextShadowPaint(this, extra, strokes) else null
}

/** 只保留当前画布密度的结果，随页面配色释放。整段按层塑形，保留原文字体、断行和占位。 */
internal class ReaderTextShadowPaint(
    private val layout: TextLayoutResult,
    private val extra: Boolean,
    private val strokes: List<ReaderUnderline>,
) {
    private class Layer(val text: TextLayoutResult, val lines: List<ShadowLine>)
    private class Prepared(val density: Float, val layers: List<Layer>)
    @Volatile private var cached: Prepared? = null

    /** 先画附加阴影和首层装饰阴影，返回带首层投影的正文，供调用方在下划线上方绘制。 */
    fun drawShadows(scope: DrawScope, origin: Offset, blend: BlendMode): TextLayoutResult {
        val prepared = cached?.takeIf { it.density == scope.density } ?: prepare(scope.density).also { cached = it }
        val foreground = prepared.layers.last()
        for (index in 0 until prepared.layers.lastIndex) {
            val layer = prepared.layers[index]
            for (line in layer.lines) line.draw(scope, origin, blend)
            withTextStyleCache { scope.drawText(layer.text, topLeft = origin, blendMode = blend) }
        }
        for (line in foreground.lines) line.draw(scope, origin, blend)
        return foreground.text
    }

    private fun prepare(density: Float): Prepared {
        val input = layout.layoutInput
        val measurer = TextMeasurer(input.fontFamilyResolver, input.density, input.layoutDirection, cacheSize = 0)
        fun layer(source: AnnotatedString): Layer {
            val text = source.adjustBlur(density)
            val shaped = if (text === input.text) layout else measurer.restyle(input, text)
            return Layer(shaped, strokes.mapNotNull { source.shadowLine(it) })
        }
        val layers = buildList {
            if (extra) for (builder in input.text.extraLayers().asReversed()) add(layer(builder.toAnnotatedString()))
            add(layer(input.text))
        }
        return Prepared(density, layers)
    }
}

private class ShadowLine(val line: ReaderUnderline, val blur: Float) {
    fun draw(scope: DrawScope, origin: Offset, blend: BlendMode) {
        val rect = line.paintRect(origin, scope.density)
        if (blur == 0f) return scope.drawCssDecoration(rect, line, blend)
        val extent = blur.coerceAtMost(100f)
        val bounds = rect.inflate(line.rect.height * 3 + extent * 2).intersect(Rect(Offset.Zero, scope.size).inflate(extent))
        if (!bounds.isEmpty) drawBlurFilterLayer(scope, bounds, blur / 2f) {
            drawCssDecoration(rect, line, BlendMode.SrcOver)
        }
    }
}

private fun AnnotatedString.shadowLine(line: ReaderUnderline): ShadowLine? {
    val shadow = spanStyles.lastOrNull {
        it.start <= line.start && it.end >= line.end && it.item.shadow != null
    }?.item?.shadow ?: return null
    return ShadowLine(line.copy(rect = line.rect.translate(shadow.offset), color = shadow.color), shadow.blurRadius)
}

private fun AnnotatedString.extraLayers(): List<AnnotatedString.Builder> {
    val layers = mutableListOf<AnnotatedString.Builder>()
    val glyphs = transparentGlyphs()
    for (range in getStringAnnotations(TEXT_SHADOW_LAYERS, 0, length)) {
        for ((index, encoded) in range.item.split(';').withIndex()) {
            val (x, y, blur, color) = encoded.split(',')
            val shadow = Shadow(Color(color.toUInt().toInt()), Offset(x.toFloat(), y.toFloat()), blur.toFloat())
            if (layers.size == index) layers.add(AnnotatedString.Builder(glyphs))
            layers[index].addStyle(SpanStyle(shadow = shadow), range.start, range.end)
        }
    }
    return layers
}

private fun AnnotatedString.adjustBlur(density: Float): AnnotatedString {
    if (spanStyles.none { (it.item.shadow?.blurRadius ?: 0f) > 0f }) return this
    return mapAnnotations { range ->
        val span = range.item as? SpanStyle ?: return@mapAnnotations range
        val shadow = span.shadow ?: return@mapAnnotations range
        val adjusted = shadow.copy(blurRadius = textShadowBlur(shadow.blurRadius, density))
        AnnotatedString.Range(span.copy(shadow = adjusted), range.start, range.end, range.tag)
    }
}

// 选区路径是文字占位区域。用原有字形和断行绘制透明前景，空格与字孔不会染色。
private fun AnnotatedString.transparentGlyphs(): AnnotatedString = mapAnnotations { range ->
    val span = range.item as? SpanStyle ?: return@mapAnnotations range
    val clear = span.copy(color = Color.Transparent, background = Color.Unspecified, shadow = null, textDecoration = null)
    AnnotatedString.Range(clear, range.start, range.end, range.tag)
}
