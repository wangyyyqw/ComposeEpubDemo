package dev.composeepub.demo.css

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import kotlin.math.pow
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
internal fun cssColor(value: String): Any? {
    val text = value.trim().lowercase()
    return when {
        text == "transparent" -> 0u
        text == "currentcolor" -> CssKeyword.CurrentColor
        text.startsWith('#') -> hexColor(text)
        text.startsWith("rgb(") || text.startsWith("rgba(") -> functionalColor(text, "rgb")
        text.startsWith("hsl(") || text.startsWith("hsla(") -> functionalColor(text, "hsl")
        text.startsWith("hwb(") -> functionalColor(text, "hwb")
        text.startsWith("color(") -> functionalColor(text, "color")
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

private fun functionalColor(value: String, function: String): UInt? {
    if (!value.endsWith(')')) return null
    val body = value.substring(value.indexOf('(') + 1, value.lastIndex)
    if (function != "color") return channelColor(body, function)
    val cursor = CssCursor(body)
    val profile = cursor.identifier() ?: return null
    if ((profile != "srgb" && profile != "srgb-linear") || !cursor.skipSpace()) return null
    return channelColor(cursor.remainder, profile)
}

private fun channelColor(body: String, model: String): UInt? {
    val legacy = ',' in body
    if (legacy && model != "rgb" && model != "hsl") return null
    val components = colorChannels(body, legacy) ?: return null
    if (components.size !in 3..4) return null
    val alpha = if (components.size == 4) component(components[3], 1f) ?: return null else 255u
    val (red, green, blue) = when (model) {
        "hsl", "hwb" -> hueChannels(components, legacy, model == "hwb")
        else -> rgbChannels(components, legacy, model)
    } ?: return null
    return (alpha shl 24) or (red shl 16) or (green shl 8) or blue
}

private fun colorChannels(body: String, legacy: Boolean): List<String>? {
    if (legacy) return body.cssSplit(",").map(String::cssTrim)
    val parts = body.cssSplit("/")
    if (parts.size > 2) return null
    val channels = parts[0].cssWords()
    if (channels.size != 3) return null
    val result = if (parts.size == 1) channels else channels + parts[1].cssTrim()
    // 独立绘制时缺失分量以零参与转换，旧式逗号语法不接受 none。
    return if ("none" in result) result.map { if (it == "none") "0" else it } else result
}

private fun rgbChannels(channels: List<String>, legacy: Boolean, model: String): Triple<UInt, UInt, UInt>? {
    val (x, y, z) = channels
    if (legacy && (x.endsWith('%') != y.endsWith('%') || x.endsWith('%') != z.endsWith('%'))) return null
    val scale = if (model == "rgb") 255f else 1f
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
    cssAngleDegrees(value)?.let { ((it % 360f) + 360f) % 360f }

private fun colorFraction(value: String, hwb: Boolean): Double? {
    val number = value.removeSuffix("%").toDoubleOrNull()?.takeIf(Double::isFinite) ?: return null
    val fraction = number.coerceAtLeast(0.0) / 100.0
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

private fun component(value: String, scale: Float, linear: Boolean = false): UInt? {
    val percent = value.endsWith('%')
    val amount = value.removeSuffix("%").toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    val unit = (amount / if (percent) 100f else scale).coerceIn(0f, 1f)
    if (!linear) return (unit * 255f).roundToInt().toUInt()
    // CSS Color 4 的线性光 sRGB 必须经过传递函数才能写入八位 sRGB 画布。
    val encoded = if (unit <= .0031308f) unit * 12.92 else 1.055 * unit.toDouble().pow(1.0 / 2.4) - .055
    return (encoded * 255).roundToInt().toUInt()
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
