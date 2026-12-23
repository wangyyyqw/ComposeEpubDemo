package dev.composeepub.demo.css

import kotlin.math.roundToInt
import kotlin.math.PI

internal enum class CssProperty(val inherited: Boolean = false) {
    Display, Opacity, Transform, TransformOrigin, ClipPath, Filter, BackdropFilter, WebkitBackdropFilter,
    Color(true), ColorScheme(true), WebkitTextFillColor(true), BackgroundColor, BackgroundImage, BackgroundRepeat, BackgroundSize,
    BackgroundPositionX, BackgroundPositionY, BackgroundOrigin, BackgroundClip, DuokanBleed, FontSize(true), FontWeight(true), FontStyle(true),
    FontVariantCaps(true), FontVariantLigatures(true), FontKerning(true), FontStretch(true), FontSizeAdjust(true), FontFeatureSettings,
    LineHeight(true), FontFamily(true), LetterSpacing(true), TextIndent(true), TextAlign(true), TextTransform(true),
    Direction(true), WhiteSpace(true), TabSize(true), Hyphens(true), Quotes(true), WordBreak(true), OverflowWrap(true), WordWrap(true), LineBreak(true),
    WritingMode(true), Visibility(true), PointerEvents(true), WordSpacing(true), TextAutospace(true), TextSpacingTrim(true),
    MixBlendMode(true),
    FloatFlow, Clear, Position, Top, Right, Bottom, Left,
    InsetBlockStart, InsetBlockEnd, InsetInlineStart, InsetInlineEnd, ZIndex, OverflowX, OverflowY, InitialLetter,
    ObjectFit, ObjectPosition,
    BoxShadow, TextShadow(true), OutlineWidth, OutlineStyle, OutlineColor, OutlineOffset,
    FlexDirection, FlexWrap, JustifyContent, AlignItems, AlignContent,
    FlexGrow, FlexShrink, FlexBasis, RowGap, ColumnGap,
    ColumnCount, ColumnWidth, ColumnRuleWidth, ColumnRuleStyle, ColumnRuleColor,
    VerticalAlign, TextDecorationLine, TextDecorationStyle, TextDecorationColor, TextDecorationThickness,
    TextOrientation(true), TextCombineUpright(true), RubyPosition(true), RubyAlign(true),
    TextEmphasisStyle(true), TextEmphasisColor(true), TextEmphasisPosition(true),
    BorderCollapse(true), BorderSpacing(true), TableLayout, CaptionSide(true), EmptyCells(true),
    ListStyleType(true), ListStylePosition(true), ListStyleImage(true),
    MarginTop, MarginRight, MarginBottom, MarginLeft,
    MarginBlockStart, MarginBlockEnd, MarginInlineStart, MarginInlineEnd,
    PaddingTop, PaddingRight, PaddingBottom, PaddingLeft,
    PaddingBlockStart, PaddingBlockEnd, PaddingInlineStart, PaddingInlineEnd,
    Width, Height, InlineSize, BlockSize,
    MinWidth, MaxWidth, MinHeight, MaxHeight, MinInlineSize, MaxInlineSize, MinBlockSize, MaxBlockSize, BoxSizing,
    BorderTopLeftRadius, BorderTopRightRadius, BorderBottomRightRadius, BorderBottomLeftRadius,
    BorderTopWidth, BorderRightWidth, BorderBottomWidth, BorderLeftWidth,
    BorderBlockStartWidth, BorderBlockEndWidth, BorderInlineStartWidth, BorderInlineEndWidth,
    BorderTopStyle, BorderRightStyle, BorderBottomStyle, BorderLeftStyle,
    BorderBlockStartStyle, BorderBlockEndStyle, BorderInlineStartStyle, BorderInlineEndStyle,
    BorderTopColor, BorderRightColor, BorderBottomColor, BorderLeftColor,
    BorderBlockStartColor, BorderBlockEndColor, BorderInlineStartColor, BorderInlineEndColor,
    BorderImage,
    BreakBefore, BreakAfter, BreakInside, Content, CounterReset, CounterIncrement,
    BoxDecorationBreak, WebkitBoxDecorationBreak,
    AspectRatio,
    TextJustify(true), TextAlignLast(true), HangingPunctuation(true), TextOverflow, TextUnderlineOffset(true),
}

internal enum class CssKeyword { Inherit, Initial, Unset, Revert, CurrentColor, Auto, Normal, None }

sealed interface CssQuotes {
    data object Auto : CssQuotes
    data object None : CssQuotes
    data class Pairs(val pairs: List<CssQuotePair>) : CssQuotes
}

data class CssQuotePair(val open: String, val close: String)
internal data class CssQuotesValue(val quotes: CssQuotes?)

internal fun cssQuotePairAt(quotes: CssQuotes, depth: Int): CssQuotePair = when (quotes) {
    CssQuotes.Auto -> if (depth == 0) CssQuotePair("\u201C", "\u201D") else CssQuotePair("\u2018", "\u2019")
    CssQuotes.None -> CssQuotePair("", "")
    is CssQuotes.Pairs -> quotes.pairs.getOrNull(depth.coerceAtLeast(0))
        ?: quotes.pairs.lastOrNull() ?: CssQuotePair("", "")
}

/** 非法值作为真实赢家保留，到计算期回父值，不能恢复低优先级声明。 */
internal data class CssTextJustifyValue(val mode: CssTextJustify?)
internal data class CssTextAlignLastValue(val align: CssTextAlign?)
internal data class CssTextTransformValue(val mode: CssTextTransform?)
internal data class CssTextAutospaceValue(val mode: CssTextAutospace?)
internal data class CssTextSpacingTrimValue(val mode: CssTextSpacingTrim?)
internal data class CssHyphensValue(val mode: CssHyphens?)
internal data class CssTabSizeValue(val size: Int?)
internal data class CssWordBreakValue(val mode: CssWordBreak?)
internal data class CssOverflowWrapValue(val mode: CssOverflowWrap?)
internal data class CssLineBreakValue(val mode: CssLineBreak?)

enum class CssFontVariantCaps {
    Normal, SmallCaps, AllSmallCaps, PetiteCaps, AllPetiteCaps, Unicase, TitlingCaps,
}

enum class CssFontVariantLigatures { Normal, None }

enum class CssFontKerning { Auto, Normal, None }

/** 保留冻结 macOS Dart 的 64 位整数；0 关闭，1 开启，其余值交给字体。 */
data class CssFontFeatureSetting(val tag: String, val value: Long)

internal data class CssFontVariantCapsValue(val mode: CssFontVariantCaps?)
internal data class CssFontVariantLigaturesValue(val mode: CssFontVariantLigatures?)
internal data class CssFontKerningValue(val mode: CssFontKerning?)
internal data class CssFontStretchValue(val percent: Float?)
internal data class CssFontSizeAdjustValue(val ratio: Float?, val valid: Boolean = true)
internal data class CssFontFeatureSettingsValue(val raw: String, val settings: List<CssFontFeatureSetting>?)

internal fun cssFontVariantCaps(value: String): CssFontVariantCapsValue =
    CssFontVariantCapsValue(when (value.trim().lowercase()) {
        "normal" -> CssFontVariantCaps.Normal
        "small-caps" -> CssFontVariantCaps.SmallCaps
        "all-small-caps" -> CssFontVariantCaps.AllSmallCaps
        "petite-caps" -> CssFontVariantCaps.PetiteCaps
        "all-petite-caps" -> CssFontVariantCaps.AllPetiteCaps
        "unicase" -> CssFontVariantCaps.Unicase
        "titling-caps" -> CssFontVariantCaps.TitlingCaps
        else -> null
    })

internal fun cssFontKerning(value: String): CssFontKerningValue =
    CssFontKerningValue(when (value.trim().lowercase()) {
        "auto" -> CssFontKerning.Auto
        "normal" -> CssFontKerning.Normal
        "none" -> CssFontKerning.None
        else -> null
    })

internal fun cssFontVariantLigatures(value: String): CssFontVariantLigaturesValue =
    CssFontVariantLigaturesValue(when (value.cssFontValueTrim().lowercase()) {
        "normal", "common-ligatures" -> CssFontVariantLigatures.Normal
        "none", "no-common-ligatures" -> CssFontVariantLigatures.None
        else -> null
    })

internal fun cssFontFeatureSettings(value: String): CssFontFeatureSettingsValue {
    val raw = value.cssFontValueTrim()
    if (raw.equals("normal", ignoreCase = true)) return CssFontFeatureSettingsValue(raw, emptyList())
    val groups = fontFeatureGroups(raw) ?: return CssFontFeatureSettingsValue(raw, null)
    val settings = mutableMapOf<String, CssFontFeatureSetting>()
    for (group in groups) {
        val setting = fontFeatureSetting(group) ?: return CssFontFeatureSettingsValue(raw, null)
        settings[setting.tag] = setting
    }
    return CssFontFeatureSettingsValue(raw, settings.values.sortedBy { it.tag })
}

/** 冻结列表只识别引号，不将括号当作分组；空组也参与校验。 */
private fun fontFeatureGroups(value: String): List<String>? {
    val groups = mutableListOf<String>()
    var start = 0
    var quote: Char? = null
    var escaped = false
    for ((index, char) in value.withIndex()) {
        if (escaped) { escaped = false; continue }
        if (quote != null && char == '\\') { escaped = true; continue }
        if (quote != null) {
            if (char == quote) quote = null
            continue
        }
        when (char) {
            '\'', '"' -> quote = char
            ',' -> { groups += value.substring(start, index); start = index + 1 }
        }
    }
    if (quote != null) return null
    groups += value.substring(start)
    return groups
}

private fun fontFeatureSetting(value: String): CssFontFeatureSetting? {
    val raw = value.cssFontValueTrim()
    val quote = raw.firstOrNull()?.takeIf { it == '\'' || it == '"' } ?: return null
    val close = raw.indexOf(quote, startIndex = 1).takeIf { it >= 0 } ?: return null
    // 与冻结实现一致，首个同类引号结束标签，不进行 CSS 字符串解转义。
    val tag = raw.substring(1, close)
    if (tag.length != 4 || tag.any { it !in '\u0020'..'\u007e' }) return null
    val rest = raw.substring(close + 1).cssFontValueTrim()
    val number = when (rest.lowercase()) {
        "", "on" -> 1L
        "off" -> 0L
        else -> fontFeatureInteger(rest) ?: return null
    }
    return CssFontFeatureSetting(tag, number)
}

private fun fontFeatureInteger(value: String): Long? {
    val negative = value.startsWith('-')
    val digits = if (value.startsWith('+') || negative) value.substring(1) else value
    if (!digits.startsWith("0x", ignoreCase = true)) {
        if (digits.isEmpty() || digits.any { it !in '0'..'9' }) return null
        return value.toLongOrNull()
    }
    val hex = digits.substring(2)
    if (hex.isEmpty() || hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
    val number = hex.toULongOrNull(16) ?: return null
    if (negative && number > 0x8000000000000000uL) return null
    // 无负号十六进制按 unsigned64 读取后保留二补码，匹配 Dart 原生 int.tryParse。
    return if (negative) -number.toLong() else number.toLong()
}

/** 新增字体与文字排版属性按冻结 Dart trim 裁切原值，包含 NEL 与 BOM。 */
internal fun String.cssFontValueTrim(): String = trim {
    it in '\u0009'..'\u000d' || it == ' ' || it == '\u0085' || it == '\u00a0' || it == '\u1680' ||
        it in '\u2000'..'\u200a' || it == '\u2028' || it == '\u2029' || it == '\u202f' ||
        it == '\u205f' || it == '\u3000' || it == '\ufeff'
}

internal fun cssFontStretch(value: String): CssFontStretchValue {
    val token = value.trim().lowercase()
    val percent = when (token) {
        "ultra-condensed" -> 50f
        "extra-condensed" -> 62.5f
        "condensed" -> 75f
        "semi-condensed" -> 87.5f
        "normal" -> 100f
        "semi-expanded" -> 112.5f
        "expanded" -> 125f
        "extra-expanded" -> 150f
        "ultra-expanded" -> 200f
        else -> token.removeSuffix("%").toFloatOrNull()?.takeIf {
            token.endsWith('%') && it.isFinite() && it in 50f..200f
        }
    }
    return CssFontStretchValue(percent)
}

internal fun cssFontSizeAdjust(value: String): CssFontSizeAdjustValue {
    val token = value.trim().lowercase()
    val ratio = if (token == "none") null else token.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }
    return CssFontSizeAdjustValue(ratio, token == "none" || ratio != null)
}

enum class CssWordBreak { Normal, BreakAll, KeepAll }
enum class CssOverflowWrap { Normal, BreakWord, Anywhere }
enum class CssLineBreak { Auto, Loose, Normal, Strict, Anywhere }

internal fun cssWordBreak(value: String): CssWordBreakValue = CssWordBreakValue(when (value) {
    "normal" -> CssWordBreak.Normal
    "break-all" -> CssWordBreak.BreakAll
    "keep-all" -> CssWordBreak.KeepAll
    else -> null
})

internal fun cssOverflowWrap(value: String): CssOverflowWrapValue = CssOverflowWrapValue(when (value) {
    "normal" -> CssOverflowWrap.Normal
    "break-word" -> CssOverflowWrap.BreakWord
    "anywhere" -> CssOverflowWrap.Anywhere
    else -> null
})

internal fun cssLineBreak(value: String): CssLineBreakValue = CssLineBreakValue(when (value) {
    "auto" -> CssLineBreak.Auto
    "loose" -> CssLineBreak.Loose
    "normal" -> CssLineBreak.Normal
    "strict" -> CssLineBreak.Strict
    "anywhere" -> CssLineBreak.Anywhere
    else -> null
})

internal fun cssTabSize(value: String): CssTabSizeValue {
    val size = if (TAB_SIZE_EM.matches(value)) value.dropLast(2).toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
        ?.let { kotlin.math.floor(it + .5).coerceIn(1.0, 64.0).toInt() }
    else value.toLongOrNull()?.takeIf { it > 0 }?.coerceIn(1L, 64L)?.toInt()
    return CssTabSizeValue(size)
}

private val TAB_SIZE_EM = Regex("[\\d.]+em")

enum class CssTextTransform { None, Uppercase, Lowercase, Capitalize }

/** Explicit CJK/Latin spacing toggle. Unspecified books retain authored spacing. */
enum class CssTextAutospace { None, Normal }

/** 与冻结 CSS 一致；Normal 表示显式 `space-all`，未声明的默认值是 TrimAdjacent。 */
enum class CssTextSpacingTrim { Normal, TrimAdjacent, TrimStart, TrimBoth, SpaceFirst, TrimAll }

internal fun cssTextAutospace(value: String): CssTextAutospaceValue =
    CssTextAutospaceValue(when (value.trim().lowercase()) {
        "normal", "ideograph-alpha" -> CssTextAutospace.Normal
        "none", "no-autospace" -> CssTextAutospace.None
        else -> null
    })

internal fun cssTextSpacingTrim(value: String): CssTextSpacingTrimValue =
    CssTextSpacingTrimValue(when (value.cssFontValueTrim().lowercase()) {
        "normal", "auto", "trim-adjacent" -> CssTextSpacingTrim.TrimAdjacent
        "trim-start" -> CssTextSpacingTrim.TrimStart
        "trim-both" -> CssTextSpacingTrim.TrimBoth
        "space-first" -> CssTextSpacingTrim.SpaceFirst
        "trim-all" -> CssTextSpacingTrim.TrimAll
        "space-all" -> CssTextSpacingTrim.Normal
        else -> null
    })

enum class CssHyphens { None, Manual, Auto }

internal fun cssHyphens(value: String) = CssHyphensValue(when (value.trim().lowercase()) {
    "none" -> CssHyphens.None
    "manual" -> CssHyphens.Manual
    "auto" -> CssHyphens.Auto
    else -> null
})

internal fun cssTextTransform(value: String): CssTextTransformValue = CssTextTransformValue(when (value.trim().lowercase()) {
    "none" -> CssTextTransform.None
    "uppercase" -> CssTextTransform.Uppercase
    "lowercase" -> CssTextTransform.Lowercase
    "capitalize" -> CssTextTransform.Capitalize
    else -> null
})

internal fun cssTextJustify(value: String): CssTextJustifyValue = CssTextJustifyValue(when (value.trim().lowercase()) {
    "auto", "normal" -> CssTextJustify.Auto
    "inter-word" -> CssTextJustify.InterWord
    "inter-character" -> CssTextJustify.InterCharacter
    "distribute" -> CssTextJustify.Distribute
    "justify-all" -> CssTextJustify.JustifyAll
    else -> null
})

internal data class CssListType(val type: CssListStyleType, val text: String? = null)

internal fun cssListType(value: String): CssListType? {
    val cursor = CssCursor(value.cssTrim())
    if (cursor.next == '\'' || cursor.next == '"') {
        val text = cursor.string() ?: return null
        return CssListType(CssListStyleType.Custom, text).takeIf { cursor.next == null }
    }
    val type = when (value.lowercase()) {
        "disc" -> CssListStyleType.Disc
        "circle" -> CssListStyleType.Circle
        "square" -> CssListStyleType.Square
        "decimal", "decimal-leading-zero" -> CssListStyleType.Decimal
        "lower-roman" -> CssListStyleType.LowerRoman
        "upper-roman" -> CssListStyleType.UpperRoman
        "lower-alpha", "lower-latin" -> CssListStyleType.LowerAlpha
        "upper-alpha", "upper-latin" -> CssListStyleType.UpperAlpha
        "none" -> CssListStyleType.None
        else -> return null
    }
    return CssListType(type)
}

internal fun cssListPosition(value: String): CssListStylePosition? = when (value.lowercase()) {
    "inside" -> CssListStylePosition.Inside
    "outside" -> CssListStylePosition.Outside
    else -> null
}

internal data class CssAspectRatio(val ratio: Float, val preferIntrinsic: Boolean)

internal fun cssAspectRatio(raw: String): Any? {
    if (raw == "auto") return CssKeyword.Auto
    val words = raw.cssWords()
    val auto = words.firstOrNull() == "auto" || words.lastOrNull() == "auto"
    val value = when {
        words.firstOrNull() == "auto" -> raw.removePrefix("auto")
        words.lastOrNull() == "auto" -> raw.removeSuffix("auto")
        else -> raw
    }
    val ratio = cssRatio(value) ?: return null
    // 退化比例仍参与级联，实际布局与 auto 相同。
    return if (ratio == 0f || ratio.isInfinite()) CssKeyword.Auto else CssAspectRatio(ratio, auto)
}

internal fun cssRatio(value: String): Float? {
    val parts = value.cssSplit("/")
    if (parts.size > 2) return null
    val numerator = ratioNumber(parts.first()) ?: return null
    val denominator = if (parts.size == 2) ratioNumber(parts.last()) ?: return null else 1.0
    if (numerator == 0.0) return 0f
    if (denominator == 0.0) return Float.POSITIVE_INFINITY
    return (numerator / denominator).toFloat().takeIf { it.isFinite() && it > 0f }
}

private fun ratioNumber(token: String): Double? {
    val number = token.cssTrim()
    if (number.startsWith("calc(")) {
        if (number.drop(5).any { it.isLetter() || it == '%' }) return null
        return parseCssCalculation(number)?.evaluate(0f, 0f, 0f)?.coerceAtLeast(0f)?.toDouble()
    }
    if (!CSS_NUMBER.matches(number) || number.endsWith('.') || ".e" in number) return null
    return number.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
}

internal val CSS_NUMBER = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:e[+-]?[0-9]+)?")

/** CSS `mix-blend-mode`；分页阅读器只建模冻结引擎支持的六种模式。 */
enum class CssMixBlendMode { Normal, Multiply, Screen, Overlay, Darken, Lighten }

/** `clip-path` 的四种基本形状与参照盒。 */
enum class CssClipPathKind { Inset, Circle, Ellipse, Polygon }

enum class CssGeometryBox { MarginBox, BorderBox, PaddingBox, ContentBox }

enum class CssClipRadiusExtent { ClosestSide, FarthestSide }

/** 百分比分别相对参照盒宽、高；解析期已把 em/rem 等换算为像素。 */
data class CssClipPoint(val x: CssLength, val y: CssLength)

data class CssClipPath(
    val kind: CssClipPathKind,
    val insetTop: CssLength = CssLength(0f, CssLengthUnit.Percent),
    val insetRight: CssLength = CssLength(0f, CssLengthUnit.Percent),
    val insetBottom: CssLength = CssLength(0f, CssLengthUnit.Percent),
    val insetLeft: CssLength = CssLength(0f, CssLengthUnit.Percent),
    val insetRadiiX: List<CssLength> = emptyList(),
    val insetRadiiY: List<CssLength> = emptyList(),
    val circleRadius: CssLength? = null,
    val circleExtent: CssClipRadiusExtent? = null,
    val ellipseRadiusX: CssLength? = null,
    val ellipseRadiusY: CssLength? = null,
    val ellipseExtentX: CssClipRadiusExtent? = null,
    val ellipseExtentY: CssClipRadiusExtent? = null,
    val centerX: CssLength = CssLength(50f, CssLengthUnit.Percent),
    val centerY: CssLength = CssLength(50f, CssLengthUnit.Percent),
    val points: List<CssClipPoint> = emptyList(),
    val evenOdd: Boolean = false,
    val geometryBox: CssGeometryBox = CssGeometryBox.BorderBox,
)

/** `transform` 函数种类（绘制层按 [CssTransform.kind] 分派）。 */
enum class CssTransformKind { Translate, Scale, Rotate, Skew, Matrix }

/**
 * `transform` 里的单个变换函数，按声明顺序合成。
 * translate 的百分比分别以边框盒宽、高为基准；角度单位为度，顺时针为正。
 */
data class CssTransform(
    val kind: CssTransformKind,
    val x: CssLength? = null,
    val y: CssLength? = null,
    val sx: Float? = null,
    /** null 表示与 [sx] 相同。 */
    val sy: Float? = null,
    val angleDeg: Float? = null,
    val axDeg: Float = 0f,
    val ayDeg: Float = 0f,
    val values: List<Float>? = null,
)

/** CSS `filter` 函数种类；按声明顺序作用于整组内容。 */
enum class CssFilterKind { Blur, Grayscale, Sepia, Brightness, Contrast, Saturate, HueRotate, Invert, Opacity, DropShadow }

data class CssDropShadow(
    val offsetX: Float,
    val offsetY: Float,
    val blur: Float = 0f,
    val color: UInt = 0xFF000000u,
)

data class CssFilter(
    val kind: CssFilterKind,
    val amount: Float = 0f,
    val shadow: CssDropShadow? = null,
)

enum class CssFloat { None, Left, Right }

enum class CssClear { None, Left, Right, Both }

enum class CssFlexDirection { Row, RowReverse, Column, ColumnReverse }

enum class CssFlexWrap { NoWrap, Wrap, WrapReverse }

enum class CssJustifyContent { FlexStart, FlexEnd, Center, SpaceBetween, SpaceAround, SpaceEvenly }

enum class CssAlignItems { Stretch, FlexStart, FlexEnd, Center, Baseline }

enum class CssAlignContent { Stretch, FlexStart, FlexEnd, Center, SpaceBetween, SpaceAround, SpaceEvenly }

internal fun cssFlexDirection(value: String): CssFlexDirection? = when (value.trim().lowercase()) {
    "row" -> CssFlexDirection.Row
    "row-reverse" -> CssFlexDirection.RowReverse
    "column" -> CssFlexDirection.Column
    "column-reverse" -> CssFlexDirection.ColumnReverse
    else -> null
}

internal fun cssFlexWrap(value: String): CssFlexWrap? = when (value.trim().lowercase()) {
    "nowrap" -> CssFlexWrap.NoWrap
    "wrap" -> CssFlexWrap.Wrap
    "wrap-reverse" -> CssFlexWrap.WrapReverse
    else -> null
}

internal fun cssJustifyContent(value: String): CssJustifyContent? = when (value.trim().lowercase()) {
    "flex-start", "start", "left" -> CssJustifyContent.FlexStart
    "flex-end", "end", "right" -> CssJustifyContent.FlexEnd
    "center" -> CssJustifyContent.Center
    "space-between" -> CssJustifyContent.SpaceBetween
    "space-around" -> CssJustifyContent.SpaceAround
    "space-evenly" -> CssJustifyContent.SpaceEvenly
    else -> null
}

internal fun cssAlignItems(value: String): CssAlignItems? = when (value.trim().lowercase()) {
    "stretch", "normal" -> CssAlignItems.Stretch
    "flex-start", "start", "self-start" -> CssAlignItems.FlexStart
    "flex-end", "end", "self-end" -> CssAlignItems.FlexEnd
    "center" -> CssAlignItems.Center
    "baseline" -> CssAlignItems.Baseline
    else -> null
}

internal fun cssAlignContent(value: String): CssAlignContent? = when (value.trim().lowercase()) {
    "stretch", "normal" -> CssAlignContent.Stretch
    "flex-start", "start" -> CssAlignContent.FlexStart
    "flex-end", "end" -> CssAlignContent.FlexEnd
    "center" -> CssAlignContent.Center
    "space-between" -> CssAlignContent.SpaceBetween
    "space-around" -> CssAlignContent.SpaceAround
    "space-evenly" -> CssAlignContent.SpaceEvenly
    else -> null
}

internal fun cssFlexFactor(value: String): Float? =
    value.trim().toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }

/** 透明度接受数字和百分比，按计算值钳制。 */
internal fun cssOpacity(value: String): Float? {
    val number = value.removeSuffix("%")
    if (number.lastOrNull()?.isWhitespace() == true) return null
    val amount = number.toFloatOrNull()?.takeIf(Float::isFinite) ?: return null
    return (if (value.endsWith('%')) amount / 100f else amount).coerceIn(0f, 1f)
}

internal fun cssMixBlendMode(value: String): CssMixBlendMode? = when (value) {
    "normal" -> CssMixBlendMode.Normal
    "multiply" -> CssMixBlendMode.Multiply
    "screen" -> CssMixBlendMode.Screen
    "overlay" -> CssMixBlendMode.Overlay
    "darken" -> CssMixBlendMode.Darken
    "lighten" -> CssMixBlendMode.Lighten
    else -> null
}

/** 相对字号在级联后替换，含百分比的计算式保留到绘制时求值。 */
private fun shapeLength(token: String): CssLength? = cssMeasure(token)?.length(16f, 16f)

/** 变换列表中任一函数无效时丢弃整条声明，保留级联中的旧值。 */
internal fun cssTransforms(value: String): List<CssTransform>? {
    if (value.equals("none", ignoreCase = true)) return emptyList()
    val cursor = CssCursor(value)
    val result = mutableListOf<CssTransform>()
    while (cursor.next != null) {
        val name = cursor.identifier()?.lowercase() ?: return null
        val args = cursor.group('(', ')') ?: return null
        result += cssTransformFunction(name, args.cssSplit(",").map(String::cssTrim)) ?: return null
        cursor.skipSpace()
    }
    return result.takeIf { it.isNotEmpty() }
}

private fun cssTransformNumber(token: String): Float? {
    val text = token.trim()
    if (text.endsWith("%")) return text.dropLast(1).toFloatOrNull()?.div(100f)?.takeIf { it.isFinite() }
    return text.toFloatOrNull()?.takeIf { it.isFinite() }
}

private val CSS_ANGLE = Regex("""([-+]?(?:\d+|\d*\.\d+)(?:[eE][+-]?\d+)?)(deg|grad|rad|turn)?""")

internal fun cssAngleDegrees(token: String): Float? {
    val match = CSS_ANGLE.matchEntire(token.trim()) ?: return null
    val amount = match.groupValues[1].toFloatOrNull() ?: return null
    return when (match.groupValues[2]) {
        "grad" -> amount * 0.9f
        "rad" -> amount * 180f / PI.toFloat()
        "turn" -> amount * 360f
        else -> amount
    }.takeIf { it.isFinite() }
}

private fun cssTransformFunction(name: String, args: List<String>): CssTransform? {
    if (name == "matrix") {
        if (args.size != 6) return null
        val values = args.map { it.toFloatOrNull()?.takeIf(Float::isFinite) ?: return null }
        return CssTransform(CssTransformKind.Matrix, values = values)
    }
    val pair = name == "scale" || name == "translate" || name == "skew"
    if (args.size != 1 && !(pair && args.size == 2)) return null
    return when (name) {
        "translate", "translatex", "translatey" -> {
            val a = shapeLength(args.first()) ?: return null
            val b = if (args.size == 2) shapeLength(args[1]) ?: return null else CssLength(0f)
            if (name == "translatey") CssTransform(CssTransformKind.Translate, x = b, y = a)
            else CssTransform(CssTransformKind.Translate, x = a, y = b)
        }
        "scale", "scalex", "scaley" -> scaleTransform(name, args)
        "rotate", "skew", "skewx", "skewy" -> angleTransform(name, args)
        else -> null
    }
}

private fun scaleTransform(name: String, args: List<String>): CssTransform? {
    val first = cssTransformNumber(args.first()) ?: return null
    val second = if (args.size == 2) cssTransformNumber(args[1]) ?: return null else null
    return when (name) {
        "scalex" -> CssTransform(CssTransformKind.Scale, sx = first, sy = 1f)
        "scaley" -> CssTransform(CssTransformKind.Scale, sx = 1f, sy = first)
        else -> CssTransform(CssTransformKind.Scale, sx = first, sy = second)
    }
}

private fun angleTransform(name: String, args: List<String>): CssTransform? {
    fun angle(token: String): Float? = cssAngleDegrees(token.lowercase())?.takeIf { it == 0f || token.last().isLetter() }
    val first = angle(args.first()) ?: return null
    val second = if (args.size == 2) angle(args[1]) ?: return null else 0f
    return when (name) {
        "rotate" -> CssTransform(CssTransformKind.Rotate, angleDeg = first)
        "skewy" -> CssTransform(CssTransformKind.Skew, ayDeg = first)
        else -> CssTransform(CssTransformKind.Skew, axDeg = first, ayDeg = second)
    }
}

/** transform-origin 的横纵坐标；百分比以边框盒宽/高为基准。 */
internal fun cssTransformOrigin(value: String): Pair<CssLength, CssLength>? {
    val tokens = value.trim().lowercase().cssWords()
    if (tokens.isEmpty() || tokens.size > 3) return null
    val center = CssLength(50f, CssLengthUnit.Percent)
    fun axis(token: String): CssLength? = when (token) {
        "left", "top" -> CssLength(0f, CssLengthUnit.Percent)
        "right", "bottom" -> CssLength(100f, CssLengthUnit.Percent)
        "center" -> center
        else -> shapeLength(token)
    }
    if (tokens.size == 1) {
        val token = tokens[0]
        val value = axis(token) ?: return null
        return if (token == "top" || token == "bottom") center to value else value to center
    }
    val first = axis(tokens[0]) ?: return null
    val second = axis(tokens[1]) ?: return null
    if (tokens.size == 3 && cssMeasure(tokens[2])?.unit?.let { it != CssUnit.Percent } != true) return null
    val verticalFirst = tokens[0] == "top" || tokens[0] == "bottom"
    val horizontalLast = tokens[1] == "left" || tokens[1] == "right"
    if (!verticalFirst && !horizontalLast) return first to second
    if (!verticalFirst && tokens[0] != "center" || !horizontalLast && tokens[1] != "center") return null
    return second to first
}

/** 同一声明可用于不同文字颜色的元素，只重建跟随当前颜色的投影。 */
internal data class CssFilterList(private val filters: List<CssFilter>, private val current: List<Int>) {
    fun resolve(color: UInt?): List<CssFilter> {
        if (current.isEmpty() || color == null || color == 0xFF000000u) return filters
        val resolved = filters.toMutableList()
        for (index in current) {
            val original = filters[index]
            resolved[index] = original.copy(shadow = original.shadow?.copy(color = color))
        }
        return resolved
    }
}

/** 按函数边界读取滤镜，未知函数与 SVG 引用沿用原有跳过策略。 */
internal fun cssFilters(value: String): CssFilterList {
    val cursor = CssCursor(value.trim().lowercase())
    val current = mutableListOf<Int>()
    val filters = buildList {
        while (cursor.next != null) {
            val name = cursor.readTo("(").cssTrim()
            val args = cursor.group('(', ')')?.cssTrim() ?: break
            if (name == "drop-shadow") {
                val shadow = cssDropShadow(args) { current.add(size) } ?: continue
                add(CssFilter(CssFilterKind.DropShadow, shadow = shadow))
            } else {
                cssFilterFunction(name, args)?.let(::add)
            }
        }
    }
    return CssFilterList(filters, current)
}

private fun cssFilterFunction(name: String, args: String): CssFilter? = when (name) {
    "blur" -> CssFilter(CssFilterKind.Blur, cssFilterLength(args)?.coerceAtLeast(0f) ?: 0f)
    "grayscale" -> CssFilter(CssFilterKind.Grayscale, cssFilterAmount(args, 1f))
    "sepia" -> CssFilter(CssFilterKind.Sepia, cssFilterAmount(args, 1f))
    "brightness" -> CssFilter(CssFilterKind.Brightness, cssFilterAmount(args, 1f))
    "contrast" -> CssFilter(CssFilterKind.Contrast, cssFilterAmount(args, 1f))
    "saturate" -> CssFilter(CssFilterKind.Saturate, cssFilterAmount(args, 1f))
    "hue-rotate" -> CssFilter(CssFilterKind.HueRotate, cssAngleDegrees(args) ?: 0f)
    "invert" -> CssFilter(CssFilterKind.Invert, cssFilterAmount(args, 1f))
    "opacity" -> CssFilter(CssFilterKind.Opacity, cssFilterAmount(args, 1f))
    else -> null
}

/** 滤镜数值：`50%` → 0.5，纯数字原样，缺省或非法取 fallback。 */
private fun cssFilterAmount(args: String, fallback: Float): Float {
    val text = args.trim()
    if (text.isEmpty()) return fallback
    if (text.endsWith("%")) return text.dropLast(1).toFloatOrNull()?.div(100f)?.takeIf { it.isFinite() } ?: fallback
    return text.toFloatOrNull()?.takeIf { it.isFinite() } ?: fallback
}

/** drop-shadow 的长度不接受百分比，按冻结语义落到 0；em/rem 在声明期按 16px 近似。 */
private fun cssFilterLength(token: String): Float? {
    val measure = cssMeasure(token) ?: return null
    return when (measure.unit) {
        CssUnit.Percent -> 0f
        else -> measure.length(16f, 16f).value
    }.takeIf { it.isFinite() }
}

private inline fun cssDropShadow(args: String, onCurrentColor: () -> Unit): CssDropShadow? {
    var color: Any? = null
    val lengths = mutableListOf<Float>()
    for (token in args.cssWords()) {
        val length = cssFilterLength(token)
        when {
            length != null && lengths.size < 3 -> lengths += length
            color == null -> color = cssColor(token) ?: return null
            else -> return null
        }
    }
    if (lengths.size < 2) return null
    if (color == null || color == CssKeyword.CurrentColor) onCurrentColor()
    return CssDropShadow(
        offsetX = lengths[0],
        offsetY = lengths[1],
        blur = lengths.getOrNull(2)?.coerceAtLeast(0f) ?: 0f,
        color = color as? UInt ?: 0xFF000000u,
    )
}

/** 解析 `clip-path` 四种基本形状；不支持 SVG 引用，无效值返回 null。 */
internal fun cssClipPath(value: String): CssClipPath? {
    val text = value.trim()
    val match = Regex("(?is)^(inset|circle|ellipse|polygon)\\((.*)\\)(?:\\s+([a-z-]+))?$").matchEntire(text)
        ?: return null
    val kind = match.groupValues[1].lowercase()
    val geometryBox = when (match.groupValues[3].lowercase()) {
        "" , "border-box" -> CssGeometryBox.BorderBox
        "margin-box" -> CssGeometryBox.MarginBox
        "padding-box" -> CssGeometryBox.PaddingBox
        "content-box" -> CssGeometryBox.ContentBox
        else -> return null
    }
    val inner = match.groupValues[2].trim()
    if (kind == "inset") {
        val round = Regex("(?i)\\s+round\\s+").find(inner)
        val offsetsRaw = if (round == null) inner else inner.substring(0, round.range.first).trim()
        val offsets = offsetsRaw.cssWords()
        if (offsets.isEmpty() || offsets.size > 4) return null
        val parsed = offsets.map { shapeLength(it) ?: return null }.toMutableList()
        while (parsed.size < 4) parsed += parsed[if (parsed.size <= 2) 0 else 1]
        var radiiX = emptyList<CssLength>()
        var radiiY = emptyList<CssLength>()
        if (round != null) {
            val roundRaw = inner.substring(round.range.last + 1).trim()
            if (roundRaw.isEmpty()) return null
            val halves = roundRaw.cssSplit("/").map(String::cssTrim)
            if (halves.size > 2) return null
            fun radii(source: String): List<CssLength>? {
                val tokens = source.cssWords()
                if (tokens.isEmpty() || tokens.size > 4) return null
                return tokens.map { shapeLength(it)?.takeIf { length -> length.value >= 0f } ?: return null }
            }
            radiiX = radii(halves[0]) ?: return null
            if (halves.size == 2) radiiY = radii(halves[1]) ?: return null
        }
        return CssClipPath(
            CssClipPathKind.Inset, parsed[0], parsed[1], parsed[2], parsed[3],
            radiiX, radiiY, geometryBox = geometryBox,
        )
    }
    if (kind == "polygon") {
        val parts = inner.cssSplit(",").map(String::cssTrim)
        var start = 0
        var evenOdd = false
        if (parts.firstOrNull()?.lowercase() in setOf("evenodd", "nonzero")) {
            evenOdd = parts[0].equals("evenodd", ignoreCase = true)
            start = 1
        }
        if (start >= parts.size) return null
        val points = parts.drop(start).map { part ->
            val tokens = part.cssWords()
            if (tokens.size != 2) return null
            CssClipPoint(shapeLength(tokens[0]) ?: return null, shapeLength(tokens[1]) ?: return null)
        }
        return CssClipPath(CssClipPathKind.Polygon, points = points, evenOdd = evenOdd, geometryBox = geometryBox)
    }
    val at = Regex("(?i)\\s+at\\s+").find(inner)
    val radiusRaw = if (at == null) inner else inner.substring(0, at.range.first).trim()
    val positionRaw = if (at == null) "" else inner.substring(at.range.last + 1).trim()
    fun keyword(token: String): CssLength? = when (token.lowercase()) {
        "left", "top" -> CssLength(0f, CssLengthUnit.Percent)
        "right", "bottom" -> CssLength(100f, CssLengthUnit.Percent)
        "center" -> CssLength(50f, CssLengthUnit.Percent)
        else -> shapeLength(token)
    }
    val positionTokens = positionRaw.cssWords()
    val center = when {
        positionTokens.isEmpty() -> CssLength(50f, CssLengthUnit.Percent) to CssLength(50f, CssLengthUnit.Percent)
        positionTokens.size == 1 -> {
            val token = positionTokens[0].lowercase()
            val value = keyword(token) ?: return null
            if (token == "top" || token == "bottom") CssLength(50f, CssLengthUnit.Percent) to value
            else value to CssLength(50f, CssLengthUnit.Percent)
        }
        positionTokens.size == 2 -> {
            var first = positionTokens[0]
            var second = positionTokens[1]
            if (first.lowercase() in setOf("top", "bottom") && second.lowercase() in setOf("left", "right", "center")) {
                val swap = first
                first = second
                second = swap
            }
            (keyword(first) ?: return null) to (keyword(second) ?: return null)
        }
        else -> return null
    }
    if (kind == "circle") {
        var radius: CssLength? = null
        var extent: CssClipRadiusExtent? = null
        if (radiusRaw.isNotEmpty()) {
            when (radiusRaw.lowercase()) {
                "closest-side" -> extent = CssClipRadiusExtent.ClosestSide
                "farthest-side" -> extent = CssClipRadiusExtent.FarthestSide
                else -> radius = shapeLength(radiusRaw)?.takeIf { it.value >= 0f } ?: return null
            }
        } else extent = CssClipRadiusExtent.ClosestSide
        return CssClipPath(
            CssClipPathKind.Circle, circleRadius = radius, circleExtent = extent,
            centerX = center.first, centerY = center.second, geometryBox = geometryBox,
        )
    }
    if (radiusRaw.isEmpty()) return CssClipPath(
        CssClipPathKind.Ellipse, ellipseExtentX = CssClipRadiusExtent.ClosestSide,
        ellipseExtentY = CssClipRadiusExtent.ClosestSide,
        centerX = center.first, centerY = center.second, geometryBox = geometryBox,
    )
    val radiiRaw = radiusRaw.cssWords()
    if (radiiRaw.size != 2) return null
    fun radius(token: String): Pair<CssLength?, CssClipRadiusExtent?>? {
        return when (token.lowercase()) {
            "closest-side" -> null to CssClipRadiusExtent.ClosestSide
            "farthest-side" -> null to CssClipRadiusExtent.FarthestSide
            else -> (shapeLength(token)?.takeIf { it.value >= 0f } ?: return null) to null
        }
    }
    val rx = radius(radiiRaw[0]) ?: return null
    val ry = radius(radiiRaw[1]) ?: return null
    return CssClipPath(
        CssClipPathKind.Ellipse, ellipseRadiusX = rx.first, ellipseExtentX = rx.second,
        ellipseRadiusY = ry.first, ellipseExtentY = ry.second,
        centerX = center.first, centerY = center.second, geometryBox = geometryBox,
    )
}

/** `flex-basis` 的 auto、content 与长度三态。 */
internal data class CssFlexBasis(val measure: CssMeasure? = null, val content: Boolean = false)

internal fun cssColumnCount(value: String): Int? = value.trim().toIntOrNull()?.takeIf { it >= 1 }

internal fun cssColumnWidth(value: String): CssMeasure? =
    cssMeasure(value)?.takeIf { it.value > 0f && it.unit != CssUnit.Percent }

/** `column-gap: normal` 与显式长度在 flex 中共用数值，但多栏需要区分 1em 默认值。 */
internal data class CssColumnGap(val measure: CssMeasure?, val normal: Boolean)

internal fun cssColumnGap(value: String): CssColumnGap? {
    val token = value.trim().lowercase()
    if (token == "normal") return CssColumnGap(null, true)
    return cssMeasure(token)?.takeIf { it.unit != CssUnit.Percent && it.value >= 0f }
        ?.let { CssColumnGap(it, false) }
}

/** `columns: <count> || <width>`；两值可互换，省略项回到 auto。 */
internal fun cssColumnsShorthand(value: String): Pair<Int?, CssMeasure?>? {
    val words = value.cssWords()
    if (words.isEmpty() || words.size > 2) return null
    var count: Int? = null
    var width: CssMeasure? = null
    for (word in words) {
        if (word.equals("auto", ignoreCase = true)) continue
        val parsedCount = cssColumnCount(word)
        if (parsedCount != null) {
            if (count != null) return null
            count = parsedCount
            continue
        }
        val parsedWidth = cssColumnWidth(word)
        if (parsedWidth != null) {
            if (width != null) return null
            width = parsedWidth
            continue
        }
        return null
    }
    return count to width
}

internal fun cssFlexBasis(value: String): CssFlexBasis? {
    val token = value.trim().lowercase()
    if (token == "auto") return CssFlexBasis()
    if (token == "content") return CssFlexBasis(content = true)
    return cssMeasure(token)?.let { CssFlexBasis(it) }
}

/** `flex` 简写展开为 grow／shrink／basis；返回 null 时丢弃整条声明。 */
internal fun cssFlexShorthand(value: String): Triple<Float, Float, CssFlexBasis>? {
    val words = value.cssWords()
    if (words.isEmpty() || words.size > 3) return null
    if (words.size == 1) {
        when (words[0].lowercase()) {
            "none" -> return Triple(0f, 0f, CssFlexBasis())
            "auto" -> return Triple(1f, 1f, CssFlexBasis())
            "initial" -> return Triple(0f, 1f, CssFlexBasis())
        }
    }
    // 单值数字省略 basis 时取 0%；单值尺寸等价于 1 1 <basis>。
    val first = cssFlexFactor(words[0])
    if (words.size == 1) {
        return first?.let { Triple(it, 1f, zeroBasis()) }
            ?: cssFlexBasis(words[0])?.let { Triple(1f, 1f, it) }
    }
    val grow = first ?: return null
    val second = cssFlexFactor(words[1])
    if (words.size == 2) {
        return second?.let { Triple(grow, it, zeroBasis()) }
            ?: cssFlexBasis(words[1])?.let { Triple(grow, 1f, it) }
    }
    val shrink = second ?: return null
    val basis = cssFlexBasis(words[2]) ?: return null
    return Triple(grow, shrink, basis)
}

private fun zeroBasis(): CssFlexBasis = CssFlexBasis(cssMeasure("0%"))

internal fun cssFloat(value: String): CssFloat? = when (value.trim().lowercase()) {
    "none" -> CssFloat.None
    "left", "inline-start" -> CssFloat.Left
    "right", "inline-end" -> CssFloat.Right
    else -> null
}

internal fun cssPosition(value: String): CssPosition? = when (value.trim().lowercase()) {
    "static" -> CssPosition.Static
    "relative" -> CssPosition.Relative
    "absolute" -> CssPosition.Absolute
    "fixed" -> CssPosition.Fixed
    "sticky" -> CssPosition.Sticky
    else -> null
}

internal fun cssObjectFit(value: String): CssObjectFit? = when (value.trim().lowercase()) {
    "fill" -> CssObjectFit.Fill
    "contain" -> CssObjectFit.Contain
    "cover" -> CssObjectFit.Cover
    "none" -> CssObjectFit.None
    "scale-down" -> CssObjectFit.ScaleDown
    else -> null
}

internal fun cssClear(value: String): CssClear? = when (value.trim().lowercase()) {
    "none" -> CssClear.None
    "left", "inline-start" -> CssClear.Left
    "right", "inline-end" -> CssClear.Right
    "both" -> CssClear.Both
    else -> null
}

/** initial-letter 的首值跨行数；第二值按冻结实现忽略，normal/非法值用 null 表示。 */
internal data class CssInitialLetter(val lines: Int?)

/** 解析 initial-letter：normal → null；首个数值 token 大于零时取整，第二 token 忽略。 */
internal fun cssInitialLetter(value: String): CssInitialLetter? {
    val words = value.cssWords()
    if (words.isEmpty()) return null
    if (words.first().equals("normal", ignoreCase = true)) return CssInitialLetter(null)
    if (words.size > 2) return null
    val lines = words.first().toFloatOrNull()?.takeIf { it.isFinite() && it >= 1f && it == kotlin.math.floor(it) }
        ?.roundToInt() ?: return null
    return CssInitialLetter(lines)
}

internal enum class CssUnit { Px, Percent, Em, Rem, Ex, Number, Calc }

internal data class CssMeasure(
    val amount: Double,
    val unit: CssUnit,
    val calculation: CssCalcExpression? = null,
) {
    constructor(value: Float, unit: CssUnit, calculation: CssCalcExpression? = null) :
        this(value.toDouble(), unit, calculation)

    val value: Float get() = amount.toFloat()

    fun length(font: Float, rootFont: Float): CssLength = when (unit) {
        CssUnit.Px -> CssLength(value)
        CssUnit.Percent -> CssLength(value, CssLengthUnit.Percent)
        CssUnit.Em, CssUnit.Number -> CssLength((amount * font).toFloat())
        CssUnit.Rem -> CssLength(value * rootFont)
        CssUnit.Ex -> CssLength(value * font * .5f)
        CssUnit.Calc -> {
            val expression = checkNotNull(calculation)
            if (expression.hasPercent) CssLength(0f, CssLengthUnit.Px, CssCalculation(expression, font, rootFont))
            else CssLength(expression.evaluate(font, rootFont, 0f) ?: 0f)
        }
    }
}

internal sealed interface CssContentPart {
    data class Text(val text: String) : CssContentPart
    data class Image(val src: String) : CssContentPart
    data class Attribute(val name: String) : CssContentPart
    data class Counter(val name: String, val style: String? = null) : CssContentPart
    data class Counters(val name: String, val style: String? = null) : CssContentPart
    data class Quote(val token: CssQuoteToken) : CssContentPart
    /** 语法有效但尚无显示消费者的 token 仍参与级联，不能复活被覆盖的文字。 */
    data object OpaqueContent : CssContentPart
}

internal enum class CssQuoteToken { Open, Close, NoOpen, NoClose }

private val MEASURE = Regex("([+-]?(?:[0-9]*\\.[0-9]+|[0-9]+)(?:e[+-]?[0-9]+)?)([a-z%]*)")
private val ABSOLUTE_UNITS = mapOf("px" to 1f, "in" to 96f, "pt" to 96f / 72f, "pc" to 16f,
    "cm" to 96f / 2.54f, "mm" to 96f / 25.4f, "q" to 96f / 101.6f)

internal fun cssMeasure(raw: String, allowNumber: Boolean = false, fontSize: Boolean = false): CssMeasure? {
    val value = raw.trim().lowercase()
    if (value.startsWith("calc(")) {
        val expression = parseCssCalculation(value) ?: return null
        val number = allowNumber && expression.lengthPower == 0 && !expression.hasPercent
        if (!number && expression.lengthPower != 1) return null
        val sample = expression.evaluate(16f, 16f, 100f) ?: return null
        // 冻结验证只检查 calc 可求值，不按探测宽度拒绝负结果；各属性在使用期钳制。
        return CssMeasure(sample.coerceAtLeast(0f), CssUnit.Calc, expression)
    }
    val token = MEASURE.matchEntire(value)?.groupValues ?: return null
    // 相对字号与无单位行高保留声明倍率，避免在乘字号前先舍入。
    if (fontSize && token[2] == "em" || allowNumber && token[2].isEmpty()) {
        val scale = token[1].toDoubleOrNull()?.takeIf { it.toFloat().isFinite() } ?: return null
        return CssMeasure(scale, if (token[2].isEmpty()) CssUnit.Number else CssUnit.Em)
    }
    val amount = token[1].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    return when (val unit = token[2]) {
        "" -> if (amount == 0f) CssMeasure(0f, CssUnit.Px) else null
        "%" -> CssMeasure(amount, CssUnit.Percent)
        "em" -> CssMeasure(amount, CssUnit.Em)
        "rem" -> CssMeasure(amount, CssUnit.Rem)
        "ex" -> CssMeasure(amount, CssUnit.Ex)
        else -> ABSOLUTE_UNITS[unit]?.let { amount * it }?.takeIf { it.isFinite() }?.let { CssMeasure(it, CssUnit.Px) }
    }
}

private val FONT_SIZES = mapOf(
    "xx-small" to 9f / 16f, "x-small" to 10f / 16f, "small" to 13f / 16f, "medium" to 1f,
    "large" to 9f / 8f, "x-large" to 1.5f, "xx-large" to 2f, "xxx-large" to 3f,
)

internal fun cssFontSize(value: String): CssMeasure? = when (value) {
    "larger" -> CssMeasure(1.2f, CssUnit.Em)
    "smaller" -> CssMeasure(1f / 1.2f, CssUnit.Em)
    else -> FONT_SIZES[value]?.let { CssMeasure(it, CssUnit.Number) }
        ?: cssMeasure(value, fontSize = true)?.takeIf { it.value >= 0f }
}

internal enum class CssRelativeWeight { Bolder, Lighter }

internal fun cssFontWeight(value: String): Any? = when (value) {
    "normal" -> 400
    "bold" -> 700
    "bolder" -> CssRelativeWeight.Bolder
    "lighter" -> CssRelativeWeight.Lighter
    else -> value.toFloatOrNull()?.takeIf { it in 1f..1000f }?.roundToInt()
}

internal fun cssItalic(value: String): Boolean? = when (value) {
    "normal" -> false
    "italic", "oblique" -> true
    else -> null
}

internal fun cssFontFamilies(value: String): List<String>? = value.cssSplit(",").map { raw ->
    val cursor = CssCursor(raw.cssTrim())
    val quoted = cursor.string()
    if (quoted != null) {
        if (cursor.next != null) return null
        quoted
    } else buildList {
        while (cursor.next != null) {
            add(cursor.identifier() ?: return null)
            if (cursor.next != null && !cursor.skipSpace()) return null
        }
    }.takeIf { it.isNotEmpty() }?.joinToString(" ") ?: return null
}

internal fun cssContent(value: String, imageUrl: (String) -> String? = { null }): List<CssContentPart>? = buildList {
    val cursor = CssCursor(value)
    cursor.skipSpace()
    while (cursor.next != null) {
        val quoted = cursor.string()
        if (quoted != null) {
            add(CssContentPart.Text(quoted))
        } else {
            when (cursor.identifier()?.lowercase()) {
                "attr" -> {
                    val attribute = cursor.group('(', ')')?.cssTrim()?.let(::CssCursor) ?: return null
                    val name = attribute.identifier() ?: return null
                    if (attribute.next != null) return null
                    add(CssContentPart.Attribute(name))
                }
                "url" -> {
                    val href = cursor.urlArgument() ?: return null
                    cursor.skipSpace()
                    // 仅纯图片有替换元素语义，混排仍作为不显示的有效赢家。
                    val src = if (isEmpty() && cursor.next == null) imageUrl(href) else null
                    add(if (src == null) CssContentPart.OpaqueContent else CssContentPart.Image(src))
                }
                "counter" -> {
                    val args = cursor.group('(', ')')?.cssSplit(",") ?: return null
                    if (args.size !in 1..2) return null
                    val name = counterIdentifier(args[0]) ?: return null
                    val style = args.getOrNull(1)?.cssTrim()?.takeIf { it.isNotEmpty() }?.let(::counterIdentifier)
                        ?: args.getOrNull(1)?.let { return null }
                    add(CssContentPart.Counter(name, style))
                }
                "counters" -> {
                    val args = cursor.group('(', ')')?.cssSplit(",") ?: return null
                    if (args.size !in 2..3) return null
                    val name = counterIdentifier(args[0]) ?: return null
                    val separatorCursor = CssCursor(args[1].cssTrim())
                    if (separatorCursor.string() == null || separatorCursor.next != null) return null
                    val style = args.getOrNull(2)?.cssTrim()?.let(::counterIdentifier)
                    if (args.size == 3 && style == null) return null
                    add(CssContentPart.Counters(name, style))
                }
                "open-quote" -> add(CssContentPart.Quote(CssQuoteToken.Open))
                "close-quote" -> add(CssContentPart.Quote(CssQuoteToken.Close))
                "no-open-quote" -> add(CssContentPart.Quote(CssQuoteToken.NoOpen))
                "no-close-quote" -> add(CssContentPart.Quote(CssQuoteToken.NoClose))
                else -> return null
            }
        }
        cursor.skipSpace()
    }
}.takeIf { it.isNotEmpty() }

internal fun cssQuotes(value: String, checkCancellation: () -> Unit = {}): CssQuotes? {
    val cursor = CssCursor(value, checkCancellation)
    cursor.skipSpace()
    val keyword = cursor.remainder.cssTrim().lowercase()
    if (keyword == "auto") return CssQuotes.Auto
    if (keyword == "none") return CssQuotes.None

    val strings = mutableListOf<String>()
    while (cursor.next != null) {
        checkCancellation()
        val open = cursor.string() ?: return null
        strings += open
        if (!cursor.skipSpace() && cursor.next != null) return null
    }
    if (strings.isEmpty() || strings.size % 2 != 0) return null
    return CssQuotes.Pairs(strings.chunked(2) { CssQuotePair(it[0], it[1]) })
}

private fun counterIdentifier(value: String): String? {
    val input = CssCursor(value.cssTrim())
    val name = input.identifier() ?: return null
    return name.takeIf { input.next == null && it != "-" && !(it.startsWith('-') && it.getOrNull(1)?.isDigit() == true) }
        ?.takeUnless { it.lowercase() in setOf("none", "initial", "inherit", "unset", "revert", "revert-layer", "default") }
}

internal data class CssCounterDeclaration(val raw: String)

internal fun cssCounterText(value: Int, style: String): String = when (style) {
    "decimal-leading-zero" -> when (value) {
        in 0..9 -> "0$value"
        in -9..-1 -> "-0${-value}"
        else -> "$value"
    }
    "lower-alpha", "lower-latin" -> alphaCounterText(value).lowercase()
    "upper-alpha", "upper-latin" -> alphaCounterText(value)
    "lower-roman" -> romanCounterText(value).lowercase()
    "upper-roman" -> romanCounterText(value)
    else -> "$value"
}

private fun alphaCounterText(value: Int): String {
    if (value <= 0) return "$value"
    var number = value
    val letters = mutableListOf<Char>()
    while (number > 0) {
        val remainder = (number - 1) % 26
        letters += ('A'.code + remainder).toChar()
        number = (number - 1) / 26
    }
    return letters.asReversed().joinToString("")
}

private fun romanCounterText(value: Int): String {
    if (value !in 1..3999) return "$value"
    val symbols = listOf(
        1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC",
        50 to "L", 40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I",
    )
    var remainder = value
    return buildString {
        for ((amount, symbol) in symbols) while (remainder >= amount) {
            append(symbol)
            remainder -= amount
        }
    }
}

internal object CssInlineFlex

internal fun cssDisplay(value: String): Any? = when (value.cssWords().joinToString(" ")) {
    "inline", "inline flow" -> CssDisplay.Inline
    "block", "block flow", "flow-root", "block flow-root" -> CssDisplay.Block
    "none" -> CssDisplay.None
    "inline-block", "inline flow-root" -> CssDisplay.InlineBlock
    "list-item", "block list-item", "list-item block" -> CssDisplay.ListItem
    "table", "block table", "inline-table" -> CssDisplay.Table
    "flex", "block flex" -> CssDisplay.Flex
    "inline-flex", "inline flex" -> CssInlineFlex
    "table-row-group" -> CssDisplay.TableRowGroup
    "table-header-group" -> CssDisplay.TableHeaderGroup
    "table-footer-group" -> CssDisplay.TableFooterGroup
    "table-row" -> CssDisplay.TableRow
    "table-cell" -> CssDisplay.TableCell
    "table-caption" -> CssDisplay.TableCaption
    else -> null
}

internal fun cssBorderCollapse(value: String): CssBorderCollapse? = when (value) {
    "separate" -> CssBorderCollapse.Separate
    "collapse" -> CssBorderCollapse.Collapse
    else -> null
}

internal fun cssTableLayout(value: String): CssTableLayout? = when (value) {
    "auto" -> CssTableLayout.Auto
    "fixed" -> CssTableLayout.Fixed
    else -> null
}

internal fun cssCaptionSide(value: String): CssCaptionSide? = when (value) {
    "top" -> CssCaptionSide.Top
    "bottom" -> CssCaptionSide.Bottom
    else -> null
}

internal fun cssEmptyCells(value: String): CssEmptyCells? = when (value) {
    "show" -> CssEmptyCells.Show
    "hide" -> CssEmptyCells.Hide
    else -> null
}

internal data class CssBorderSpacingSpec(val horizontal: CssMeasure, val vertical: CssMeasure)

/** 一个值同时作用于横纵轴；两个值依次为水平、垂直，均不得为负或百分比。 */
internal fun cssBorderSpacing(value: String): CssBorderSpacingSpec? {
    val words = value.cssWords()
    if (words.size !in 1..2) return null
    fun length(word: String): CssMeasure? = cssMeasure(word)?.takeIf {
        it.value >= 0f && it.unit != CssUnit.Percent && it.unit != CssUnit.Number
    }
    val horizontal = length(words[0]) ?: return null
    val vertical = if (words.size == 2) length(words[1]) ?: return null else horizontal
    return CssBorderSpacingSpec(horizontal, vertical)
}

internal fun cssWhiteSpace(value: String): CssWhiteSpace? = when (value) {
    "normal" -> CssWhiteSpace.Normal
    "pre" -> CssWhiteSpace.Pre
    "pre-wrap", "break-spaces" -> CssWhiteSpace.PreWrap
    "pre-line" -> CssWhiteSpace.PreLine
    "nowrap" -> CssWhiteSpace.NoWrap
    else -> null
}

internal fun cssTextAlign(value: String): CssTextAlign? = when (value) {
    "start", "-webkit-auto", "auto" -> CssTextAlign.Start
    "end" -> CssTextAlign.End
    "left", "-webkit-left" -> CssTextAlign.Left
    "right", "-webkit-right" -> CssTextAlign.Right
    "center", "-webkit-center" -> CssTextAlign.Center
    "justify" -> CssTextAlign.Justify
    else -> null
}

internal fun cssDirection(value: String): CssDirection? = when (value) {
    "ltr" -> CssDirection.Ltr
    "rtl" -> CssDirection.Rtl
    else -> null
}

internal fun cssWritingMode(value: String): CssWritingMode? = when (value) {
    "horizontal-tb", "lr", "lr-tb" -> CssWritingMode.HorizontalTb
    "vertical-rl", "tb", "tb-rl" -> CssWritingMode.VerticalRl
    "vertical-lr" -> CssWritingMode.VerticalLr
    else -> null
}

internal fun cssVisibility(value: String): CssVisibility? = when (value) {
    "visible" -> CssVisibility.Visible
    "hidden" -> CssVisibility.Hidden
    "collapse" -> CssVisibility.Collapse
    else -> null
}

internal fun cssVerticalAlign(value: String): Any? = when (value) {
    "baseline" -> CssVerticalAlign.Baseline
    "sub" -> CssVerticalAlign.Subscript
    "super" -> CssVerticalAlign.Superscript
    "middle" -> CssVerticalAlign.Middle
    "top", "text-top" -> CssVerticalAlign.Top
    "bottom", "text-bottom" -> CssVerticalAlign.Bottom
    else -> cssMeasure(value)
}

internal fun cssTextDecorationLine(value: String): CssTextDecorationLine? = when (value) {
    "underline" -> CssTextDecorationLine.Underline
    "line-through" -> CssTextDecorationLine.LineThrough
    "overline" -> CssTextDecorationLine.Overline
    else -> null
}

internal fun cssTextDecorationStyle(value: String): CssTextDecorationStyle? = when (value) {
    "solid" -> CssTextDecorationStyle.Solid
    "double" -> CssTextDecorationStyle.Double
    "dotted" -> CssTextDecorationStyle.Dotted
    "dashed" -> CssTextDecorationStyle.Dashed
    "wavy" -> CssTextDecorationStyle.Wavy
    else -> null
}

internal fun cssTextOrientation(value: String): CssTextOrientation? = when (value) {
    "mixed" -> CssTextOrientation.Mixed
    "upright" -> CssTextOrientation.Upright
    "sideways", "sideways-right", "sideways-left" -> CssTextOrientation.Sideways
    else -> null
}

internal fun cssTextCombineUpright(value: String): CssTextCombineUpright? = when (value) {
    "none" -> CssTextCombineUpright.None
    "all" -> CssTextCombineUpright.All
    "digits" -> CssTextCombineUpright.Digits
    else -> null
}

/** 省略的形状保留到计算样式时，才能采用当前元素的书写模式与文字方向。 */
internal data class CssTextEmphasisSpec(
    val open: Boolean = false,
    val shape: CssTextEmphasisStyle? = null,
    val custom: String? = null,
) {
    fun resolve(vertical: Boolean): CssTextEmphasisStyle {
        if (custom != null) return CssTextEmphasisStyle.Custom
        val resolved = shape ?: if (vertical) CssTextEmphasisStyle.Sesame else CssTextEmphasisStyle.Circle
        if (!open) return resolved
        return when (resolved) {
            CssTextEmphasisStyle.Dot -> CssTextEmphasisStyle.OpenDot
            CssTextEmphasisStyle.Circle -> CssTextEmphasisStyle.OpenCircle
            CssTextEmphasisStyle.DoubleCircle -> CssTextEmphasisStyle.OpenDoubleCircle
            CssTextEmphasisStyle.Triangle -> CssTextEmphasisStyle.OpenTriangle
            CssTextEmphasisStyle.Sesame -> CssTextEmphasisStyle.OpenSesame
            else -> resolved
        }
    }
}

internal fun cssTextEmphasisStyle(value: String): CssTextEmphasisSpec? {
    val trimmed = value.cssTrim()
    val cursor = CssCursor(trimmed)
    if (cursor.next == '\'' || cursor.next == '"') {
        val custom = cursor.string() ?: return null
        return if (cursor.next == null) CssTextEmphasisSpec(custom = custom) else null
    }
    return parseEmphasisKeywords(trimmed.lowercase().cssWords())
}

private val EMPHASIS_SHAPES = mapOf(
    "dot" to CssTextEmphasisStyle.Dot,
    "circle" to CssTextEmphasisStyle.Circle,
    "double-circle" to CssTextEmphasisStyle.DoubleCircle,
    "triangle" to CssTextEmphasisStyle.Triangle,
    "sesame" to CssTextEmphasisStyle.Sesame,
)

private fun parseEmphasisKeywords(tokens: List<String>): CssTextEmphasisSpec? {
    if (tokens == listOf("none")) return CssTextEmphasisSpec(shape = CssTextEmphasisStyle.None)
    if (tokens.isEmpty()) return null
    var open: Boolean? = null
    var shape: CssTextEmphasisStyle? = null
    for (token in tokens) {
        if (token == "filled" || token == "open") {
            if (open != null) return null
            open = token == "open"
        } else {
            if (shape != null) return null
            shape = EMPHASIS_SHAPES[token] ?: return null
        }
    }
    return CssTextEmphasisSpec(open = open ?: false, shape = shape)
}

private val EMPHASIS_POSITIONS = mapOf(
    setOf("over") to CssTextEmphasisPosition.Over,
    setOf("right") to CssTextEmphasisPosition.Over,
    setOf("over", "right") to CssTextEmphasisPosition.Over,
    setOf("under") to CssTextEmphasisPosition.Under,
    setOf("under", "right") to CssTextEmphasisPosition.Under,
    setOf("left") to CssTextEmphasisPosition.OverLeft,
    setOf("over", "left") to CssTextEmphasisPosition.OverLeft,
    setOf("under", "left") to CssTextEmphasisPosition.UnderLeft,
)

internal fun cssTextEmphasisPosition(value: String): CssTextEmphasisPosition? {
    val tokens = value.cssWords()
    val words = tokens.toSet()
    if (words.size != tokens.size) return null
    return EMPHASIS_POSITIONS[words]
}

internal fun cssRubyPosition(value: String): CssRubyPosition? = when (value) {
    "over" -> CssRubyPosition.Over
    "under" -> CssRubyPosition.Under
    else -> null
}

internal fun cssRubyAlign(value: String): CssRubyAlign? = when (value) {
    "start" -> CssRubyAlign.Start
    "center" -> CssRubyAlign.Center
    "space-between" -> CssRubyAlign.SpaceBetween
    "space-around" -> CssRubyAlign.SpaceAround
    else -> null
}

/** 背景渐变色标；百分比位置存 [position]，像素位置存 [positionPx]。 */
data class CssGradientStop(val color: UInt, val position: Float? = null, val positionPx: Float? = null)

/** `background-image` 的渐变结果；仅支持单层渐变。 */
sealed interface CssGradient {
    val stops: List<CssGradientStop>
    val repeating: Boolean
}

/** CSS 角度从正上方顺时针起算。对角关键字的角度表示正方形中的方向，绘制时按实际宽高修正。 */
class CssLinearGradient internal constructor(
    val angleDegrees: Float,
    override val stops: List<CssGradientStop>,
    override val repeating: Boolean,
    internal val toCorner: Boolean,
) : CssGradient {
    // 保留历史构造、解构与复制签名。仅更换色标或重复方式时仍沿用关键字方向。
    constructor(angleDegrees: Float = 180f, stops: List<CssGradientStop>, repeating: Boolean = false) :
        this(angleDegrees, stops, repeating, false)

    operator fun component1(): Float = angleDegrees
    operator fun component2(): List<CssGradientStop> = stops
    operator fun component3(): Boolean = repeating

    fun copy(
        angleDegrees: Float = this.angleDegrees,
        stops: List<CssGradientStop> = this.stops,
        repeating: Boolean = this.repeating,
    ): CssLinearGradient = CssLinearGradient(
        angleDegrees, stops.withMixOf(this.stops), repeating, toCorner && angleDegrees == this.angleDegrees,
    )

    override fun equals(other: Any?): Boolean = this === other || other is CssLinearGradient &&
        angleDegrees.compareTo(other.angleDegrees) == 0 && toCorner == other.toCorner &&
        repeating == other.repeating && stops.sameStops(other.stops)

    override fun hashCode(): Int {
        val hash = (31 * angleDegrees.hashCode() + stops.gradientHash()) * 31 + repeating.hashCode()
        return if (toCorner) hash.inv() else hash
    }

    override fun toString(): String = "CssLinearGradient(angleDegrees=$angleDegrees, stops=$stops, repeating=$repeating)"
}

enum class CssRadialShape { Circle, Ellipse }

internal sealed interface CssRadialSize {
    enum class Extent(val closest: Boolean, val corner: Boolean) : CssRadialSize {
        ClosestSide(true, false), FarthestSide(false, false), ClosestCorner(true, true), FarthestCorner(false, true),
    }
}

internal data class CssRadialRadii(val x: CssLength, val y: CssLength) : CssRadialSize

/** 保留原五参数构造、解构和复制入口。未指定尺寸时按最远角绘制。 */
class CssRadialGradient(
    val shape: CssRadialShape = CssRadialShape.Ellipse,
    val centerX: CssLength = CssLength(50f, CssLengthUnit.Percent),
    val centerY: CssLength = CssLength(50f, CssLengthUnit.Percent),
    override val stops: List<CssGradientStop>,
    override val repeating: Boolean = false,
) : CssGradient {
    internal var size: CssRadialSize = CssRadialSize.Extent.FarthestCorner
        private set

    internal constructor(
        shape: CssRadialShape, center: CssBackgroundPosition, stops: List<CssGradientStop>,
        repeating: Boolean, size: CssRadialSize,
    ) : this(shape, center.x, center.y, stops, repeating) {
        this.size = size
    }

    operator fun component1(): CssRadialShape = shape
    operator fun component2(): CssLength = centerX
    operator fun component3(): CssLength = centerY
    operator fun component4(): List<CssGradientStop> = stops
    operator fun component5(): Boolean = repeating

    fun copy(
        shape: CssRadialShape = this.shape,
        centerX: CssLength = this.centerX,
        centerY: CssLength = this.centerY,
        stops: List<CssGradientStop> = this.stops,
        repeating: Boolean = this.repeating,
    ): CssRadialGradient = CssRadialGradient(shape, centerX, centerY, stops.withMixOf(this.stops), repeating).also {
        // 圆形和椭圆的显式半径个数不同，更换形状时只沿用通用的尺寸关键字。
        if (shape == this.shape || size is CssRadialSize.Extent) it.size = size
    }

    override fun equals(other: Any?): Boolean = this === other || other is CssRadialGradient &&
        shape == other.shape && size == other.size && centerX == other.centerX && centerY == other.centerY &&
        repeating == other.repeating && stops.sameStops(other.stops)

    override fun hashCode(): Int {
        val position = (shape.hashCode() * 31 + centerX.hashCode()) * 31 + centerY.hashCode()
        val hash = (position * 31 + stops.gradientHash()) * 31 + repeating.hashCode()
        return if (size == CssRadialSize.Extent.FarthestCorner) hash else hash * 31 + size.hashCode()
    }

    override fun toString(): String =
        "CssRadialGradient(shape=$shape, centerX=$centerX, centerY=$centerY, stops=$stops, repeating=$repeating)"
}

/** 色标位置按整圈归一化。保留原构造、解构和复制入口，替换配色时沿用方向与中心。 */
class CssConicGradient internal constructor(
    override val stops: List<CssGradientStop>,
    internal val angleDegrees: Float,
    internal val center: CssBackgroundPosition,
    override val repeating: Boolean,
) : CssGradient {
    constructor(stops: List<CssGradientStop>) : this(stops, 0f, DEFAULT_GRADIENT_CENTER, false)

    operator fun component1(): List<CssGradientStop> = stops

    fun copy(stops: List<CssGradientStop> = this.stops): CssConicGradient =
        CssConicGradient(stops.withMixOf(this.stops), angleDegrees, center, repeating)

    override fun equals(other: Any?): Boolean = this === other || other is CssConicGradient &&
        angleDegrees.compareTo(other.angleDegrees) == 0 && center == other.center &&
        repeating == other.repeating && stops.sameStops(other.stops)

    override fun hashCode(): Int {
        val hash = stops.gradientHash()
        if (angleDegrees == 0f && center == DEFAULT_GRADIENT_CENTER && !repeating) return hash
        return ((hash * 31 + angleDegrees.hashCode()) * 31 + center.hashCode()) * 31 + repeating.hashCode()
    }

    override fun toString(): String = "CssConicGradient(stops=$stops)"
}

/** `background-image` 的图片层；url 与渐变互斥，同一层最多一个。 */
data class CssBackgroundImage(val url: String? = null, val gradient: CssGradient? = null)

enum class CssBackgroundRepeatMode { Repeat, NoRepeat, Space, Round }

enum class CssBackgroundRepeat(val x: CssBackgroundRepeatMode, val y: CssBackgroundRepeatMode) {
    Repeat(CssBackgroundRepeatMode.Repeat, CssBackgroundRepeatMode.Repeat),
    RepeatX(CssBackgroundRepeatMode.Repeat, CssBackgroundRepeatMode.NoRepeat),
    RepeatY(CssBackgroundRepeatMode.NoRepeat, CssBackgroundRepeatMode.Repeat),
    NoRepeat(CssBackgroundRepeatMode.NoRepeat, CssBackgroundRepeatMode.NoRepeat),
    Round(CssBackgroundRepeatMode.Round, CssBackgroundRepeatMode.Round),
    Space(CssBackgroundRepeatMode.Space, CssBackgroundRepeatMode.Space),
    RoundSpace(CssBackgroundRepeatMode.Round, CssBackgroundRepeatMode.Space),
    SpaceRound(CssBackgroundRepeatMode.Space, CssBackgroundRepeatMode.Round),
    RoundRepeat(CssBackgroundRepeatMode.Round, CssBackgroundRepeatMode.Repeat),
    RepeatRound(CssBackgroundRepeatMode.Repeat, CssBackgroundRepeatMode.Round),
    RoundNoRepeat(CssBackgroundRepeatMode.Round, CssBackgroundRepeatMode.NoRepeat),
    NoRepeatRound(CssBackgroundRepeatMode.NoRepeat, CssBackgroundRepeatMode.Round),
    SpaceRepeat(CssBackgroundRepeatMode.Space, CssBackgroundRepeatMode.Repeat),
    RepeatSpace(CssBackgroundRepeatMode.Repeat, CssBackgroundRepeatMode.Space),
    SpaceNoRepeat(CssBackgroundRepeatMode.Space, CssBackgroundRepeatMode.NoRepeat),
    NoRepeatSpace(CssBackgroundRepeatMode.NoRepeat, CssBackgroundRepeatMode.Space),
}

sealed interface CssBackgroundSize {
    data object Auto : CssBackgroundSize
    data object Cover : CssBackgroundSize
    data object Contain : CssBackgroundSize
    data class Explicit(val width: CssLength?, val height: CssLength?) : CssBackgroundSize
}

enum class CssBackgroundOrigin { BorderBox, PaddingBox, ContentBox }

enum class CssBackgroundClip { BorderBox, PaddingBox, ContentBox, Text }

data class CssBleed(
    val left: Boolean = false,
    val right: Boolean = false,
    val top: Boolean = false,
    val bottom: Boolean = false,
) {
    val any: Boolean get() = left || right || top || bottom
}

data class CssBackgroundLayer(
    val url: String? = null,
    val gradient: CssGradient? = null,
    val repeat: CssBackgroundRepeat = CssBackgroundRepeat.Repeat,
    val size: CssBackgroundSize = CssBackgroundSize.Auto,
    val position: CssBackgroundPosition = CssBackgroundPosition(),
    val origin: CssBackgroundOrigin = CssBackgroundOrigin.PaddingBox,
    val clip: CssBackgroundClip = CssBackgroundClip.BorderBox,
)

/** 保留旧版 CssStyle 构造及复制签名，以不可变定位对象携带绘制区域和后续图层。 */
internal data class CssBackgroundArea(
    val origin: CssBackgroundOrigin = CssBackgroundOrigin.PaddingBox,
    val clip: CssBackgroundClip = CssBackgroundClip.BorderBox,
    val bleed: CssBleed? = null,
    val following: List<CssBackgroundLayer> = emptyList(),
    val borderRadiusClip: CssClipPath? = null,
    val zIndex: Int = 0,
    val clipOverflow: Boolean = false,
    val offsets: CssPositionOffsets? = null,
    val hangEnd: Boolean = false,
    val ellipsis: Boolean = false,
    val firstLine: ComputedCss? = null,
    val decoration: CssBoxDecoration? = null,
    val textShadows: List<CssBoxShadow> = emptyList(),
    val preferIntrinsicRatio: Boolean = false,
    val objectFit: CssObjectFit? = null,
    val objectPosition: CssObjectPosition? = null,
    val decorationThickness: Float? = null,
    val underlineOffset: CssLength? = null,
    val textFill: CssTextFill? = null,
)

internal fun CssGradient.withStops(stops: List<CssGradientStop>): CssGradient = when (this) {
    is CssLinearGradient -> copy(stops = stops)
    is CssRadialGradient -> copy(stops = stops)
    is CssConicGradient -> copy(stops = stops)
}

/** 颜色保留给装饰及无画刷的排版路径。行内渐变按实际文字范围定位。 */
internal data class CssGlyphFill(val color: UInt, val gradient: CssGradient?, val scope: CssGradientScope?) {
    inline fun mapColors(transform: (UInt) -> UInt): CssGlyphFill {
        if (gradient == null) return copy(color = transform(color))
        val stops = gradient.stops.map { it.copy(color = transform(it.color)) }
        return copy(color = stops.first().color, gradient = gradient.withStops(stops))
    }
}

/** 每个发起行内渐变的元素拥有独立范围。子元素可改写字色，仍占用祖先色带的宽度。 */
internal class CssGradientScope(val parent: CssGradientScope?, val clone: Boolean, val rtl: Boolean)

internal data class CssTextFill(
    val webkitColor: UInt?,
    val duokan: CssGlyphFill?,
    val clipped: CssGlyphFill?,
    val scope: CssGradientScope?,
    val textColor: UInt?,
) {
    fun inheritColor(color: UInt?): CssTextFill =
        if (clipped == null || webkitColor != null || textColor == color) this else copy(textColor = color)

    // 只在级联时合成一次。子元素换色时仍从原始字形背景开始，避免叠加父级的文字前景。
    val visible: CssGlyphFill? = when {
        webkitColor == null && duokan != null -> duokan
        clipped == null -> null
        else -> (webkitColor ?: textColor)?.let { foreground ->
            when (foreground shr 24) {
                0u -> clipped
                255u -> null
                else -> clipped.mapColors { foreground.overColor(it) }
            }
        }
    }
}

internal val CssStyle.glyphFill get() = backgroundPosition.area.textFill?.visible
internal val CssStyle.glyphColor get() = glyphFill?.color ?: backgroundPosition.area.textFill?.webkitColor ?: color

internal data class CssPositionOffsets(
    val top: CssLength?, val right: CssLength?, val bottom: CssLength?, val left: CssLength?,
)

internal val CssStyle.hangEnd get() = backgroundPosition.area.hangEnd
internal val CssStyle.ellipsis get() = backgroundPosition.area.ellipsis
internal val CssStyle.firstLine get() = backgroundPosition.area.firstLine
internal fun CssStyle.withFirstLine(value: ComputedCss): CssStyle = copy(
    backgroundPosition = CssBackgroundPosition(backgroundPosition.x, backgroundPosition.y,
        backgroundPosition.area.copy(firstLine = value)),
)

internal val CssStyle.positionOffsets get() = backgroundPosition.area.offsets

internal val CssStyle.textShadows get() = backgroundPosition.area.textShadows

internal val CssStyle.preferIntrinsicRatio get() = backgroundPosition.area.preferIntrinsicRatio

internal val CssStyle.objectFit get() = backgroundPosition.area.objectFit ?: CssObjectFit.Fill

internal val CssStyle.objectPosition get() = backgroundPosition.area.objectPosition ?: defaultObjectPosition

internal val defaultObjectPosition = CssObjectPosition()

internal val CssStyle.clipOverflow get() = backgroundPosition.area.clipOverflow
internal val CssStyle.zIndex get() = backgroundPosition.area.zIndex

internal val defaultBackgroundArea = CssBackgroundArea()
internal val DEFAULT_GRADIENT_CENTER =
    CssBackgroundPosition(CssLength(50f, CssLengthUnit.Percent), CssLength(50f, CssLengthUnit.Percent))

internal val defaultBleed = CssBleed()

/** 背景定位的百分比以定位区域减去图像尺寸后的余量为基准。 */
class CssBackgroundPosition internal constructor(
    val x: CssLength,
    val y: CssLength,
    internal val area: CssBackgroundArea,
) {
    constructor(x: CssLength = CssLength(0f), y: CssLength = CssLength(0f)) : this(x, y, defaultBackgroundArea)
    constructor() : this(CssLength(0f), CssLength(0f))

    operator fun component1(): CssLength = x
    operator fun component2(): CssLength = y
    fun copy(x: CssLength = this.x, y: CssLength = this.y): CssBackgroundPosition = CssBackgroundPosition(x, y, area)

    override fun equals(other: Any?): Boolean = other is CssBackgroundPosition &&
        x == other.x && y == other.y && area == other.area
    override fun hashCode(): Int = (31 * x.hashCode() + y.hashCode()) * 31 + area.hashCode()
    override fun toString(): String = "CssBackgroundPosition(x=$x, y=$y)"
}
