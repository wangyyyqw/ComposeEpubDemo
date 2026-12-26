package dev.composeepub.demo.css

sealed interface StyledNode

data class StyledElement(
    val tag: String,
    val attributes: Map<String, String>,
    val style: CssStyle,
    val children: List<StyledNode>,
    /** 从章节根节点起算的原始子节点下标，根节点路径为空，生成元素路径为 null。 */
    val sourcePath: List<Int>? = null,
    val source: StyledElementSource = StyledElementSource.Document,
    /** 正式构流前按真实 owner 及祖先分类；匿名拆段不能继承父段资格。 */
    internal val allowsProseLineFill: Boolean = false,
    /** 作者 ::first-letter 计算值；首字仍属于原文，不创建伪元素节点。 */
    internal val firstLetterStyle: CssStyle? = null,
) : StyledNode {
    /** 章节根在级联完成后保存不可点击的原始节点，分页和滚动共享这份集合。 */
    internal var excludedPointerPaths: Set<List<Int>> = emptySet()
}

internal val StyledElement.isRubyAnnotation: Boolean
    get() = tag == "rt" || tag == "rtc" || tag == "rp"

/** 标题用负 top 跨在相对定位的上边框上，底色遮住标题下方的边线。 */
internal fun StyledElement.hasRaisedCaption(): Boolean {
    if (style.position != CssPosition.Relative || style.border.top.effectiveWidth == 0f) return false
    return children.any { child ->
        child is StyledElement && child.style.position == CssPosition.Absolute &&
            child.style.display != CssDisplay.None && child.style.visibility == CssVisibility.Visible &&
            (child.style.backgroundColor?.shr(24) ?: 0u) != 0u && (child.style.positionOffsets?.top?.value ?: 0f) < 0f &&
            child.children.any { it is StyledText && it.text.isNotBlank() }
    }
}

data class StyledText(val text: String, val sourcePath: List<Int>? = null) : StyledNode

/** Before/After 生成子树没有原文位置；FirstLetter 仅标识原文首字的样式规则。 */
enum class StyledElementSource { Document, Before, After, FirstLetter }

data class CssStyle(
    val display: CssDisplay = CssDisplay.Inline,
    /** 元素及其整个子树的组不透明度；绘制时按组合成，不逐 primitive 相乘。 */
    val opacity: Float = 1f,
    /** 元素背景色的混合模式；按冻结样式级联继承。 */
    val mixBlendMode: CssMixBlendMode = CssMixBlendMode.Normal,
    val transforms: List<CssTransform> = emptyList(),
    val transformOriginX: CssLength = CssLength(50f, CssLengthUnit.Percent),
    val transformOriginY: CssLength = CssLength(50f, CssLengthUnit.Percent),
    /** 元素结果的 CSS filter 链；按声明顺序绘制，null/none 为空列表。 */
    val filters: List<CssFilter> = emptyList(),
    /** 元素背后区域的 CSS backdrop-filter 链；null/none 为空列表。 */
    val backdropFilters: List<CssFilter> = emptyList(),
    /** 元素绘制结果的基本形状裁剪；null 表示不裁剪。 */
    val clipPath: CssClipPath? = null,
    val color: UInt? = null,
    val backgroundColor: UInt? = null,
    val backgroundGradient: CssGradient? = null,
    val backgroundImageUrl: String? = null,
    val backgroundRepeat: CssBackgroundRepeat = CssBackgroundRepeat.Repeat,
    val backgroundSize: CssBackgroundSize = CssBackgroundSize.Auto,
    val backgroundPosition: CssBackgroundPosition = CssBackgroundPosition(),
    val fontSize: Float = DEFAULT_FONT_SIZE,
    val fontWeight: Int = 400,
    val italic: Boolean = false,
    val fontVariantCaps: CssFontVariantCaps = CssFontVariantCaps.Normal,
    val fontVariantLigatures: CssFontVariantLigatures = CssFontVariantLigatures.Normal,
    val fontKerning: CssFontKerning = CssFontKerning.Auto,
    val fontFeatureSettings: List<CssFontFeatureSetting> = emptyList(),
    /** 50%～200%；实际是否可变由所选字体决定。 */
    val fontStretch: Float = 100f,
    /** CSS 目标 x-height / em；null 对应 none。 */
    val fontSizeAdjust: Float? = null,
    val lineHeight: Float? = fontSize * DEFAULT_LINE_HEIGHT,
    val fontFamilies: List<String> = emptyList(),
    val letterSpacing: Float = 0f,
    val textIndent: Float = 0f,
    /** 首字下沉的正文行数；null 表示 normal/未声明。首版只消费单码点首字。 */
    val initialLetterLines: Int? = null,
    val textAlign: CssTextAlign = CssTextAlign.Start,
    /** 冻结排版在段落根应用整串显示转换，来源字符和行内跨度保持原文。 */
    val textTransform: CssTextTransform = CssTextTransform.None,
    /** CJK/Latin boundary spacing; fixed EPUB behavior defaults to authored spacing. */
    val textAutospace: CssTextAutospace = CssTextAutospace.None,
    val hyphens: CssHyphens = CssHyphens.Manual,
    internal val quotes: CssQuotes = CssQuotes.Auto,
    val direction: CssDirection = CssDirection.Ltr,
    val whiteSpace: CssWhiteSpace = CssWhiteSpace.Normal,
    val tabSize: Int = 8,
    val wordBreak: CssWordBreak = CssWordBreak.Normal,
    val overflowWrap: CssOverflowWrap = CssOverflowWrap.Normal,
    val lineBreak: CssLineBreak = CssLineBreak.Auto,
    /** 本元素本地的显式计算声明，仅用于冻结作者 run 资格，不从父元素继承。 */
    internal val hasLocalDeclarations: Boolean = false,
    /** 作者是否为本元素显式声明 font-size；独立于计算值是否与继承字号相同。 */
    internal val hasExplicitFontSize: Boolean = false,
    /** 冻结文字指纹的 display 初始值为 block，独立于 KMP 的默认行内构流角色。 */
    internal val textLayoutDisplay: CssDisplay = display,
    val margin: CssInsets = CssInsets(),
    val padding: CssInsets = CssInsets(),
    val width: CssLength? = null,
    val height: CssLength? = null,
    val breakBefore: Boolean = false,
    val breakAfter: Boolean = false,
    val writingMode: CssWritingMode = CssWritingMode.HorizontalTb,
    /** 包含块行内尺寸已知后，可用 resolve 解析百分比缩进。 */
    val textIndentLength: CssLength = CssLength(textIndent),
    val visibility: CssVisibility = CssVisibility.Visible,
    val float: CssFloat = CssFloat.None,
    val clear: CssClear = CssClear.None,
    val position: CssPosition = CssPosition.Static,
    val flexDirection: CssFlexDirection = CssFlexDirection.Row,
    val flexWrap: CssFlexWrap = CssFlexWrap.NoWrap,
    val justifyContent: CssJustifyContent = CssJustifyContent.FlexStart,
    val alignItems: CssAlignItems = CssAlignItems.Stretch,
    val alignContent: CssAlignContent = CssAlignContent.Stretch,
    val flexGrow: Float = 0f,
    val flexShrink: Float = 1f,
    /** 已解算的 flex-basis；null 表示 auto。 */
    val flexBasis: CssLength? = null,
    val flexBasisContent: Boolean = false,
    val rowGap: Float = 0f,
    val columnGap: Float = 0f,
    /** 多栏列数；null 表示 auto。 */
    val columnCount: Int? = null,
    /** 多栏声明列宽；null 表示 auto。 */
    val columnWidth: CssLength? = null,
    /** column-gap 为 normal；多栏按 1em 解算，flex 仍使用 [columnGap]。 */
    val columnGapNormal: Boolean = true,
    /** 列间分隔线；style 为 None 时不绘制。 */
    val columnRule: CssBorderSide = CssBorderSide(),
    /** 已求解的额外词间距，单位为 CSS px，可为负数。 */
    val wordSpacing: Float = 0f,
    val verticalAlign: CssVerticalAlign = CssVerticalAlign.Baseline,
    /** CSS 正值向上，百分比相对本元素的行高。 */
    val verticalAlignOffset: CssLength? = null,
    /** 此元素发起的装饰线。绘制时沿文本流传播祖先发起的装饰。 */
    val textDecorationLines: Set<CssTextDecorationLine> = emptySet(),
    val textDecorationStyle: CssTextDecorationStyle = CssTextDecorationStyle.Solid,
    /** ARGB，null 跟随发起装饰元素的文字色。 */
    val textDecorationColor: UInt? = null,
    val textOrientation: CssTextOrientation = CssTextOrientation.Mixed,
    val rubyPosition: CssRubyPosition = CssRubyPosition.Over,
    val rubyAlign: CssRubyAlign = CssRubyAlign.SpaceAround,
    val border: CssBorders = CssBorders(),
    /** 九宫格边图；未声明为 null。绘制时替代普通边框色。 */
    val borderImage: CssBorderImage? = null,
    val boxSizing: CssBoxSizing = CssBoxSizing.ContentBox,
    val minWidth: CssLength? = null,
    val maxWidth: CssLength? = null,
    val minHeight: CssLength? = null,
    val maxHeight: CssLength? = null,
    /** 组内放得下一整页时，分页器应尽量保持元素完整。 */
    val breakInsideAvoid: Boolean = false,
    /** 真正获胜的非 UA 文字色沿祖先链保留，供绘制主题判断；不参与几何。 */
    val hasExplicitTextColor: Boolean = false,
    /** 标准与前缀键分别级联；实际容器优先消费标准键，null 表示未声明。 */
    val boxDecorationBreak: CssBoxDecorationBreak? = null,
    val webkitBoxDecorationBreak: CssBoxDecorationBreak? = null,
    val textCombineUpright: CssTextCombineUpright = CssTextCombineUpright.None,
    val textEmphasisStyle: CssTextEmphasisStyle = CssTextEmphasisStyle.None,
    val textEmphasisString: String? = null,
    /** ARGB，null 跟随当前元素的文字色。 */
    val textEmphasisColor: UInt? = null,
    val textEmphasisPosition: CssTextEmphasisPosition = CssTextEmphasisPosition.Over,
    val borderCollapse: CssBorderCollapse = CssBorderCollapse.Separate,
    val borderSpacing: CssBorderSpacing = CssBorderSpacing(),
    val tableLayout: CssTableLayout = CssTableLayout.Auto,
    val captionSide: CssCaptionSide = CssCaptionSide.Top,
    val emptyCells: CssEmptyCells = CssEmptyCells.Show,
    val listStyleType: CssListStyleType = CssListStyleType.Disc,
    val listStyleString: String? = null,
    val listStylePosition: CssListStylePosition = CssListStylePosition.Outside,
    val listStyleImage: String? = null,
    /** 作者首选宽高比；未声明或重置时为 null，不默认继承。 */
    val aspectRatio: Float? = null,
    /** 本块可整块容纳时，与后继块首行一起避开页底。 */
    val breakAfterAvoid: Boolean = false,
    val textJustify: CssTextJustify = CssTextJustify.Auto,
    /** null 表示未声明；冻结显式 auto 解析为 Start。 */
    val textAlignLast: CssTextAlign? = null,
    /** 本元素的非 UA 显式赢家；inherit/unset 不算局部显式值。 */
    val hasExplicitTextJustify: Boolean = false,
    /** 祖先或本元素禁止自动补距的声明。统一正字距仍按实际行内字号和字距逐段判断。 */
    val hasAuthoredProseSpacing: Boolean = false,
    val textSpacingTrim: CssTextSpacingTrim = CssTextSpacingTrim.TrimAdjacent,
    /** 祖先或本元素存在作者或行内赢家，包含显式继承与计算期无效值。 */
    internal val hasDeclaredTextAlign: Boolean = false,
    internal val hasDeclaredTextSpacingTrim: Boolean = false,
    /** 正文默认值投影后，本元素仍需重新读取父级的最终计算值。 */
    internal val inheritsTextAlign: Boolean = false,
    internal val inheritsTextSpacingTrim: Boolean = false,
    internal val allowProseJustify: Boolean = true,
    /** 阅读覆盖前的紧凑排版判定；未覆盖时仍可从作者样式计算。 */
    internal val authoredProseCompact: Boolean? = null,
    /** 短结构块在阅读覆盖前分类，避免覆盖后的字号和行高改变正文资格。 */
    internal val authoredProseStructured: Boolean? = null,
    /** 作者阶段的正文阅读排版资格；正式构流再并入浮动、保留容器和提升块上下文。 */
    internal val readerTypographyApplied: Boolean? = null,
    /** 保留相对字号和无单位行高的计算来源。绘制及断行仍使用上面的单精度像素。 */
    internal val relativeFontSizePx: Double? = null,
    internal val unitlessLineHeight: Double? = null,
    /** 作者相对上下边距在阅读字号覆盖前后的双精度投影。 */
    internal val scaledVerticalMargins: Pair<Double?, Double?>? = null,
    /** 仅本地 CSS 指定的方向。HTML dir 提示仍参与正式排版的 direction 计算。 */
    internal val declaredDirection: CssDirection? = null,
) {
    /** 行内弹性容器对外作为原子盒，内部保留弹性对齐。 */
    internal val isInlineFlex get() = display == CssDisplay.InlineBlock && textLayoutDisplay == CssDisplay.Flex
    /** 只有启用阅读预设的元素才会记录覆盖前的结构分类。 */
    internal val usesReaderStyle get() = authoredProseStructured != null
    internal val components get() = backgroundPosition.components
    val borderRadiusClip: CssClipPath? get() = components.background.borderRadiusClip
    val hasBorderRadius: Boolean get() = borderRadiusClip != null
    /** 未声明可借用静态祖先的出血，显式 none 或 auto 则截止投影。 */
    internal val hasDeclaredBleed: Boolean get() = components.background.bleed != null
    val bleed: CssBleed get() = components.background.bleed ?: defaultBleed
    val backgroundOrigin: CssBackgroundOrigin get() = components.background.origin
    val backgroundClip: CssBackgroundClip get() = components.background.clip
    internal val backgroundAttachment get() = components.background.attachment

    /** 首层兼容单图字段，后续层保留原声明顺序；更新样式时不会读到旧的首图。 */
    val backgroundLayers: List<CssBackgroundLayer> get() {
        val following = components.background.following
        if (backgroundImageUrl == null && backgroundGradient == null && following.isEmpty()) return emptyList()
        val first = CssBackgroundLayer(
            backgroundImageUrl, backgroundGradient, backgroundRepeat, backgroundSize,
            CssBackgroundPosition(backgroundPosition.x, backgroundPosition.y).withAttachment(backgroundAttachment),
            backgroundOrigin, backgroundClip,
        )
        return if (following.isEmpty()) listOf(first) else listOf(first) + following
    }

    /** 基线偏移以 CSS px 表示，正值向下。lineHeight 传入本元素的实际行高。 */
    fun verticalAlignShift(parentFontSize: Float, lineHeight: Float): Float =
        verticalAlignOffset?.let { -it.resolve(lineHeight) } ?: when (verticalAlign) {
            CssVerticalAlign.Subscript -> parentFontSize / 5f + 1f
            CssVerticalAlign.Superscript -> superscriptShift(parentFontSize)
            else -> 0f
        }
}

internal fun superscriptShift(parentFontSize: Float): Float = -(parentFontSize / 3f + 1f)

enum class CssDisplay {
    Inline, Block, None, InlineBlock, ListItem, Table, Flex,
    TableRowGroup, TableHeaderGroup, TableFooterGroup, TableRow, TableCell, TableCaption,
}

enum class CssTextAlign { Start, End, Left, Right, Center, Justify }

enum class CssTextJustify { Auto, InterWord, InterCharacter, Distribute, JustifyAll }

enum class CssPosition { Static, Relative, Absolute, Fixed, Sticky }

internal enum class CssObjectFit { Fill, Contain, Cover, None, ScaleDown }

/** `object-position` 的百分比相对内容盒与对象尺寸之差，px 保持固定偏移。 */
internal data class CssObjectPosition(
    val x: CssLength = CssLength(50f, CssLengthUnit.Percent),
    val y: CssLength = CssLength(50f, CssLengthUnit.Percent),
)

enum class CssDirection { Ltr, Rtl }

enum class CssWhiteSpace { Normal, Pre, PreWrap, PreLine, NoWrap }

enum class CssWritingMode { HorizontalTb, VerticalRl, VerticalLr }

/** Hidden 隐藏本元素的绘制，后代仍可显式设为 Visible。 */
enum class CssVisibility { Visible, Hidden, Collapse }

enum class CssVerticalAlign { Baseline, Subscript, Superscript, Middle, Top, Bottom }

enum class CssTextDecorationLine { Underline, LineThrough, Overline }

enum class CssTextDecorationStyle { Solid, Double, Dotted, Dashed, Wavy }

enum class CssTextOrientation { Mixed, Upright, Sideways }

/** 固定引擎的 All 与 Digits 均只合并连续 2–4 位半角数字；这里保留作者声明。 */
enum class CssTextCombineUpright { None, All, Digits }

enum class CssTextEmphasisStyle {
    None, Dot, OpenDot, Circle, OpenCircle, DoubleCircle, OpenDoubleCircle,
    Triangle, OpenTriangle, Sesame, OpenSesame, Custom,
}

/** 横排取 isUnder，竖排取 isVerticalLeft；Over 对应默认的 over right。 */
enum class CssTextEmphasisPosition {
    Over, Under, OverLeft, UnderLeft;

    val isOver: Boolean get() = this == Over || this == OverLeft
    val isUnder: Boolean get() = this == Under || this == UnderLeft
    val isVerticalLeft: Boolean get() = this == OverLeft || this == UnderLeft
}

enum class CssRubyPosition { Over, Under }

enum class CssRubyAlign { Start, Center, SpaceBetween, SpaceAround }

/** Other 保留非 slice/clone 的获胜声明，避免误用前缀值。 */
enum class CssBoxDecorationBreak { Slice, Clone, Other }

enum class CssBorderCollapse { Separate, Collapse }

enum class CssTableLayout { Auto, Fixed }

enum class CssCaptionSide { Top, Bottom }

enum class CssEmptyCells { Show, Hide }

enum class CssListStyleType { Disc, Circle, Square, Decimal, LowerRoman, UpperRoman, LowerAlpha, UpperAlpha, None, Custom }

enum class CssListStylePosition { Outside, Inside }

/** 计算后的水平／垂直边框间距；百分比不是合法 border-spacing。 */
data class CssBorderSpacing(
    val horizontal: CssLength = CssLength(0f),
    val vertical: CssLength = CssLength(0f),
)

enum class CssLengthUnit { Px, Percent }

data class CssLength(
    val value: Float,
    val unit: CssLengthUnit,
    val calculation: CssCalculation?,
) {
    constructor(value: Float, unit: CssLengthUnit = CssLengthUnit.Px) : this(value, unit, null)

    fun resolve(reference: Float): Float = resolveOrNull(reference) ?: 0f

    fun resolveOrNull(reference: Float): Float? = if (calculation != null) calculation.resolve(reference) else when (unit) {
        CssLengthUnit.Px -> value
        CssLengthUnit.Percent -> value / 100f * reference
    }
}

data class CssInsets(
    val top: CssLength = CssLength(0f),
    val right: CssLength = CssLength(0f),
    val bottom: CssLength = CssLength(0f),
    val left: CssLength = CssLength(0f),
)

internal const val DEFAULT_FONT_SIZE = 18f
internal const val DEFAULT_LINE_HEIGHT = 1.6f
