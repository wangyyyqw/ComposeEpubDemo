package dev.composeepub.demo.css

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.toArgb
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

private const val MAX_SAMPLED_STOPS = 4096

/** 先按渐变线上的实际距离修正倒序位置，再平分两侧已定位色标之间的空缺。 */
internal fun List<CssGradientStop>.stopDistances(extent: Float): FloatArray {
    val distances = FloatArray(size)
    // 半径退化时百分比保留相对间距，绝对长度在零半径上折叠到原点。
    val scale = if (extent == 0f) 1f else extent
    fun distance(index: Int): Float? {
        val stop = this[index]
        return stop.positionPx?.let { if (extent == 0f) 0f else it } ?: stop.position?.times(scale)
    }
    distances[0] = distance(0) ?: 0f
    var previous = 0
    for (index in 1..lastIndex) {
        val distance = distance(index) ?: if (index == lastIndex) scale else continue
        val start = distances[previous]
        val end = max(start, distance)
        distances[index] = end
        if (index > previous + 1) {
            val step = (end - start) / (index - previous)
            for (i in previous + 1 until index) distances[i] = start + step * (i - previous)
        }
        previous = index
    }
    return distances
}

/** 作者色标仍遵循 List 的相等语义。整个渐变还需比较插值空间和过渡提示。 */
internal fun List<CssGradientStop>.sameStops(other: List<CssGradientStop>): Boolean {
    if (this === other) return true
    if (this !is InterpolatedStops) return other !is InterpolatedStops && this == other
    return other is InterpolatedStops && space == other.space && positions == other.positions &&
        wide == other.wide && current == other.current && this == other
}

internal fun List<CssGradientStop>.gradientHash(): Int {
    if (this !is InterpolatedStops) return hashCode()
    val hash = ((hashCode() * 31 + space.hashCode()) * 31 + positions.hashCode()) * 31 + wide.hashCode()
    return if (current == null) hash else hash * 31 + current.hashCode()
}

/** 显式继承保留关键字，不能把父元素的实际色值写回共享声明。 */
internal data class CurrentColorStops(val indices: List<Int>, val autoSpace: Boolean)

internal fun CssGradient.resolveCurrentColor(color: UInt?, modern: CssModernColor?): CssGradient {
    val raw = stops as? InterpolatedStops ?: return this
    val refs = raw.current ?: return this
    val resolved = raw.toMutableList()
    val argb = color ?: 0xFF000000u
    for (i in refs.indices) resolved[i] = resolved[i].copy(color = argb)
    val wide = modern?.wide?.let { ink ->
        raw.wide.toMutableMap().also { colors -> for (i in refs.indices) colors[i] = ink }
    } ?: raw.wide
    val space = if (refs.autoSpace && modern != null) GradientMix.Oklab else raw.space
    val result = if (space == GradientMix.Srgb && raw.positions.isEmpty && wide.isEmpty()) resolved
        else InterpolatedStops(resolved, space, raw.positions, wide)
    return withStops(result)
}

/** 复制时沿用插值方式。数量变化后，旧提示和超域颜色的下标不再对应新色标。 */
internal fun List<CssGradientStop>.withMixOf(source: List<CssGradientStop>): List<CssGradientStop> {
    if (source !is InterpolatedStops || this is InterpolatedStops || source.current != null) return this
    if (size != source.size) return InterpolatedStops(this, source.space, GradientPositions(), emptyMap())
    val retained = source.wide.filterKeys { this[it].color == source[it].color }
    val positions = source.positions.forCopy(this)
    return if (source.space == GradientMix.Srgb && positions.isEmpty && retained.isEmpty()) this
        else InterpolatedStops(this, source.space, positions, retained)
}

/** 提示记录在下一色标之前。计算式按含提示的原始顺序编号，双位置色标各占一个位置。 */
internal data class GradientPositions(
    val hints: Map<Int, CssGradientStop> = emptyMap(),
    val calculations: Map<Int, CssCalculation> = emptyMap(),
) {
    val isEmpty get() = hints.isEmpty() && calculations.isEmpty()

    fun forCopy(stops: List<CssGradientStop>): GradientPositions {
        if (calculations.isEmpty()) return this
        val retained = calculations.toMutableMap()
        var index = 0
        for (i in stops.indices) {
            if (i in hints) index++
            if (stops[i].position != null || stops[i].positionPx != null) retained.remove(index)
            index++
        }
        return copy(calculations = retained)
    }

    fun distances(stops: List<CssGradientStop>, extent: Float): FloatArray {
        if (isEmpty) return stops.stopDistances(extent)
        val entries = ArrayList<CssGradientStop>(stops.size + hints.size)
        for (i in stops.indices) {
            hints[i]?.let { entries.add(it) }
            entries.add(stops[i])
        }
        for ((index, calculation) in calculations) {
            entries[index] = entries[index].copy(positionPx = calculation.resolve(extent))
        }
        return entries.stopDistances(extent)
    }
}

/** 提示以下一个作者色标的下标为键。纯相对位置只需首次绘制时取样，混合长度依实际渐变线解析。 */
internal class InterpolatedStops(
    private val source: List<CssGradientStop>,
    val space: GradientMix,
    val positions: GradientPositions,
    val wide: Map<Int, Color>,
    val current: CurrentColorStops? = null,
) : AbstractList<CssGradientStop>() {
    override val size: Int get() = source.size
    override fun get(index: Int): CssGradientStop = source[index]

    private val relative = positions.calculations.isEmpty() && none { it.positionPx != null } &&
        positions.hints.values.none { it.positionPx != null }
    private class Sampled(val extent: Float, val stops: List<CssGradientStop>)

    @Volatile
    private var last: Sampled? = null

    fun sample(extent: Float): List<CssGradientStop> {
        val key = if (relative) 1f else extent
        last?.let { if (it.extent == key) return it.stops }
        return expand(key).also { last = Sampled(key, it) }
    }

    private fun expand(extent: Float): List<CssGradientStop> {
        val distances = positions.distances(source, extent)
        val scale = if (extent == 0f) 1f else extent
        val result = ArrayList<CssGradientStop>(size)
        var index = 0
        var start = distances[0] / scale
        result.add(CssGradientStop(first().color, start))
        for (i in 1 until size) {
            val hint = if (i in positions.hints) distances[++index] / scale else null
            val end = distances[++index] / scale
            if (end > start && result.size < MAX_SAMPLED_STOPS) {
                val midpoint = if (hint == null) .5f else (hint - start) / (end - start)
                appendInterval(i, start, end, midpoint, result)
            }
            result.add(CssGradientStop(source[i].color, end))
            start = end
        }
        return result
    }

    private fun appendInterval(i: Int, start: Float, end: Float, midpoint: Float, result: MutableList<CssGradientStop>) {
        val left = wide[i - 1] ?: Color(source[i - 1].color.toInt())
        val right = wide[i] ?: Color(source[i].color.toInt())
        // 同色的长弧会走完整一圈，不能按纯色跳过。
        if (left == right && space.path != HuePath.Longer) return
        val model = space.model
        val extended = left.colorSpace != ColorSpaces.Srgb || right.colorSpace != ColorSpaces.Srgb
        val base = when {
            extended && model == GradientSpace.Srgb -> ColorSpaces.ExtendedSrgb
            extended && model == GradientSpace.Linear -> ColorSpaces.LinearExtendedSrgb
            else -> model.base
        }
        if (midpoint == .5f && base == ColorSpaces.Srgb && !model.polar) return
        val polar = if (model.polar) PolarSegment(space, left, right) else null
        GradientSegment(start, end, base, result, polar).append(left, right, midpoint)
    }
}

/** 着色器原生按 sRGB 插值。仅在曲线偏离直线时二分，限制细分深度和每条渐变的额外色标数。 */
private class GradientSegment(
    val start: Float, val end: Float, val space: ColorSpace, val output: MutableList<CssGradientStop>,
    val polar: PolarSegment?,
) {
    private var left = Color.Unspecified
    private var right = Color.Unspecified
    private class Sample(val position: Float, val weight: Float, val color: Color, val hue: Float)

    fun append(a: Color, b: Color, midpoint: Float) {
        if (midpoint <= 0f) return add(0f, b)
        if (midpoint >= 1f) return add(1f, a)
        left = if (polar == null) a.convert(space) else a
        right = if (polar == null) b.convert(space) else b
        var previous = Sample(0f, 0f, a.convert(ColorSpaces.Srgb), polar?.angle(0f) ?: 0f)
        val last = Sample(1f, 1f, b.convert(ColorSpaces.Srgb), polar?.angle(1f) ?: 0f)
        if (midpoint == .5f) return split(previous, last, 0)
        // 与浏览器相同，在提示点的短侧三等分，长侧从提示点起取十三等分的前六段。
        val power = ln(.5f) / ln(midpoint)
        val short = minOf(midpoint, 1f - midpoint)
        for (i in if (midpoint < .5f) -2..6 else 6 downTo -2) {
            val offset = if (i < 0) short * (3 + i) / 3 else short + (1 - short) * i / 13
            val position = if (midpoint < .5f) offset else 1f - offset
            val weight = position.pow(power)
            val hue = polar?.angle(weight) ?: 0f
            val point = Sample(position, weight, mix(weight, hue), hue)
            splitHint(previous, point)
            add(position, point.color)
            previous = point
        }
        splitHint(previous, last)
    }

    private fun splitHint(a: Sample, b: Sample) {
        if (polar == null && space == ColorSpaces.Srgb) return
        val endHue = polar?.hintEnd(a.hue, b.hue) ?: b.hue
        val target = if (endHue == b.hue) b else Sample(b.position, b.weight, b.color, endHue)
        split(a, target, 2)
    }

    private fun split(a: Sample, b: Sample, depth: Int) {
        if (depth == 12 || output.size >= MAX_SAMPLED_STOPS) return
        val weight = (a.weight + b.weight) * .5f
        val hue = (a.hue + b.hue) * .5f
        val color = mix(weight, hue)
        if (depth >= 2 && closeToLine(a.color, b.color, color)) {
            // 长弧可能越过色域边界，中点恰落在弦上时还需检查两侧。
            if (polar == null || closeToLine(a.color, color, mix((a.weight + weight) * .5f, (a.hue + hue) * .5f)) &&
                closeToLine(color, b.color, mix((weight + b.weight) * .5f, (hue + b.hue) * .5f))) return
        }
        val middle = Sample((a.position + b.position) * .5f, weight, color, hue)
        split(a, middle, depth + 1)
        add(middle.position, color)
        split(middle, b, depth + 1)
    }

    private fun add(t: Float, color: Color) {
        if (output.size >= MAX_SAMPLED_STOPS) return
        output.add(CssGradientStop(color.toArgb().toUInt(), start + (end - start) * t))
    }

    private fun mix(t: Float, hue: Float): Color {
        val a = left.alpha * (1f - t)
        val b = right.alpha * t
        val alpha = a + b
        if (alpha == 0f) return Color.Transparent
        if (polar != null) return polar.color(hue, b / alpha, alpha)
        return Color(
            (left.red * a + right.red * b) / alpha,
            (left.green * a + right.green * b) / alpha,
            (left.blue * a + right.blue * b) / alpha,
            alpha, space,
        ).convert(ColorSpaces.Srgb)
    }

    private fun closeToLine(a: Color, b: Color, mid: Color): Boolean {
        fun close(x: Float, y: Float, z: Float) = abs(x * a.alpha + y * b.alpha - 2f * z * mid.alpha) < 1.1f / 255f
        return abs(a.alpha + b.alpha - 2f * mid.alpha) < 1.1f / 255f &&
            close(a.red, b.red, mid.red) && close(a.green, b.green, mid.green) && close(a.blue, b.blue, mid.blue)
    }
}
