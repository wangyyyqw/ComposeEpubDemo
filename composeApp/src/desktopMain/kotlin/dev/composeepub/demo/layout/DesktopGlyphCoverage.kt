package dev.composeepub.demo.layout

import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color
import org.jetbrains.skia.Color4f
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintFilterCanvas
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.sqrt

// 在同一张 F16 图层中记录覆盖率，不拆分原段落的连写字形。只有源色不贡献亮度时，
// 白纸上的结果才完全由透光率决定。作者颜色、阴影及复杂画笔回到原始彩色合成。
internal class GlyphCoverageCanvas(canvas: Canvas) : PaintFilterCanvas(canvas, false) {
    var supported = true
        private set

    override fun onFilter(paint: Paint): Boolean {
        if (!supported || paint.alphaf == 0f) return false
        if (paint.color != Color.BLACK || paint.blendMode != BlendMode.SRC_OVER ||
            paint.shader.use { it != null } || paint.colorFilter.use { it != null } ||
            paint.imageFilter.use { it != null } || paint.maskFilter.use { it != null }) {
            supported = false
            return false
        }
        paint.color4f = channels
        paint.blendMode = BlendMode.DIFFERENCE
        return true
    }
}

// RGB 同比缩小到暗色字形的平滑区间，乘二的整数次幂不损失半精度有效位。
private const val scale = 0.125f
private val channels = Color4f(0.75f * scale, 0.5f * scale, 0.9375f * scale, 1f)

internal fun Canvas.clearGlyphCoverage() {
    Paint().use {
        it.color4f = Color4f(0f, scale, scale, 0.5f)
        it.blendMode = BlendMode.SRC
        drawPaint(it)
    }
}

// 设两次字形覆盖率为 x、y。差值混合后，去掉 RGB 缩放有
// 2(A-G) = x+y，R = 3/4 (x+y-2xy)，1/2-B = min(15x,1)y/16。
// 先从蓝通道直接读第二次覆盖。第一笔很浅时用和与积求根，交换两根不影响透光率。
// 和小于 1/4 时红通道额外校验半精度舍入。求积时红通道取低幅值区间，
// 其余情况用蓝通道。小覆盖率在初始 alpha 0.5 上累加时，步长为 1/2048。
private fun firstMask(r: Float, g: Float, b: Float, total: Float): Float {
    val second = round((.5f - b) * 16f * 255f)
    val first = total - second
    val x = first / 255f
    val y = second / 255f
    val green = roundToHalf(.5f - (roundToHalf(.5f + .5f * x) - .5f) * y)
    val red = roundToHalf(roundToHalf(.75f * x) * (1f - 2f * y) + .75f * y)
    if (x >= 1f / 15f && green == g && (total >= 64f || red == r)) return first
    val product = if (r < .75f * .25f && total < 128f) (total - 255f * r / .75f) * 127.5f
        else (.5f - b) * 256f * 255f / .9375f
    return round(.5f * (total - sqrt(maxOf(0f, total * total - 4f * product))))
}

internal fun maskPixel(rgba: Long): Int {
    val a = rgba.inkChannel(48)
    if (a == .5f) return Color.WHITE
    if (a == 1f) return Color.BLACK
    val g = rgba.inkChannel(16) / scale
    val b = rgba.inkChannel(32) / scale
    val total = round(510f * (a - g))
    val gray = if (b == .5f) {
        (255 - total.toInt()).coerceIn(0, 255)
    } else {
        fun transmittance(mask: Float) = roundToHalf(1f - roundToHalf(mask / 255f))
        val first = firstMask(rgba.inkChannel(0) / scale, g, b, total)
        val t = roundToHalf(transmittance(first) * transmittance(total - first))
        // 多重交叠不满足双字形关系时，直接取图层保存的累计透光率。
        val actual = 2f * (1f - a)
        val transmission = if (abs(t - actual) > 1f / 255f) actual else t
        xrByte(round(transmission * 510f))
    }
    return Color.makeRGB(gray, gray, gray)
}
