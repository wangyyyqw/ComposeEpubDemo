package dev.composeepub.demo.css

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal enum class GradientSpace(val base: ColorSpace, val polar: Boolean = false) {
    Srgb(ColorSpaces.Srgb), Linear(ColorSpaces.LinearSrgb), DisplayP3(ColorSpaces.DisplayP3),
    Adobe(ColorSpaces.AdobeRgb), ProPhoto(ColorSpaces.ProPhotoRgb), Rec2020(ColorSpaces.Bt2020),
    Lab(ColorSpaces.CieLab), Oklab(ColorSpaces.Oklab),
    Hsl(ColorSpaces.Srgb, true), Hwb(ColorSpaces.Srgb, true),
    Lch(ColorSpaces.CieLab, true), Oklch(ColorSpaces.Oklab, true);

    companion object {
        fun parse(name: String?): GradientSpace? = when (name) {
            "srgb" -> Srgb
            // 不含缺失通道时，线性坐标的矩阵变换和颜色插值可交换次序。
            "srgb-linear", "xyz", "xyz-d50", "xyz-d65", "display-p3-linear" -> Linear
            "display-p3" -> DisplayP3
            "a98-rgb" -> Adobe
            "prophoto-rgb" -> ProPhoto
            "rec2020" -> Rec2020
            "lab" -> Lab
            "oklab" -> Oklab
            "hsl" -> Hsl
            "hwb" -> Hwb
            "lch" -> Lch
            "oklch" -> Oklch
            else -> null
        }
    }
}

internal data class GradientMix(val model: GradientSpace, val path: HuePath = HuePath.Shorter) {
    companion object {
        val Srgb = GradientMix(GradientSpace.Srgb)
        val Oklab = GradientMix(GradientSpace.Oklab)
    }
}

internal enum class HuePath {
    Shorter, Longer, Increasing, Decreasing;

    // 两端相差恰好 180° 时保留原方向。长弧在色相相同时沿正方向走一圈。
    fun sweep(delta: Float): Float = when (this) {
        Shorter -> if (delta > 180f) delta - 360f else if (delta < -180f) delta + 360f else delta
        Longer -> if (abs(delta) >= 180f) delta else if (delta > 0f) delta - 360f else delta + 360f
        Increasing -> if (delta < 0f) delta + 360f else delta
        Decreasing -> if (delta > 0f) delta - 360f else delta
    }
}

/** 每段只转换一次端点。灰阶色标从相邻端点借用色相，左右两段可以不同。 */
internal class PolarSegment(mix: GradientMix, left: Color, right: Color) {
    private val model = mix.model
    private val a = channels(left)
    private val b = channels(right)
    private val start = a.hue ?: grayHue(a.x, b.hue)
    private val path = mix.path
    private val sweep = path.sweep((b.hue ?: grayHue(b.x, a.hue)) - start)

    fun angle(t: Float): Float = start + sweep * t

    // Chrome 把过渡提示展开成九个新色标，每个子区间重新选择色相弧。
    fun hintEnd(from: Float, to: Float): Float = if (path == HuePath.Longer) from + path.sweep(to - from) else to

    // 浏览器先在 D50 下借用相邻色相，再转回 sRGB 交给 Skia。两次转换的白点不同，
    // 按单位白的 a、b 残差合并这两步，低于 Skia 的无彩色阈值时直接借用相邻色相。
    private fun grayHue(lightness: Float, adjacent: Float?): Float {
        if (adjacent == null) return 0f
        if (model.base == ColorSpaces.Srgb || lightness == 0f) return adjacent
        val angle = adjacent * (PI / 180).toFloat()
        val ok = model == GradientSpace.Oklch
        val chroma = if (ok) .000049726f else .018804f
        val x = chroma * cos(angle) - if (ok) .000045495f else .016537f
        val y = chroma * sin(angle) - if (ok) .000020078f else -.000372f
        val scale = if (ok) lightness else if (lightness <= 8f) 3f * lightness / 116f else (lightness + 16f) / 116f
        if (hypot(x, y) * scale <= (if (ok) .000001f else .01f)) return adjacent
        return (atan2(y, x) * (180 / PI).toFloat() + 360f) % 360f
    }

    // CSS Color 4 规定只有非色相分量参与透明度预乘。
    fun color(degrees: Float, weight: Float, alpha: Float): Color {
        val x = a.x + (b.x - a.x) * weight
        val y = a.y + (b.y - a.y) * weight
        val hue = (degrees % 360f + 360f) % 360f
        return when (model) {
            GradientSpace.Hsl -> Color.hsl(hue, x, y, alpha)
            GradientSpace.Hwb -> {
                val value = 1f - y
                val saturation = if (value > x) (value - x) / value else 0f
                Color.hsv(hue, saturation, value, alpha)
            }
            else -> {
                val angle = hue * (PI / 180).toFloat()
                Color(x, y * cos(angle), y * sin(angle), alpha, model.base).convert(ColorSpaces.Srgb)
            }
        }
    }

    private class Channels(val hue: Float?, val x: Float, val y: Float)

    private fun channels(color: Color): Channels {
        val c = color.convert(model.base)
        val r = c.red
        val g = c.green
        val b = c.blue
        if (model.base != ColorSpaces.Srgb) {
            val chroma = hypot(g, b)
            val gray = color.red == color.green && color.green == color.blue
            if (gray || chroma == 0f) return Channels(null, r, 0f)
            return Channels((atan2(b, g) * (180 / PI).toFloat() + 360f) % 360f, r, chroma)
        }
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val range = max - min
        val hue = when {
            range == 0f -> null
            max == r -> ((g - b) / range * 60f + 360f) % 360f
            max == g -> (b - r) / range * 60f + 120f
            else -> (r - g) / range * 60f + 240f
        }
        if (model == GradientSpace.Hwb) return Channels(hue, min, 1f - max)
        val lightness = (max + min) * .5f
        val saturation = if (range == 0f) 0f else range / (1f - abs(2f * lightness - 1f))
        return Channels(hue, saturation.coerceAtMost(1f), lightness)
    }
}
