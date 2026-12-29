package dev.composeepub.demo.css

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.toArgb
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.roundToInt

/** 不透明底色的结果仍然不透明，八位通道按透明度加权并四舍五入。 */
internal fun UInt.overColor(background: UInt): UInt {
    val alpha = this shr 24
    if (alpha == 255u) return this
    if (background shr 24 != 255u) return Color(toInt()).compositeOver(Color(background.toInt())).toArgb().toUInt()
    if (alpha == 0u) return background
    val inverse = 255u - alpha
    fun channel(shift: Int): UInt {
        val top = this shr shift and 255u
        val bottom = background shr shift and 255u
        return (top * alpha + bottom * inverse + 127u) / 255u
    }
    return 0xFF000000u or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

/** 将 CSS 颜色转换为绘制侧使用的 0xAARRGGBB；URL 与渐变内联颜色可能保留大写。 */
internal fun cssColor(value: String): Any? = cssColor(value, preserveModern = false)

/** 文字色也可能被渐变通过 currentColor 引用。保留插值方式以及超出 sRGB 的线性光分量。 */
internal data class CssModernColor(val argb: UInt, val wide: Color?)

internal fun cssColor(value: String, preserveModern: Boolean): Any? {
    val text = value.trim().lowercase()
    return when {
        text == "transparent" -> 0u
        text == "currentcolor" -> CssKeyword.CurrentColor
        text.startsWith('#') -> hexColor(text)
        text.startsWith("rgb(") || text.startsWith("rgba(") -> functionalColor(text, "rgb")
        text.startsWith("hsl(") || text.startsWith("hsla(") -> functionalColor(text, "hsl")
        text.startsWith("hwb(") -> functionalColor(text, "hwb")
        text.startsWith("color(") -> functionalColor(text, "color", preserveModern)
        text.startsWith("lab(") || text.startsWith("lch(") ||
            text.startsWith("oklab(") || text.startsWith("oklch(") -> functionalColor(text, text.substringBefore('('), preserveModern)
        else -> NAMED_COLORS[text]
    }
}

private fun hexColor(value: String): UInt? {
    val size = value.length - 1
    if (size != 3 && size != 4 && size != 6 && size != 8) return null
    var parsed = 0u
    for (i in 1..size) {
        val digit = when (val c = value[i]) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            else -> return null
        }.toUInt()
        parsed = if (size <= 4) (parsed shl 8) or (digit * 17u) else (parsed shl 4) or digit
    }
    return if (size == 3 || size == 6) 0xFF000000u or parsed else (parsed shr 8) or (parsed shl 24)
}

private fun functionalColor(value: String, function: String, preserveModern: Boolean = false): Any? {
    if (!value.endsWith(')')) return null
    val body = value.substring(value.indexOf('(') + 1, value.lastIndex)
    if (function != "color") return channelColor(body, function, null, preserveModern)
    val cursor = CssCursor(body)
    val profile = cursor.identifier() ?: return null
    if (!cursor.skipSpace()) return null
    return channelColor(cursor.remainder, function, profile, preserveModern)
}

private fun channelColor(body: String, model: String, profile: String?, preserveModern: Boolean): Any? {
    val legacy = ',' in body
    if (legacy && model != "rgb" && model != "hsl") return null
    val components = colorChannels(body, legacy) ?: return null
    val alpha = if (components.size == 4) component(components[3], 1.0) ?: return null else 255u
    val (red, green, blue) = when (model) {
        "hsl", "hwb" -> hueChannels(components, legacy, model == "hwb")
        "rgb" -> rgbChannels(components, legacy, model)
        "color" -> if (!preserveModern && (profile == "srgb" || profile == "srgb-linear")) {
            rgbChannels(components, false, profile)
        } else return profileChannels(components, profile ?: return null)?.encode(alpha, preserveModern)
        else -> return labChannels(components, model)?.encode(alpha, preserveModern)
    } ?: return null
    return (alpha shl 24) or (red shl 16) or (green shl 8) or blue
}

private fun colorChannels(body: String, legacy: Boolean): List<String>? {
    val channels = ArrayList<String>(4)
    val cursor = CssCursor(body)
    while (channels.size < 4) {
        cursor.skipSpace()
        // var 已由级联展开。只在括号外拆分通道，保留 calc 内的空格和除号。
        val token = cursor.readTo(CSS_SPACE + ",/")
        channels += when {
            token.isEmpty() -> return null
            !legacy && token == "none" -> "0"
            token.startsWith("calc(") -> calculatedChannel(token) ?: return null
            else -> token
        }
        cursor.skipSpace()
        if (cursor.next == null) return channels.takeIf { it.size >= 3 }
        if (legacy || channels.size == 3) {
            val separator = if (legacy) ',' else '/'
            if (cursor.take() != separator) return null
        }
    }
    return null
}

private fun calculatedChannel(token: String): String? {
    val expression = parseCssCalculation(token) ?: return null
    fun numeric(part: CssCalcExpression): Boolean = when (part) {
        is CssCalcExpression.Number -> part.unit.isEmpty() || part.unit == "%"
        is CssCalcExpression.Operation -> numeric(part.left) && numeric(part.right)
        else -> false
    }
    if (!numeric(expression) || expression.lengthPower !in 0..1) return null
    val value = expression.evaluate(0f, 0f, 100f) ?: return null
    return if (expression.lengthPower == 1) "$value%" else value.toString()
}

private fun rgbChannels(channels: List<String>, legacy: Boolean, model: String): Triple<UInt, UInt, UInt>? {
    val (x, y, z) = channels
    if (legacy && (x.endsWith('%') != y.endsWith('%') || x.endsWith('%') != z.endsWith('%'))) return null
    val scale = if (model == "rgb") 255.0 else 1.0
    val linear = model == "srgb-linear"
    return Triple(
        component(x, scale, linear) ?: return null,
        component(y, scale, linear) ?: return null,
        component(z, scale, linear) ?: return null,
    )
}

private fun hueChannels(channels: List<String>, legacy: Boolean, hwb: Boolean): Triple<UInt, UInt, UInt>? {
    val (x, y, z) = channels
    if (legacy && (!y.endsWith('%') || !z.endsWith('%'))) return null
    val hue = cssHue(x) ?: return null
    val first = colorFraction(y, hwb) ?: return null
    val second = colorFraction(z, hwb) ?: return null
    if (hwb) {
        // 白度与黑度之和达到 100% 时按比例归一为灰色。
        if (first + second >= 1.0) return gray(first / (first + second))
        return hueToRgb(hue, first, 1.0 - second)
    }
    val amplitude = minOf(second, 1.0 - second) * first
    return hueToRgb(hue, second - amplitude, second + amplitude)
}

private fun cssHue(value: String): Float? =
    shortChannel(value, value.length)?.let { (it % 360).toFloat() }
        ?: cssAngleDegrees(value)?.let { ((it % 360f) + 360f) % 360f }

private fun colorFraction(value: String, hwb: Boolean): Double? {
    val fraction = (colorNumber(value, 100.0) ?: return null).coerceAtLeast(0.0) / 100.0
    return if (hwb) fraction else fraction.coerceAtMost(1.0)
}

private fun gray(level: Double): Triple<UInt, UInt, UInt> {
    val channel = (level * 255.0).roundToInt().toUInt()
    return Triple(channel, channel, channel)
}

private fun hueToRgb(hue: Float, p: Double, q: Double): Triple<UInt, UInt, UInt> {
    if (p == q) return gray(p)
    fun channel(offset: Double): UInt {
        var t = hue.toDouble() / 360.0 + offset
        if (t < 0.0) t += 1.0
        if (t > 1.0) t -= 1.0
        val value = when {
            t < 1.0 / 6.0 -> p + (q - p) * 6.0 * t
            t < 1.0 / 2.0 -> q
            t < 2.0 / 3.0 -> p + (q - p) * (2.0 / 3.0 - t) * 6.0
            else -> p
        }
        return (value.coerceIn(0.0, 1.0) * 255.0).roundToInt().toUInt()
    }
    return Triple(channel(1.0 / 3.0), channel(0.0), channel(-1.0 / 3.0))
}

private fun colorNumber(value: String, percentBase: Double): Double? {
    val percent = value.endsWith('%')
    val end = if (percent) value.lastIndex else value.length
    val amount = shortChannel(value, end)?.toDouble() ?: decimalChannel(value.substring(0, end)) ?: return null
    return if (percent) amount * percentBase / 100.0 else amount
}

/** 常用八位通道、角度和百分数只读一次数字，不分配百分号前的子串。 */
private fun shortChannel(value: String, end: Int): Int? {
    if (end !in 1..3) return null
    var result = 0
    for (i in 0 until end) {
        val digit = value[i] - '0'
        if (digit !in 0..9) return null
        result = result * 10 + digit
    }
    return result
}

private fun decimalChannel(number: String): Double? {
    // 平台浮点解析还接受类型后缀、十六进制和末尾小数点，CSS 不接受这些写法。
    if (number.isEmpty() || number.last() !in '0'..'9' || 'x' in number || ".e" in number) return null
    return number.toDoubleOrNull()?.takeIf { it.toFloat().isFinite() }
}

private fun component(value: String, scale: Double, linear: Boolean = false): UInt? {
    val amount = colorNumber(value, scale) ?: return null
    return if (linear) encodeSrgb(amount) else ((amount / scale).coerceIn(0.0, 1.0) * 255).roundToInt().toUInt()
}

private fun encodeSrgb(linear: Double): UInt {
    val unit = linear.coerceIn(0.0, 1.0)
    val encoded = if (unit <= .0031308) unit * 12.92 else 1.055 * unit.pow(1.0 / 2.4) - .055
    return (encoded * 255).roundToInt().toUInt()
}

private class LinearRgb(val r: Double, val g: Double, val b: Double) {
    fun encode(alpha: UInt, preserveModern: Boolean): Any {
        val argb = (alpha shl 24) or (encodeSrgb(r) shl 16) or (encodeSrgb(g) shl 8) or encodeSrgb(b)
        if (!preserveModern) return argb
        if (r in 0.0..1.0 && g in 0.0..1.0 && b in 0.0..1.0) return CssModernColor(argb, null)
        val space = ColorSpaces.LinearExtendedSrgb
        fun channel(value: Double) = value.toFloat().coerceIn(space.getMinValue(0), space.getMaxValue(0))
        val wide = Color(channel(r), channel(g), channel(b), alpha.toFloat() / 255f, space)
        return CssModernColor(argb, wide)
    }
}

private fun labChannels(channels: List<String>, model: String): LinearRgb? {
    val ok = model.startsWith("ok")
    val scale = if (ok) 1.0 else 100.0
    val lightness = colorNumber(channels[0], scale)?.coerceIn(0.0, scale) ?: return null
    val a: Double
    val b: Double
    if (model.endsWith("lch")) {
        val chroma = colorNumber(channels[1], if (ok) .4 else 150.0)?.coerceAtLeast(0.0) ?: return null
        val hue = cssHue(channels[2]) ?: return null
        val angle = hue * PI / 180.0
        a = chroma * cos(angle)
        b = chroma * sin(angle)
    } else {
        val range = if (ok) .4 else 125.0
        a = colorNumber(channels[1], range) ?: return null
        b = colorNumber(channels[2], range) ?: return null
    }
    return if (ok) okLabToRgb(lightness, a, b) else labToRgb(lightness, a, b)
}

// CSS Color 4 的转换矩阵预先合并至线性 sRGB，避免逐色创建中间矩阵和向量。
// https://www.w3.org/TR/css-color-4/#color-conversion-code
private fun okLabToRgb(lightness: Double, a: Double, b: Double): LinearRgb {
    fun cube(x: Double) = x * x * x
    val l = cube(lightness + .396337777376 * a + .215803757310 * b)
    val m = cube(lightness - .105561345816 * a - .063854172826 * b)
    val s = cube(lightness - .089484177530 * a - 1.291485548019 * b)
    return LinearRgb(
        4.076741636076 * l - 3.307711539258 * m + .230969903182 * s,
        -1.268437973285 * l + 2.609757349288 * m - .341319376003 * s,
        -.004196076139 * l - .703418617936 * m + 1.707614694075 * s,
    )
}

private fun labToRgb(lightness: Double, a: Double, b: Double): LinearRgb {
    fun inverse(t: Double) = if (t > 6.0 / 29) t * t * t else (116 * t - 16) * 27 / 24389
    val y = (lightness + 16) / 116
    return xyzD50ToRgb(inverse(y + a / 500) * (.3457 / .3585), inverse(y), inverse(y - b / 200) * (.2958 / .3585))
}

/** 已合并从 D50 到 D65 的 Bradford 色适应。 */
private fun xyzD50ToRgb(x: Double, y: Double, z: Double) = LinearRgb(
    3.134135852900 * x - 1.617385998018 * y - .490662217911 * z,
    -.978795476556 * x + 1.916254377396 * y + .033442873390 * z,
    .071955392558 * x - .228976759815 * y + 1.405386035113 * z,
)

private fun linearChannel(token: String, model: String): Double? {
    val value = colorNumber(token, 1.0) ?: return null
    val v = abs(value)
    val magnitude = when (model) {
        "srgb", "display-p3" -> if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
        "a98-rgb" -> v.pow(563.0 / 256)
        "prophoto-rgb" -> if (v <= 1.0 / 32) v / 16 else v.pow(1.8)
        // 对齐浏览器当前使用的 Rec. 2020 分段传递曲线。
        "rec2020" -> if (v < .0812428583) v / 4.5 else ((v + .0992968268) / 1.0992968268).pow(1.0 / .45)
        else -> return value
    }
    return value.sign * magnitude
}

private fun profileChannels(channels: List<String>, model: String): LinearRgb? {
    val x = linearChannel(channels[0], model) ?: return null
    val y = linearChannel(channels[1], model) ?: return null
    val z = linearChannel(channels[2], model) ?: return null
    return when (model) {
        "srgb", "srgb-linear" -> LinearRgb(x, y, z)
        "xyz-d50" -> xyzD50ToRgb(x, y, z)
        "xyz", "xyz-d65" -> LinearRgb(
            3.240969941905 * x - 1.537383177570 * y - .498610760293 * z,
            -.969243636281 * x + 1.875967501508 * y + .041555057407 * z,
            .055630079697 * x - .203976958889 * y + 1.056971514243 * z,
        )
        "display-p3", "display-p3-linear" -> LinearRgb(
            1.224940176281 * x - .224940176281 * y, -.042056954710 * x + 1.042056954710 * y,
            -.019637554590 * x - .078636045551 * y + 1.098273600141 * z,
        )
        "a98-rgb" -> LinearRgb(1.398355743961 * x - .398355743961 * y, y, -.042928989294 * y + 1.042928989294 * z)
        "prophoto-rgb" -> LinearRgb(
            2.034380849517 * x - .727635789934 * y - .306745059583 * z,
            -.228825731633 * x + 1.231742541190 * y - .002916809557 * z,
            -.008558828784 * x - .153266702138 * y + 1.161825530922 * z,
        )
        "rec2020" -> LinearRgb(
            1.660491002108 * x - .587641138789 * y - .072849863320 * z,
            -.124550474522 * x + 1.132899897126 * y - .008349422604 * z,
            -.018150763355 * x - .100578898008 * y + 1.118729661363 * z,
        )
        else -> null
    }
}

// CSS Color 4 的命名颜色表，包含 gray/grey 等别名。
private val NAMED_COLORS = """
    aliceblue=f0f8ff antiquewhite=faebd7 aqua=00ffff aquamarine=7fffd4 azure=f0ffff
    beige=f5f5dc bisque=ffe4c4 black=000000 blanchedalmond=ffebcd blue=0000ff blueviolet=8a2be2 brown=a52a2a burlywood=deb887
    cadetblue=5f9ea0 chartreuse=7fff00 chocolate=d2691e coral=ff7f50 cornflowerblue=6495ed cornsilk=fff8dc crimson=dc143c cyan=00ffff
    darkblue=00008b darkcyan=008b8b darkgoldenrod=b8860b darkgray=a9a9a9 darkgreen=006400 darkgrey=a9a9a9 darkkhaki=bdb76b
    darkmagenta=8b008b darkolivegreen=556b2f darkorange=ff8c00 darkorchid=9932cc darkred=8b0000 darksalmon=e9967a darkseagreen=8fbc8f
    darkslateblue=483d8b darkslategray=2f4f4f darkslategrey=2f4f4f darkturquoise=00ced1 darkviolet=9400d3 deeppink=ff1493 deepskyblue=00bfff
    dimgray=696969 dimgrey=696969 dodgerblue=1e90ff firebrick=b22222 floralwhite=fffaf0 forestgreen=228b22 fuchsia=ff00ff
    gainsboro=dcdcdc ghostwhite=f8f8ff gold=ffd700 goldenrod=daa520 gray=808080 green=008000 greenyellow=adff2f grey=808080
    honeydew=f0fff0 hotpink=ff69b4 indianred=cd5c5c indigo=4b0082 ivory=fffff0 khaki=f0e68c lavender=e6e6fa lavenderblush=fff0f5
    lawngreen=7cfc00 lemonchiffon=fffacd lightblue=add8e6 lightcoral=f08080 lightcyan=e0ffff lightgoldenrodyellow=fafad2
    lightgray=d3d3d3 lightgreen=90ee90 lightgrey=d3d3d3 lightpink=ffb6c1 lightsalmon=ffa07a lightseagreen=20b2aa lightskyblue=87cefa
    lightslategray=778899 lightslategrey=778899 lightsteelblue=b0c4de lightyellow=ffffe0 lime=00ff00 limegreen=32cd32 linen=faf0e6
    magenta=ff00ff maroon=800000 mediumaquamarine=66cdaa mediumblue=0000cd mediumorchid=ba55d3 mediumpurple=9370db mediumseagreen=3cb371
    mediumslateblue=7b68ee mediumspringgreen=00fa9a mediumturquoise=48d1cc mediumvioletred=c71585 midnightblue=191970 mintcream=f5fffa
    mistyrose=ffe4e1 moccasin=ffe4b5 navajowhite=ffdead navy=000080 oldlace=fdf5e6 olive=808000 olivedrab=6b8e23 orange=ffa500 orangered=ff4500
    orchid=da70d6 palegoldenrod=eee8aa palegreen=98fb98 paleturquoise=afeeee palevioletred=db7093 papayawhip=ffefd5 peachpuff=ffdab9
    peru=cd853f pink=ffc0cb plum=dda0dd powderblue=b0e0e6 purple=800080 rebeccapurple=663399 red=ff0000 rosybrown=bc8f8f royalblue=4169e1
    saddlebrown=8b4513 salmon=fa8072 sandybrown=f4a460 seagreen=2e8b57 seashell=fff5ee sienna=a0522d silver=c0c0c0 skyblue=87ceeb
    slateblue=6a5acd slategray=708090 slategrey=708090 snow=fffafa springgreen=00ff7f steelblue=4682b4 tan=d2b48c teal=008080 thistle=d8bfd8
    tomato=ff6347 turquoise=40e0d0 violet=ee82ee wheat=f5deb3 white=ffffff whitesmoke=f5f5f5 yellow=ffff00 yellowgreen=9acd32
""".cssWords().associate { it.substringBefore('=') to (0xFF000000u or it.substringAfter('=').toUInt(16)) }
