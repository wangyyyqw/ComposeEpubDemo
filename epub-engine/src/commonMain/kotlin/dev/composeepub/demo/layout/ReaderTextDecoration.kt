package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextDecorationLine
import dev.composeepub.demo.css.CssTextDecorationStyle
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.textShadows
import kotlin.concurrent.Volatile
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** 每个发起装饰的元素独立保留绘制参数。合并线种只供原生排版和竖排使用。 */
internal class InlineDecoration(
    val style: CssStyle, val outer: InlineDecoration?, val metrics: NaturalFontExtents?, val baselineOffset: Float,
) {
    val lines: Set<CssTextDecorationLine> = outer?.let { it.lines + style.textDecorationLines } ?: style.textDecorationLines
}

private const val DECORATION = "reader-css-decoration"

internal fun CssStyle.needsCssDecoration(): Boolean =
    visibility == CssVisibility.Visible && textDecorationLines.isNotEmpty() &&
        (components.decoration.thickness != null || textShadows.isNotEmpty() ||
            textDecorationStyle != CssTextDecorationStyle.Solid || textDecorationColor != null ||
            CssTextDecorationLine.Overline in textDecorationLines ||
            components.decoration.underlineOffset != null && CssTextDecorationLine.Underline in textDecorationLines)

private class DecorationSpan(
    val owner: InlineDecoration, val start: Int, var end: Int, val background: UInt?,
) {
    var custom = owner.style.needsCssDecoration()
    var shadowed = false

    fun addTo(builder: AnnotatedString.Builder) {
        if (!custom) return
        val css = owner.style
        val area = css.components.decoration
        val offset = area.underlineOffset?.resolve(css.fontSize)
        val ink = css.textDecorationColor?.toString() ?: ReaderPaintStyle(
            css.color ?: 0xFF24211Eu, css.backgroundColor ?: background, css.hasExplicitTextColor,
        ).encode()
        for (line in css.textDecorationLines) {
            val value = "$line|${css.textDecorationStyle}|$ink|${css.fontSize}|${area.thickness}|$offset|" +
                "${owner.metrics?.ascent ?: 0f}|${owner.baselineOffset}|${owner.metrics?.descent ?: 0f}"
            builder.addStringAnnotation(DECORATION, value, start, end)
        }
    }
}

/** 同一祖先跨子样式连续绘制。隐藏文字、替换盒和原子行内盒会中断范围。 */
internal fun AnnotatedString.Builder.addCssDecorations(ranges: List<AnnotatedString.Range<InlineStyle>>) {
    if (ranges.none { it.item.decorations != null }) return
    val segments = mutableListOf<DecorationSpan>()
    val latest = mutableMapOf<InlineDecoration, DecorationSpan>()
    fun include(owner: InlineDecoration, range: AnnotatedString.Range<InlineStyle>) {
        owner.outer?.let { include(it, range) }
        val item = range.item
        val previous = latest[owner]
        // 阴影按文字跨度投射，不能把相邻无阴影的文字一起染色。
        val shadowed = item.span.shadow != null
        val segment = if (previous?.end == range.start && !previous.shadowed && !shadowed) previous else {
            DecorationSpan(owner, range.start, range.end, item.paint?.background).also {
                latest[owner] = it
                segments += it
            }
        }
        segment.end = range.end
        segment.shadowed = shadowed
        val css = item.spacingCss ?: return
        if (item.decorations?.outer != null || css.color != owner.style.color ||
            css.fontSize != owner.style.fontSize || shadowed || item.baselineOffset != owner.baselineOffset
        ) segment.custom = true
    }
    for (range in ranges) {
        val item = range.item
        if (item.isImage || item.span.textDecoration == null || item.spacingCss?.visibility != CssVisibility.Visible) continue
        item.decorations?.let { include(it, range) }
    }
    for (segment in segments) segment.addTo(this)
}

internal fun TextLayoutResult.cssDecorations(
    text: AnnotatedString, waves: ReaderWaves, palette: ReaderPaintPalette, preserveExplicit: Boolean,
): List<ReaderUnderline> = buildList {
    for (range in text.getStringAnnotations(DECORATION, 0, text.length)) {
        if (range.start >= range.end) continue
        val fields = range.item.split('|')
        val (line, type, ink, size, thickness) = fields
        val kind = CssTextDecorationLine.valueOf(line)
        val offset = fields[5].toFloatOrNull()
        val font = size.toFloat()
        val specified = thickness.toFloatOrNull()
        val width = specified ?: font / 10f
        val color = ink.toUIntOrNull()?.let { Color(it.toInt()) }
            ?: palette.textColor(ReaderPaintStyle.decode(ink), preserveExplicit)
        val ascent = fields[6].toFloat()
        val shift = fields[7].toFloat()
        val style = CssTextDecorationStyle.valueOf(type)
        val wave = if (style == CssTextDecorationStyle.Wavy) waves.pattern(width, specified == null) else null
        for (index in getLineForOffset(range.start)..getLineForOffset(range.end - 1)) {
            val start = maxOf(range.start, getLineStart(index))
            val end = minOf(range.end, getLineEnd(index, visibleEnd = true))
            if (start >= end) continue
            val bounds = getPathForRange(start, end).getBounds()
            // 原生字形在线内取整基线，再叠加段落原点。下划线间距留到绘制时按设备密度计算。
            val baseline = getLineBaseline(index)
            val top = baseline - bounds.glyphBaselineShift(baseline - bounds.top) + shift
            // 汉字笔画可能低于基线。波峰避开字体下沿，同时为紧凑行框内的波谷留出空间。
            val gap = if (wave != null && offset == null && kind == CssTextDecorationLine.Underline &&
                (start until end).any { text[it].isAutospaceCjk() }
            ) minOf(fields[8].toFloat(), getLineBottom(index) - top - width * 2.5f)
                .takeIf { it > width / 2f } else offset
            add(ReaderUnderline(start, end, Rect(bounds.left, top, bounds.right, top + width), color, style,
                kind, specified == null, gap, wave, ascent))
        }
    }
}

private fun ReaderUnderline.deviceThickness(density: Float): Float {
    // 同一波形在不同行的矩形相减可能损失小数精度，按原始线宽复用。
    val width = (wave?.cssThickness ?: rect.height) * density
    return maxOf(1f, if (autoThickness) width else floor(width + .5f))
}

internal fun ReaderUnderline.paintRect(origin: Offset, density: Float): Rect {
    if (cssLine == null) return rect.translate(origin)
    val width = deviceThickness(density)
    val gap = if (cssLine != CssTextDecorationLine.Underline) 0f else
        underlineOffset?.let { if (it < 0f) -floor(-it * density + .5f) else floor(it * density + .5f) }
            ?: ceil(width / 2f)
    // 上划线贴在字体上沿外侧，删除线以字体上沿到基线的三分之二处为中心。
    val ascent = (fontAscent * density).roundToInt()
    val delta = when (cssLine) {
        CssTextDecorationLine.LineThrough -> -ascent / 3f - width / 2f
        CssTextDecorationLine.Overline -> -ascent - width
        CssTextDecorationLine.Underline -> gap
    }
    val top = floor((origin.y + rect.top) * density + delta + .5f) / density
    val height = if (style == CssTextDecorationStyle.Solid || style == CssTextDecorationStyle.Double) floor(width) else width
    // Blink 把塑形区间的端点向上取到 1/64 设备像素。仅校正绘制，不改变命中范围。
    val grid = 64f * density
    return Rect(ceil(rect.left * grid) / grid + origin.x, top,
        ceil(rect.right * grid) / grid + origin.x, top + height / density)
}

internal fun DrawScope.drawCssDecoration(rect: Rect, line: ReaderUnderline, blend: BlendMode) {
    if (line.cssLine == null) return drawReaderDecoration(rect, line.color, blend)
    val width = rect.height
    when (line.style) {
        CssTextDecorationStyle.Solid -> drawRect(line.color, rect.topLeft, rect.size, blendMode = blend)
        CssTextDecorationStyle.Double -> {
            drawRect(line.color, rect.topLeft, rect.size, blendMode = blend)
            val distance = line.deviceThickness(density) + 1f
            val shift = when (line.cssLine) {
                CssTextDecorationLine.Overline -> -distance.roundToInt()
                CssTextDecorationLine.LineThrough -> distance.toInt()
                else -> distance.roundToInt()
            }
            drawRect(line.color, rect.topLeft + Offset(0f, shift / density), rect.size, blendMode = blend)
        }
        CssTextDecorationStyle.Dashed, CssTextDecorationStyle.Dotted -> drawPatternDecoration(rect, line, blend)
        CssTextDecorationStyle.Wavy -> drawWavyDecoration(rect, line, blend)
    }
}

private fun DrawScope.drawPatternDecoration(rect: Rect, line: ReaderUnderline, blend: BlendMode) {
    val width = line.deviceThickness(density) / density
    val dotted = line.style == CssTextDecorationStyle.Dotted
    val intervals = if (dotted) floatArrayOf(width, width) else dashIntervals(width, density)
    val distance = rect.width - intervals[0]
    val gaps = (distance / (intervals[0] + intervals[1])).roundToInt()
    // 细点保持等长的实段与空隙。粗点使用圆形，两端各放一枚，余量按间隙平分。
    if (dotted && width * density > 3f && gaps > 0) {
        val path = Path().apply {
            moveTo(rect.left + width / 2f, rect.center.y)
            lineTo(rect.right, rect.center.y)
        }
        return drawRoundDots(path, width, line.color, blend, distance / gaps)
    }
    if (!dotted && gaps > 0) intervals[1] = distance / gaps - intervals[0]
    val effect = if (intervals[1] > 0f && (dotted || gaps > 0)) PathEffect.dashPathEffect(intervals) else null
    drawLine(line.color, rect.centerLeft, rect.centerRight, width, pathEffect = effect, blendMode = blend)
}

private fun DrawScope.drawWavyDecoration(rect: Rect, line: ReaderUnderline, blend: BlendMode) {
    val width = line.deviceThickness(density)
    val shift = when (line.cssLine) {
        CssTextDecorationLine.Overline -> -width - 1f
        CssTextDecorationLine.LineThrough -> 0f
        else -> width + 1f
    }
    val center = rect.top + shift.roundToInt() / density
    val length = rect.width * density
    val pixel = 1f / density
    // 超宽装饰直接绘制矢量曲线，避免按书内任意线宽分配大位图。
    val tile = if (width <= 32f) line.wave?.tile(width) else null
    withTransform({
        translate(rect.left, center - (tile?.half ?: 0f) * pixel)
        scale(pixel, pixel, Offset.Zero)
    }) {
        if (tile == null) {
            clipRect(0f, -width * 2, length, width * 2) {
                drawPath(wavePath(length, width), line.color, style = Stroke(width), blendMode = blend)
            }
        } else {
            drawRect(tile.brush, Offset.Zero, Size(length, tile.half * 2),
                colorFilter = line.tint, blendMode = blend)
        }
    }
}

/** 同一份页面配色中按线宽复用波形，颜色和阴影只改变着色。 */
internal class ReaderWaves {
    private var patterns: MutableMap<Pair<Float, Boolean>, ReaderWave>? = null

    fun pattern(width: Float, auto: Boolean): ReaderWave {
        val entries = patterns ?: mutableMapOf<Pair<Float, Boolean>, ReaderWave>().also { patterns = it }
        return entries.getOrPut(width to auto) { ReaderWave(width) }
    }
}

internal class ReaderWave(val cssThickness: Float) {
    @Volatile private var cached: Tile? = null

    fun tile(width: Float): Tile = cached?.takeIf { it.width == width } ?: Tile(width).also { cached = it }

    internal class Tile(val width: Float) {
        val half = ceil(width * 1.5f + 2f)
        val brush: ShaderBrush

        init {
            val period = wavePeriod(width)
            val image = ImageBitmap(period.toInt(), (half * 2).toInt())
            val canvas = Canvas(image)
            canvas.translate(0f, half)
            canvas.drawPath(wavePath(period, width), Paint().apply {
                style = PaintingStyle.Stroke
                strokeWidth = width
                isAntiAlias = true
            })
            brush = ShaderBrush(ImageShader(image, TileMode.Repeated, TileMode.Clamp))
        }
    }
}

private fun wavePeriod(width: Float): Float = 3f + 2f * floor(2f * width)

// 以设备像素建立周期，两端各多画一段，裁剪处的切线与相邻周期连续。
private fun wavePath(length: Float, width: Float): Path {
    val period = wavePeriod(width)
    val control = 1.5f + floor(3f * width)
    var x = -period
    val path = Path()
    path.moveTo(x, .5f)
    while (x < length + period) {
        val next = x + period
        if (next <= x) break
        val mid = x + period / 2f
        path.cubicTo(mid, .5f + control, mid, .5f - control, next, .5f)
        x = next
    }
    return path
}
