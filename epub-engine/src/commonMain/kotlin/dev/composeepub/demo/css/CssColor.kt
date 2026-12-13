package dev.composeepub.demo.css

import kotlin.math.PI
import kotlin.math.roundToInt

/** 将 CSS 颜色转换为绘制侧使用的 0xAARRGGBB；URL 与渐变内联颜色可能保留大写。 */
internal fun cssColor(value: String): Any? {
    val text = value.trim().lowercase()
    return when {
        text == "transparent" -> 0u
        text == "currentcolor" -> CssKeyword.CurrentColor
        text.startsWith('#') -> hexColor(text.substring(1))
        text.startsWith("rgb(") || text.startsWith("rgba(") -> rgbColor(text)
        text.startsWith("hsl(") || text.startsWith("hsla(") -> hslColor(text)
        else -> NAMED_COLORS[text]
    }
}

private fun hexColor(value: String): UInt? {
    if (value.length !in setOf(3, 4, 6, 8) || value.any { it !in "0123456789abcdef" }) return null
    val digits = if (value.length <= 4) value.flatMap { listOf(it, it) }.joinToString("") else value
    val parsed = digits.toUIntOrNull(16) ?: return null
    return if (digits.length == 6) 0xFF000000u or parsed else (parsed shr 8) or ((parsed and 0xFFu) shl 24)
}

private fun rgbColor(value: String): UInt? {
    if (!value.endsWith(')')) return null
    val body = value.substringAfter('(').dropLast(1)
    val comma = body.cssSplit(",").map(String::cssTrim)
    val components = if (comma.size > 1) comma else {
        val parts = body.cssSplit("/")
        if (parts.size > 2) return null
        val channels = parts[0].cssWords()
        if (channels.size != 3) return null
        channels + parts.drop(1).map(String::cssTrim)
    }
    if (components.size !in 3..4) return null
    val (red, green, blue) = components.take(3).map { component(it, 255f) ?: return null }
    val alpha = if (components.size == 4) component(components[3], 1f) ?: return null else 255u
    return (alpha shl 24) or (red shl 16) or (green shl 8) or blue
}

private fun hslColor(value: String): UInt? {
    if (!value.endsWith(')')) return null
    val body = value.substringAfter('(').dropLast(1)
    val comma = body.cssSplit(",").map(String::cssTrim).filter(String::isNotEmpty)
    val components = if (comma.size > 1) comma else {
        val parts = body.cssSplit("/")
        if (parts.size > 2) return null
        parts[0].cssWords() + parts.drop(1).map(String::cssTrim)
    }
    if (components.size !in 3..4) return null
    val hue = cssHue(components[0]) ?: return null
    val saturation = cssPercentage(components[1]) ?: return null
    val lightness = cssPercentage(components[2]) ?: return null
    val alpha = if (components.size == 4) component(components[3], 1f) ?: return null else 255u
    val (red, green, blue) = hslToRgb(hue, saturation, lightness)
    return (alpha shl 24) or (red shl 16) or (green shl 8) or blue
}

private fun cssHue(value: String): Float? {
    val token = value.trim()
    val units = listOf("deg" to 1f, "grad" to .9f, "rad" to (180f / PI.toFloat()), "turn" to 360f)
    val (number, scale) = units.firstNotNullOfOrNull { (unit, factor) ->
        token.removeSuffix(unit).takeIf { it != token }?.toFloatOrNull()?.let { it to factor }
    } ?: (token.toFloatOrNull()?.let { it to 1f } ?: return null)
    return (number * scale).let { ((it % 360f) + 360f) % 360f }
}

private fun cssPercentage(value: String): Float? = value.removeSuffix("%").takeIf { value.endsWith('%') }
    ?.toFloatOrNull()?.takeIf(Float::isFinite)?.let { (it / 100f).coerceIn(0f, 1f) }

private fun hslToRgb(hue: Float, saturation: Float, lightness: Float): Triple<UInt, UInt, UInt> {
    val s = saturation.toDouble()
    val l = lightness.toDouble()
    if (s == 0.0) {
        val gray = (l * 255.0).roundToInt().toUInt()
        return Triple(gray, gray, gray)
    }
    val q = if (l < .5) l * (1.0 + s) else l + s - l * s
    val p = 2.0 * l - q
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

private fun component(value: String, scale: Float): UInt? {
    val percent = value.endsWith('%')
    val amount = value.removeSuffix("%").toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    return ((amount / if (percent) 100f else scale).coerceIn(0f, 1f) * 255f).roundToInt().toUInt()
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
