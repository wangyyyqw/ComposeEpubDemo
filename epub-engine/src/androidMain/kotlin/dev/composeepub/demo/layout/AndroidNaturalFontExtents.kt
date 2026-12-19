package dev.composeepub.demo.layout

import android.annotation.TargetApi
import android.graphics.Paint
import android.graphics.Typeface
import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.os.Build
import android.text.TextDirectionHeuristic
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextShaper
import androidx.compose.ui.text.EmojiSupportMatch
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.TextUnitType
import kotlin.math.roundToInt

internal actual fun platformNaturalFontExtents(input: TextLayoutInput): NaturalFontExtents? {
    if (Build.VERSION.SDK_INT < 31) return null
    val uniform = input.uniformNaturalFontStyle() ?: return null
    if (input.hasPotentialEmojiReplacement()) return null
    val direction = input.naturalTextDirection() ?: return null
    val paint = input.naturalTextPaint(uniform) ?: return null
    return shapeNaturalFontExtents(input.text.text, direction, paint)
}

internal data class UniformNaturalFontStyle(val style: SpanStyle, val fontSizePx: Float)

/** 生产路径按有效行内 run 切片；仅接纳覆盖整个切片的同质跨度。 */
internal fun TextLayoutInput.uniformNaturalFontStyle(): UniformNaturalFontStyle? {
    if (text.length == 0 || placeholders.isNotEmpty() || text.paragraphStyles.isNotEmpty() ||
        text.hasLinkAnnotations(0, text.length) || style.platformStyle?.paragraphStyle?.includeFontPadding == true
    ) return null
    var merged = style.toSpanStyle()
    if (!merged.supportsNaturalFontMetrics() || merged.fontSize.type != TextUnitType.Sp) return null
    var size = with(density) { merged.fontSize.toPx() }
    for (range in text.spanStyles) {
        if (range.start != 0 || range.end != text.length || !range.item.supportsNaturalFontMetrics()) return null
        // 镜像 Compose 1.9.4：Sp 为整数 AbsoluteSizeSpan，Em 为保留小数的 RelativeSizeSpan。
        size = when (range.item.fontSize.type) {
            TextUnitType.Sp -> with(density) { range.item.fontSize.toPx() }.roundToInt().toFloat()
            TextUnitType.Em -> size * range.item.fontSize.value
            else -> size
        }
        merged = merged.merge(range.item)
    }
    return if (size > 0f && merged.localeList?.isEmpty() != true) UniformNaturalFontStyle(merged, size) else null
}

private fun SpanStyle.supportsNaturalFontMetrics(): Boolean =
    (baselineShift == null || baselineShift == BaselineShift.None) &&
        (textGeometricTransform == null || textGeometricTransform == TextGeometricTransform())

@TargetApi(31)
private fun TextLayoutInput.naturalTextPaint(uniform: UniformNaturalFontStyle): TextPaint? {
    val motion = style.textMotion ?: TextMotion.Static
    if (motion != TextMotion.Static && motion != TextMotion.Animated) return null
    val effective = uniform.style
    val resolved = fontFamilyResolver.resolve(
        effective.fontFamily, effective.fontWeight ?: FontWeight.Normal,
        effective.fontStyle ?: FontStyle.Normal, effective.fontSynthesis ?: FontSynthesis.All,
    ).value as? Typeface ?: return null
    return TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        density = this@naturalTextPaint.density.density
        typeface = resolved
        textSize = uniform.fontSizePx
        if (motion == TextMotion.Animated) {
            flags = flags or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG
            hinting = Paint.HINTING_OFF
        } else hinting = Paint.HINTING_ON
        effective.fontFeatureSettings?.let { fontFeatureSettings = it }
        effective.localeList?.takeUnless { it == LocaleList.current }?.let { locales ->
            textLocales = android.os.LocaleList(*locales.map { java.util.Locale.forLanguageTag(it.toLanguageTag()) }.toTypedArray())
        }
        letterSpacing = when (effective.letterSpacing.type) {
            TextUnitType.Sp -> with(this@naturalTextPaint.density) { effective.letterSpacing.toPx() } / textSize
            TextUnitType.Em -> effective.letterSpacing.value
            else -> 0f
        }
    }
}

private fun TextLayoutInput.naturalTextDirection(): TextDirectionHeuristic? = when (style.textDirection) {
    TextDirection.Ltr -> TextDirectionHeuristics.LTR
    TextDirection.Rtl -> TextDirectionHeuristics.RTL
    TextDirection.ContentOrLtr -> TextDirectionHeuristics.FIRSTSTRONG_LTR
    TextDirection.ContentOrRtl -> TextDirectionHeuristics.FIRSTSTRONG_RTL
    else -> null
}

@TargetApi(31)
private fun TextLayoutInput.hasPotentialEmojiReplacement(): Boolean {
    if (style.platformStyle?.paragraphStyle?.emojiSupportMatch == EmojiSupportMatch.None) return false
    // 不读取 Compose 内部 EmojiCompat 状态，也不假定系统字体与替换 span 相同。
    // 补充平面及可能组成 emoji 的 BMP 字符保守回退，普通数字、井号和星号单字不需替换。
    return text.text.any { char ->
        char.isSurrogate() || char == '\u200D' || char == '\u20E3' || char in '\uFE00'..'\uFE0F' ||
            UCharacter.hasBinaryProperty(char.code, UProperty.EMOJI) && char !in '0'..'9' && char != '#' && char != '*'
    }
}

@TargetApi(31)
private fun shapeNaturalFontExtents(text: String, direction: TextDirectionHeuristic, paint: TextPaint): NaturalFontExtents? {
    // TextShaper 不支持制表位，也不能用单段结果替代硬换行的多段范围。
    if (text.any { it == '\t' || it == '\n' || it == '\r' || it == '\u2028' || it == '\u2029' }) return null
    var ascent = 0f
    var descent = 0f
    var shaped = false
    TextShaper.shapeText(text, 0, text.length, direction, paint) { _, _, glyphs, _ ->
        if (glyphs.glyphCount() > 0) {
            // PositionedGlyphs 已合并同一塑形段实际使用的 fallback 字体。
            ascent = maxOf(ascent, -glyphs.ascent)
            descent = maxOf(descent, glyphs.descent)
            shaped = true
        }
    }
    return if (shaped) NaturalFontExtents(ascent, descent) else null
}

internal actual fun platformUnderlines(layout: TextLayoutResult, text: AnnotatedString): List<ReaderUnderline> = emptyList()

actual fun DrawScope.drawReaderDecoration(rect: Rect, color: Color, blend: BlendMode) {
    drawRect(color, rect.topLeft, rect.size, blendMode = blend)
}

internal actual fun DrawScope.drawWhiteLinkLayer(paper: Rect, plainText: String?, content: DrawScope.() -> Unit): Boolean = false

internal actual fun DrawScope.drawReaderSolidRect(rect: Rect, color: Color, blend: BlendMode, strokeWidth: Float): Boolean = false

internal actual fun DrawScope.drawReaderSolidLine(start: Offset, end: Offset, color: Color, width: Float): Boolean = false

internal actual inline fun <T> withTextStyleCache(block: () -> T): T = block()

// Android Paint 对正半径执行 sigma = 0.57735 × radius + 0.5，缩放由画布处理。
internal actual fun textShadowBlur(radius: Float, density: Float): Float =
    ((radius * .5f - .5f) / .57735f).coerceAtLeast(0f)
