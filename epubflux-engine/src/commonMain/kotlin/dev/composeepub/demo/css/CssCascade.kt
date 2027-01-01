package dev.composeepub.demo.css

import dev.composeepub.demo.css.CssProperty.*

private data class CssCandidate<T : CssParsedDeclaration>(
    val declaration: T,
    val origin: CssOrigin,
    val specificity: CssSpecificity,
    val order: Int,
    val local: Boolean = false,
) : Comparable<CssCandidate<*>> {
    private val priority: Int = when {
        !declaration.important -> origin.ordinal
        origin == CssOrigin.UserAgent -> 6
        origin == CssOrigin.Inline -> 5
        else -> 4
    }

    override fun compareTo(other: CssCandidate<*>): Int = when {
        priority != other.priority -> priority.compareTo(other.priority)
        specificity != other.specificity -> specificity.compareTo(other.specificity)
        else -> order.compareTo(other.order)
    }
}

internal interface CssReaderWinners {
    fun unscaledWinner(property: CssProperty, logical: CssProperty? = null): CssDeclaration?
    fun hasAuthorWinner(property: CssProperty, logical: CssProperty): Boolean
    fun hasScopedWinner(property: CssProperty): Boolean
    fun hasLocalWinner(property: CssProperty, logical: CssProperty = property): Boolean
}

private val titleClass = Regex("""(?:cover|(?:chapter-|preface-|sub)?title[0-9]*)""", RegexOption.IGNORE_CASE)

internal class CssCascade(
    private val tag: String? = null,
    private val trace: Boolean = false,
    val role: CssBoxRole = CssBoxRole.Text,
) : CssReaderWinners {
    private var winners: Array<CssCandidate<CssDeclaration>?>? = null
    // 每个元素通常只命中少量默认声明，单独保留这些属性供 revert 回退。
    private var uaWinners: MutableMap<CssProperty, CssCandidate<CssDeclaration>>? = null
    private var customWinners: MutableMap<String, CssCandidate<CssCustomDeclaration>>? = null
    private var rawDeclarations: MutableMap<Int, CssDeclaration>? = null
    private var deferred: MutableList<CssProperty>? = null
    private var order = 0
    private var alignmentFallback: CssCandidate<CssAlignmentTypo>? = null
    private var conflictingAlignment = false

    // 同一字体类可能用于标题和正文，不能仅凭匹配规则复用纠错后的段落样式。
    val alignmentDependsOnClass: Boolean get() = tag == "p" && alignmentFallback != null

    fun recoverAlignment(classes: Set<String>) {
        val candidate = alignmentFallback ?: return
        if (conflictingAlignment || winner(TextAlign) != null) return
        if (tag !in setOf("h1", "h2", "h3", "h4", "h5", "h6") &&
            !(tag == "p" && classes.any(titleClass::matches))) return
        val typo = candidate.declaration
        add(listOf(CssDeclaration(TextAlign, typo.value, typo.important)), candidate.origin, candidate.specificity)
    }

    fun add(
        declarations: List<CssParsedDeclaration>, origin: CssOrigin,
        specificity: CssSpecificity = CssSpecificity(),
        local: Boolean = origin == CssOrigin.Inline,
    ) {
        for (declaration in declarations) {
            val sequence = order++
            when (declaration) {
                is CssAlignmentTypo -> if (origin != CssOrigin.UserAgent) {
                    val previous = alignmentFallback
                    if (previous != null && previous.declaration.value != declaration.value) conflictingAlignment = true
                    alignmentFallback = CssCandidate(declaration, origin, specificity, sequence)
                }
                is CssCustomDeclaration -> {
                    val candidate = CssCandidate(declaration, origin, specificity, sequence)
                    val custom = customWinners ?: mutableMapOf<String, CssCandidate<CssCustomDeclaration>>()
                        .also { customWinners = it }
                    custom[declaration.name] = checkNotNull(best(custom[declaration.name], candidate))
                }
                is CssDeclaration -> {
                    if (declaration.value is CssPendingValue || declaration.value is CssElementValue) {
                        val properties = deferred ?: ArrayList<CssProperty>(1).also { deferred = it }
                        if (declaration.property !in properties) properties.add(declaration.property)
                    }
                    val candidate = CssCandidate(declaration, origin, specificity, sequence, local)
                    val key = declaration.property.ordinal
                    val slots = winners ?: arrayOfNulls<CssCandidate<CssDeclaration>>(CssProperty.entries.size)
                        .also { winners = it }
                    slots[key] = best(slots[key], candidate)
                    if (origin == CssOrigin.UserAgent) {
                        val property = declaration.property
                        val ua = uaWinners ?: HashMap<CssProperty, CssCandidate<CssDeclaration>>().also { uaWinners = it }
                        ua[property] = checkNotNull(best(ua[property], candidate))
                    }
                }
            }
        }
    }

    fun resolveVariables(parent: Map<String, String>, checkCancellation: () -> Unit): Map<String, String> {
        // 父级的变量已经计算完毕。没有本地定义时，后代只需展开自身声明中的引用。
        val local = customWinners
        if (local == null) {
            resolveVariableValues(parent, checkCancellation)
            return parent
        }
        val resolved = buildMap {
            putAll(parent)
            val pending = applyCustomProperties(local, this, checkCancellation)
            if (pending != null) resolveCustomProperties(this, pending, checkCancellation)
        }
        resolveVariableValues(resolved, checkCancellation)
        return resolved
    }

    private fun applyCustomProperties(
        local: Map<String, CssCandidate<CssCustomDeclaration>>, values: MutableMap<String, String>, checkCancellation: () -> Unit,
    ): MutableMap<String, Int>? {
        var pending: MutableMap<String, Int>? = null
        for ((name, candidate) in local) {
            checkCancellation()
            val value = candidate.declaration.value.cssTrim()
            when (value.lowercase()) {
                "initial" -> values.remove(name)
                "inherit", "unset" -> Unit
                else -> when {
                    "var(" !in value -> values[name] = value
                    local.size == 1 -> values.resolveSingleProperty(name, value, checkCancellation)
                    else -> {
                        values[name] = value
                        val depths = pending ?: mutableMapOf<String, Int>().also { pending = it }
                        depths[name] = 0
                    }
                }
            }
        }
        return pending
    }

    private fun resolveVariableValues(variables: Map<String, String>, checkCancellation: () -> Unit) {
        resolveDeferred<CssPendingValue>(checkCancellation) { it.resolveVariables(variables, checkCancellation) }
    }

    fun resolveElementValues(font: Float, rootFont: Float, dark: Boolean, checkCancellation: () -> Unit) {
        checkCancellation()
        resolveDeferred<CssElementValue>(checkCancellation) { declaration ->
            val scheme = declaration.value as? CssSchemeValue
            val selected = if (scheme == null) declaration else declaration.copy(value = if (dark) scheme.dark else scheme.light)
            selected.resolveLengthContext(font, rootFont, checkCancellation)
        }
    }

    /** 变量展开后仍可能需要按元素配色或字号求值，两次处理共用属性列表。 */
    private inline fun <reified T> resolveDeferred(checkCancellation: () -> Unit, resolve: (CssDeclaration) -> CssDeclaration) {
        val slots = winners ?: return
        val defaults = uaWinners
        for (property in deferred ?: return) {
            checkCancellation()
            val key = property.ordinal
            val winner = slots[key] ?: continue
            val ua = defaults?.get(property)
            if (winner.declaration.value is T) {
                val resolved = winner.copy(declaration = resolve(winner.declaration))
                slots[key] = resolved
                rememberOriginal(winner)
                if (ua === winner) defaults?.set(property, resolved)
            }
            if (ua != null && ua !== winner && ua.declaration.value is T) {
                defaults?.set(property, ua.copy(declaration = resolve(ua.declaration)))
                rememberOriginal(ua)
            }
        }
    }

    private fun rememberOriginal(candidate: CssCandidate<CssDeclaration>) {
        if (!trace) return
        val declarations = rawDeclarations ?: mutableMapOf<Int, CssDeclaration>().also { rawDeclarations = it }
        declarations.getOrPut(candidate.order) { candidate.declaration }
    }

    /** 作者赢家经变量和元素上下文处理后的值，保留阅读策略介入前的单位和值。 */
    override fun unscaledWinner(property: CssProperty, logical: CssProperty?): CssDeclaration? =
        winningCandidate(property, logical)?.declaration

    /** 正文级联完整求值后转交赢家表。阅读后处理只能查询，没有可写的共享入口。 */
    fun takeReaderWinners(): CssReaderWinners = SavedReaderWinners(winners, uaWinners).also {
        winners = null
        uaWinners = null
    }

    fun winner(property: CssProperty, logical: CssProperty? = null) = unscaledWinner(property, logical)

    fun traceWinner(property: CssProperty, logical: CssProperty?): CssWinningDeclaration? {
        val candidate = winningCandidate(property, logical) ?: return null
        val original = rawDeclarations?.get(candidate.order) ?: candidate.declaration
        return CssWinningDeclaration(original, candidate.declaration, candidate.origin, candidate.specificity, candidate.order)
    }

    fun preserveOpeningMargin(logical: CssProperty): Boolean =
        tag in HEADING_TAGS && hasAuthorWinner(MarginTop, logical) || tag == "p" && hasLocalWinner(MarginTop, logical)

    fun hasLocalDeclarations(): Boolean = winners != null || customWinners != null

    override fun hasAuthorWinner(property: CssProperty, logical: CssProperty): Boolean =
        winningCandidate(property, logical).isAuthor()

    override fun hasLocalWinner(property: CssProperty, logical: CssProperty): Boolean =
        winningCandidate(property, logical)?.local == true

    override fun hasScopedWinner(property: CssProperty): Boolean = winningCandidate(property, null).isScoped()

    fun hasExplicitColorWinner(): Boolean {
        val winner = winningCandidate(Color, null) ?: return false
        // 上标链接的默认蓝色也要传给绘制层，否则会被正文主题色替换。
        return (winner.origin != CssOrigin.UserAgent || tag == "a") && !winner.declaration.inherits(Color)
    }

    fun hasExplicitAuthorWinner(property: CssProperty, hasParent: Boolean = true): Boolean {
        val winner = winningCandidate(property, null) ?: return false
        return winner.origin != CssOrigin.UserAgent && (!hasParent || !winner.declaration.inherits(property))
    }

    fun hasDeclaredTextWinner(property: CssProperty): Boolean =
        winningCandidate(property, null)?.origin?.let { it == CssOrigin.Author || it == CssOrigin.Inline } ?: false

    private fun winningCandidate(property: CssProperty, logical: CssProperty?): CssCandidate<CssDeclaration>? =
        winningCandidate(winners, uaWinners, property, logical)

    private class SavedReaderWinners(
        private val slots: Array<CssCandidate<CssDeclaration>?>?,
        private val defaults: Map<CssProperty, CssCandidate<CssDeclaration>>?,
    ) : CssReaderWinners {
        override fun unscaledWinner(property: CssProperty, logical: CssProperty?): CssDeclaration? =
            winningCandidate(slots, defaults, property, logical)?.declaration

        override fun hasLocalWinner(property: CssProperty, logical: CssProperty): Boolean =
            winningCandidate(slots, defaults, property, logical)?.local == true

        override fun hasScopedWinner(property: CssProperty): Boolean =
            winningCandidate(slots, defaults, property, null).isScoped()

        override fun hasAuthorWinner(property: CssProperty, logical: CssProperty): Boolean =
            winningCandidate(slots, defaults, property, logical).isAuthor()
    }

    private companion object {
        fun winningCandidate(
            slots: Array<CssCandidate<CssDeclaration>?>?, defaults: Map<CssProperty, CssCandidate<CssDeclaration>>?,
            property: CssProperty, logical: CssProperty?,
        ): CssCandidate<CssDeclaration>? {
            slots ?: return null
            val authored = best(slots[property.ordinal], logical?.let { slots[it.ordinal] })
            if (authored?.declaration?.value != CssKeyword.Revert) return authored
            defaults ?: return null
            val ua = best(defaults[property], logical?.let { defaults[it] })
            return ua?.takeUnless { it.declaration.value == CssKeyword.Revert }
        }

        fun CssCandidate<CssDeclaration>?.isScoped(): Boolean = this != null &&
            (origin == CssOrigin.Inline || origin == CssOrigin.Author && (specificity.ids > 0 || specificity.classes > 0))

        fun CssCandidate<CssDeclaration>?.isAuthor(): Boolean =
            this != null && (origin == CssOrigin.Inline || origin == CssOrigin.Author)

        fun <T : CssParsedDeclaration> best(first: CssCandidate<T>?, second: CssCandidate<T>?): CssCandidate<T>? = when {
            first == null -> second
            second == null || first > second -> first
            else -> second
        }
    }
}

/** 无单位行高按子元素字号重新解算，长度和百分比继承已求出的固定像素。 */
internal data class CssLineHeight(val value: Double, val proportional: Boolean) {
    constructor(value: Float, proportional: Boolean) :
        this(if (proportional) value.toString().toDouble() else value.toDouble(), proportional)

    val multiplier: Double? get() = value.takeIf { proportional }

    // 保留正式排版的 Float 乘法顺序，避免影响断行和基线。
    fun resolve(fontSize: Float): Float = if (proportional) value.toFloat() * fontSize else value.toFloat()
}

/** 阅读字号与书内基准不同时，保留作者字号的初值、根值和继承值。 */
internal data class CssAuthorFont(val base: Float, val root: Float = base, val size: Float = base)

internal data class ComputedCss(
    val style: CssStyle,
    val lineHeight: CssLineHeight?,
    val content: List<CssContentPart>? = null,
    val customProperties: Map<String, String> = emptyMap(),
    val counterReset: String? = null,
    val counterIncrement: String? = null,
    /** 仅保存本元素赢家的原始值，隐式类型继承不复制；显式 inherit 只读取直接父值。 */
    val fontFeatureSettingsRaw: String? = null,
    /** 背景长属性的计算列表可能比本元素图层多，供子元素显式继承时按自身层数循环。 */
    val backgroundLists: Map<CssProperty, List<*>> = emptyMap(),
    val pointerEvents: Boolean = true,
    val modernColor: CssModernColor? = null,
    val backgroundUsesCurrentColor: Boolean = false,
    val prefersDark: Boolean = false,
    val documentDark: Boolean = false,
    val dark: Boolean = documentDark,
    val authorFont: CssAuthorFont? = null,
    val inTable: Boolean = false,
)

internal class CssStyleComputer(
    private val cascade: CssCascade,
    private val parent: ComputedCss,
    chapterRootFont: Float?,
    private val baseFontSize: Float,
    checkCancellation: () -> Unit = {},
) {
    private val customProperties = cascade.resolveVariables(parent.customProperties, checkCancellation)
    private val inherited = parent.style
    private var backgroundLists: MutableMap<CssProperty, List<*>>? = null
    // 同一条字号声明分别沿父级的文字和容器字号继承，固定值在两条链上相同。
    private val authorFont = parent.authorFont?.let { font ->
        val size = resolveFontSize(font.base, font.size, font.root)
        val root = if (chapterRootFont == null) size else font.root
        if (size == font.size && root == font.root) font else CssAuthorFont(font.base, root, size)
    }
    // 表格及后代沿用同一条作者字号链，表题、单元格和伪元素的 em、rem 与文字共用基准。
    private val inTable = parent.inTable || cascade.winner(Display)?.value == CssDisplay.Table
    private val fontSize = authorFont?.size?.takeIf { inTable || usesNarrowCellFont() }
        ?: resolveFontSize(baseFontSize, inherited.fontSize, chapterRootFont ?: baseFontSize)
    private val rootFont = if (inTable && authorFont != null) authorFont.root else chapterRootFont ?: fontSize

    private fun usesNarrowCellFont(): Boolean {
        if (cascade.winner(Display)?.value != CssDisplay.TableCell) return false
        val width = cascade.winner(Width)?.value as? CssMeasure ?: return false
        if (width.unit != CssUnit.Em || width.value <= 0f || width.value > 1f) return false
        val size = cascade.winner(FontSize)?.value as? CssMeasure ?: return false
        return size.unit == CssUnit.Em || size.unit == CssUnit.Percent
    }

    private fun CssMeasure.elementLength(): CssLength = length(fontSize, rootFont)
    private val direction = computed(Direction, inherited.direction, CssDirection.Ltr)
    private val writingMode = computed(WritingMode, inherited.writingMode, CssWritingMode.HorizontalTb)
    private val textOrientation = computed(TextOrientation, inherited.textOrientation, CssTextOrientation.Mixed)
    private val axes = CssAxes(direction, writingMode)
    private val aspect = cascade.winner(AspectRatio)?.let { declaration ->
        if (declaration.inherits(AspectRatio)) inherited.aspectRatio?.let { CssAspectRatio(it, inherited.preferIntrinsicRatio) }
        else declaration.value as? CssAspectRatio
    }

    // 媒体偏好固定于本次排版。元素可以继承父级方案，也可以重新选择跟随偏好。
    private val dark = when (val scheme = cascade.winner(ColorScheme)) {
        null -> parent.dark
        else -> when (scheme.value) {
            CssColorScheme.Both -> parent.prefersDark
            CssColorScheme.Dark -> true
            CssColorScheme.Light -> false
            else -> if (scheme.inherits(ColorScheme)) parent.dark else parent.documentDark
        }
    }

    private val inlineFlex = cascade.winner(Display)?.value === CssInlineFlex
    private val positionType = computed(Position, inherited.position, CssPosition.Static)
    private val display = if (inlineFlex) CssDisplay.InlineBlock else computed(Display, inherited.display, CssDisplay.Inline)
    private val boxBasis = authorFont?.takeIf { usesAuthorBox() }
    private val boxFont = boxBasis?.size ?: fontSize
    private val boxRoot = boxBasis?.root ?: rootFont

    init { cascade.resolveElementValues(boxFont, boxRoot, dark, checkCancellation) }

    private val colorDeclaration = cascade.winner(Color)
    private val inheritsColor = colorDeclaration.inherits(Color) || colorDeclaration?.value == CssKeyword.CurrentColor
    private val modernColor = if (inheritsColor) parent.modernColor else colorDeclaration?.value as? CssModernColor
    // 多看填色占用 color 的级联位置，其中的 currentColor 按 color 属性自身的规则取继承色。
    private val fillGradient = (colorDeclaration?.value as? CssGradient)?.resolveCurrentColor(inherited.color, parent.modernColor)
    private val backgroundInk = cascade.winner(BackgroundColor)?.value
    private val backgroundUsesCurrentColor = backgroundInk == CssKeyword.CurrentColor ||
        backgroundInk == CssKeyword.Inherit && parent.backgroundUsesCurrentColor
    private val decorationBreak = boxDecorationBreak(BoxDecorationBreak, inherited.boxDecorationBreak)
    private val webkitDecorationBreak = boxDecorationBreak(WebkitBoxDecorationBreak, inherited.webkitBoxDecorationBreak)

    fun compute(hasParent: Boolean = true): ComputedCss {
        val color = color()
        val lineHeight = lineHeight()
        val indent = length(TextIndent, parentLength = { inherited.textIndentLength }) ?: CssLength(0f)
        val (emphasisStyle, emphasisString) = textEmphasis()
        val borderSpacing = computedBorderSpacing()
        val breakAfter = computed(BreakAfter, when {
            inherited.breakAfter -> CssBreakAfter.Force
            inherited.breakAfterAvoid -> CssBreakAfter.Avoid
            else -> CssBreakAfter.Auto
        }, CssBreakAfter.Auto)
        val columnGapSpec = columnGap()
        val origin = transformOrigin()
        val fontFeatureSettings = fontFeatureSettings()
        val backgroundColor = backgroundColor(color)
        val background = computeBackground(color)
        val components = computeComponents(background, color, backgroundColor, display)
        val clipped = background.clipsGlyphs
        val letterSpacing = spacing(LetterSpacing, inherited.letterSpacing, fontSize)
        val style = CssStyle(
            display = display,
            opacity = (computed(Opacity, inherited.opacity, 1f) as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 1f,
            mixBlendMode = mixBlendMode(),
            transforms = transformList(),
            transformOriginX = origin.first,
            transformOriginY = origin.second,
            filters = filterList(cascade.winner(Filter), inherited.filters, color),
            backdropFilters = filterList(
                cascade.winner(BackdropFilter) ?: cascade.winner(WebkitBackdropFilter), inherited.backdropFilters, color,
            ),
            clipPath = clipPath(),
            color = color,
            hasExplicitTextColor = inherited.hasExplicitTextColor || cascade.hasExplicitColorWinner() ||
                components.text.fill?.webkitColor != null,
            backgroundColor = if (clipped) null else backgroundColor,
            backgroundGradient = if (clipped) null else background.gradient,
            backgroundImageUrl = background.url,
            borderImage = borderImage(),
            backgroundRepeat = background.repeat,
            backgroundSize = background.size,
            backgroundPosition = background.position.withComponents(components),
            fontSize = fontSize,
            fontWeight = fontWeight(),
            italic = computed(FontStyle, inherited.italic, false),
            fontVariantCaps = fontVariantCaps(),
            fontVariantLigatures = fontVariantLigatures(),
            fontKerning = fontKerning(),
            fontFeatureSettings = fontFeatureSettings?.settings ?: inherited.fontFeatureSettings,
            fontStretch = fontStretch(),
            fontSizeAdjust = fontSizeAdjust(),
            lineHeight = lineHeight?.resolve(fontSize),
            unitlessLineHeight = lineHeight?.multiplier,
            fontFamilies = computed(FontFamily, inherited.fontFamilies, emptyList()),
            letterSpacing = letterSpacing,
            textIndent = indent.takeIf { it.unit == CssLengthUnit.Px }?.value ?: 0f,
            initialLetterLines = initialLetter(),
            textAlign = computed(TextAlign, inherited.textAlign, CssTextAlign.Start),
            textTransform = textTransform(),
            textAutospace = when (val value = cascade.winner(TextAutospace)?.value) {
                CssKeyword.Initial -> CssTextAutospace.None
                is CssTextAutospaceValue -> value.mode ?: inherited.textAutospace
                else -> inherited.textAutospace
            },
            textSpacingTrim = textSpacingTrim(),
            hyphens = when (val value = cascade.winner(Hyphens)?.value) {
                CssKeyword.Initial -> CssHyphens.Manual
                is CssHyphensValue -> value.mode ?: inherited.hyphens
                else -> inherited.hyphens
            },
            quotes = when (val value = cascade.winner(Quotes)?.value) {
                CssKeyword.Initial -> CssQuotes.Auto
                is CssQuotesValue -> value.quotes ?: inherited.quotes
                else -> if (cascade.winner(Quotes).inherits(Quotes)) inherited.quotes else CssQuotes.Auto
            },
            textJustify = textJustify(),
            textAlignLast = textAlignLast(hasParent),
            hasExplicitTextJustify = cascade.hasExplicitAuthorWinner(TextJustify, hasParent),
            hasAuthoredProseSpacing = inherited.hasAuthoredProseSpacing ||
                (letterSpacing <= 0f && cascade.hasExplicitAuthorWinner(LetterSpacing, hasParent)) ||
                cascade.hasExplicitAuthorWinner(WordSpacing, hasParent) ||
                cascade.hasExplicitAuthorWinner(TextJustify, hasParent),
            hasDeclaredTextAlign = inherited.hasDeclaredTextAlign || cascade.hasDeclaredTextWinner(TextAlign),
            hasDeclaredTextSpacingTrim = inherited.hasDeclaredTextSpacingTrim ||
                cascade.hasDeclaredTextWinner(TextSpacingTrim),
            inheritsTextAlign = cascade.winner(TextAlign).inherits(TextAlign),
            inheritsTextSpacingTrim = cascade.winner(TextSpacingTrim).let { declaration ->
                declaration.inherits(TextSpacingTrim) ||
                    (declaration?.value as? CssTextSpacingTrimValue)?.let { it.mode == null } == true
            },
            direction = direction,
            declaredDirection = direction.takeIf {
                cascade.hasDeclaredTextWinner(Direction) && !cascade.winner(Direction).inherits(Direction)
            },
            whiteSpace = computed(WhiteSpace, inherited.whiteSpace, CssWhiteSpace.Normal),
            tabSize = when (val value = cascade.winner(TabSize)?.value) {
                CssKeyword.Initial -> 8
                is CssTabSizeValue -> value.size ?: inherited.tabSize
                else -> inherited.tabSize
            },
            wordBreak = when (val value = cascade.winner(WordBreak)?.value) {
                CssKeyword.Initial -> CssWordBreak.Normal
                is CssWordBreakValue -> value.mode ?: inherited.wordBreak
                else -> inherited.wordBreak
            },
            overflowWrap = when (val value = (cascade.winner(OverflowWrap) ?: cascade.winner(WordWrap))?.value) {
                CssKeyword.Initial -> CssOverflowWrap.Normal
                is CssOverflowWrapValue -> value.mode ?: inherited.overflowWrap
                else -> inherited.overflowWrap
            },
            lineBreak = when (val value = cascade.winner(LineBreak)?.value) {
                CssKeyword.Initial -> CssLineBreak.Auto
                is CssLineBreakValue -> value.mode ?: inherited.lineBreak
                else -> inherited.lineBreak
            },
            hasLocalDeclarations = cascade.hasLocalDeclarations(),
            hasExplicitFontSize = cascade.hasExplicitAuthorWinner(FontSize, hasParent),
            textLayoutDisplay = if (inlineFlex) CssDisplay.Flex else when (val display = computed(Display, inherited.textLayoutDisplay, CssDisplay.Block)) {
                CssDisplay.TableCaption -> CssDisplay.Block
                CssDisplay.TableRowGroup, CssDisplay.TableHeaderGroup, CssDisplay.TableFooterGroup -> CssDisplay.Table
                else -> display
            },
            margin = insets(isMargin = true),
            padding = insets(isMargin = false),
            width = length(Width, if (axes.vertical) BlockSize else InlineSize, ::parentDimension),
            height = length(Height, if (axes.vertical) InlineSize else BlockSize, ::parentDimension),
            breakBefore = computed(BreakBefore, inherited.breakBefore, false),
            breakAfter = breakAfter == CssBreakAfter.Force,
            breakAfterAvoid = breakAfter == CssBreakAfter.Avoid,
            writingMode = writingMode,
            textIndentLength = indent,
            visibility = computed(Visibility, inherited.visibility, CssVisibility.Visible),
            float = computed(FloatFlow, CssFloat.None, CssFloat.None),
            clear = computed(Clear, CssClear.None, CssClear.None),
            position = positionType,
            flexDirection = computed(FlexDirection, inherited.flexDirection, CssFlexDirection.Row),
            flexWrap = computed(FlexWrap, inherited.flexWrap, CssFlexWrap.NoWrap),
            justifyContent = computed(JustifyContent, inherited.justifyContent, CssJustifyContent.FlexStart),
            alignItems = computed(AlignItems, inherited.alignItems, CssAlignItems.Stretch),
            alignContent = computed(AlignContent, inherited.alignContent, CssAlignContent.Stretch),
            flexGrow = (computed(FlexGrow, inherited.flexGrow, 0f) as? Number)?.toFloat() ?: 0f,
            flexShrink = (computed(FlexShrink, inherited.flexShrink, 1f) as? Number)?.toFloat() ?: 1f,
            flexBasis = flexBasis(),
            flexBasisContent = flexBasisContent(),
            rowGap = gap(RowGap, inherited.rowGap),
            columnGap = columnGapSpec.first,
            columnCount = columnCount(),
            columnWidth = columnWidth(),
            columnGapNormal = columnGapSpec.second,
            wordSpacing = spacing(WordSpacing, inherited.wordSpacing, 0f),
            verticalAlign = computed(VerticalAlign, inherited.verticalAlign, CssVerticalAlign.Baseline),
            verticalAlignOffset = length(VerticalAlign, parentLength = { inherited.verticalAlignOffset }),
            textDecorationLines = computed(TextDecorationLine, inherited.textDecorationLines, emptySet()),
            textDecorationStyle = computed(TextDecorationStyle, inherited.textDecorationStyle, CssTextDecorationStyle.Solid),
            textDecorationColor = computed(TextDecorationColor, inherited.textDecorationColor, null),
            textOrientation = textOrientation,
            textCombineUpright = computed(TextCombineUpright, inherited.textCombineUpright, CssTextCombineUpright.None),
            textEmphasisStyle = emphasisStyle,
            textEmphasisString = emphasisString,
            textEmphasisColor = computed(TextEmphasisColor, inherited.textEmphasisColor, null),
            textEmphasisPosition = computed(TextEmphasisPosition, inherited.textEmphasisPosition, CssTextEmphasisPosition.Over),
            rubyPosition = computed(RubyPosition, inherited.rubyPosition, CssRubyPosition.Over),
            rubyAlign = computed(RubyAlign, inherited.rubyAlign, CssRubyAlign.SpaceAround),
            boxDecorationBreak = decorationBreak,
            webkitBoxDecorationBreak = webkitDecorationBreak,
            borderCollapse = computed(BorderCollapse, inherited.borderCollapse, CssBorderCollapse.Separate),
            borderSpacing = borderSpacing,
            tableLayout = computed(TableLayout, inherited.tableLayout, CssTableLayout.Auto),
            captionSide = computed(CaptionSide, inherited.captionSide, CssCaptionSide.Top),
            emptyCells = computed(EmptyCells, inherited.emptyCells, CssEmptyCells.Show),
            listStyleType = listType().type,
            listStyleString = listType().text,
            listStylePosition = computed(ListStylePosition, inherited.listStylePosition, CssListStylePosition.Outside),
            listStyleImage = computed(ListStyleImage, inherited.listStyleImage, null),
            aspectRatio = aspect?.ratio,
        )
        val content = computed(Content, parent.content, null)
        val counterReset = (cascade.winner(CounterReset)?.value as? CssCounterDeclaration)?.raw
        val counterIncrement = (cascade.winner(CounterIncrement)?.value as? CssCounterDeclaration)?.raw
        return ComputedCss(
            CssBoxComputer(cascade, inherited, boxFont, boxRoot).apply(style),
            lineHeight,
            content,
            customProperties,
            counterReset,
            counterIncrement,
            fontFeatureSettingsRaw = fontFeatureSettings?.raw,
            backgroundLists = backgroundLists.orEmpty(),
            pointerEvents = computed(PointerEvents, parent.pointerEvents, true),
            modernColor = modernColor,
            backgroundUsesCurrentColor = backgroundUsesCurrentColor,
            prefersDark = parent.prefersDark,
            documentDark = parent.documentDark,
            dark = dark,
            authorFont = authorFont,
            inTable = inTable,
        )
    }

    private fun flexBasis(): CssLength? {
        val declaration = cascade.winner(FlexBasis)
        if (declaration.inherits(FlexBasis)) return inherited.flexBasis
        val basis = declaration?.value as? CssFlexBasis ?: return null
        return basis.measure?.let { measure ->
            val length = measure.length(fontSize, if (measure.unit == CssUnit.Calc) 16f else rootFont)
            if (length.calculation == null) length else length.resolveOrNull(0f)?.let(::CssLength)
        }
    }

    private fun textJustify(): CssTextJustify = when (val value = cascade.winner(TextJustify)?.value) {
        CssKeyword.Initial -> CssTextJustify.Auto
        is CssTextJustifyValue -> value.mode ?: inherited.textJustify
        else -> inherited.textJustify
    }

    private fun textTransform(): CssTextTransform = when (val value = cascade.winner(TextTransform)?.value) {
        CssKeyword.Initial -> CssTextTransform.None
        is CssTextTransformValue -> value.mode ?: inherited.textTransform
        else -> inherited.textTransform
    }

    private fun textSpacingTrim(): CssTextSpacingTrim {
        val declaration = cascade.winner(TextSpacingTrim)
        return when (val value = declaration?.value) {
            CssKeyword.Initial -> CssTextSpacingTrim.TrimAdjacent
            is CssTextSpacingTrimValue -> value.mode ?: inherited.textSpacingTrim
            else -> if (declaration.inherits(TextSpacingTrim)) inherited.textSpacingTrim
            else CssTextSpacingTrim.TrimAdjacent
        }
    }

    private fun textAlignLast(hasParent: Boolean): CssTextAlign? = when (val value = cascade.winner(TextAlignLast)?.value) {
        CssKeyword.Initial -> CssTextAlign.Start
        CssKeyword.Inherit, CssKeyword.Unset -> if (hasParent) inherited.textAlignLast else CssTextAlign.Start
        is CssTextAlignLastValue -> value.align ?: inherited.textAlignLast
        else -> inherited.textAlignLast
    }

    private fun listType(): CssListType = computed(
        ListStyleType, CssListType(inherited.listStyleType, inherited.listStyleString), CssListType(CssListStyleType.Disc),
    )

    private fun flexBasisContent(): Boolean {
        val declaration = cascade.winner(FlexBasis)
        if (declaration.inherits(FlexBasis)) return inherited.flexBasisContent
        return (declaration?.value as? CssFlexBasis)?.content == true
    }

    private fun gap(property: CssProperty, inheritedValue: Float): Float {
        val declaration = cascade.winner(property)
        if (declaration.inherits(property)) return inheritedValue
        val measure = declaration?.value as? CssMeasure ?: return 0f
        return (measure.elementLength().resolveOrNull(0f) ?: 0f).coerceAtLeast(0f)
    }

    private fun spacing(property: CssProperty, parentValue: Float, percentBase: Float): Float {
        val declaration = cascade.winner(property)
        val measure = declaration?.value as? CssMeasure
        if (measure == null) return if (declaration.inherits(property)) parentValue else 0f
        return measure.elementLength().resolveOrNull(percentBase) ?: parentValue
    }

    /** `column-gap: normal` 与显式长度在 flex 中共用数值，但多栏需要区分 1em 默认值。 */
    private fun columnGap(): Pair<Float, Boolean> {
        val declaration = cascade.winner(ColumnGap)
        val measure = declaration?.value as? CssMeasure
        return when {
            measure != null -> (measure.elementLength().resolveOrNull(0f) ?: 0f) to false
            declaration.inherits(ColumnGap) -> inherited.columnGap to inherited.columnGapNormal
            else -> 0f to true
        }
    }

    private fun columnCount(): Int? {
        val declaration = cascade.winner(ColumnCount)
        if (declaration.inherits(ColumnCount)) return inherited.columnCount
        return declaration?.value as? Int
    }

    private fun columnWidth(): CssLength? {
        val declaration = cascade.winner(ColumnWidth)
        if (declaration.inherits(ColumnWidth)) return inherited.columnWidth
        return (declaration?.value as? CssMeasure)?.elementLength()?.let {
            if (it.calculation != null) it.resolveOrNull(0f)?.let(::CssLength) else it
        }
    }

    // 仅字体相对尺寸需要独立基准。百分比仍交给包含块，自动流宽和浮动列保留正文排版。
    private fun usesAuthorBox(): Boolean {
        if (cascade.role == CssBoxRole.Text || display != CssDisplay.Block || inherited.display == CssDisplay.Flex ||
            inherited.isInlineFlex ||
            computed(FloatFlow, CssFloat.None, CssFloat.None) != CssFloat.None) return false
        // 文档和引用块即使没有指定宽高，边距和内缩也由书内字号决定。
        if (cascade.role == CssBoxRole.AuthorSpacing) return true
        // 单条短文本的局部 em 宽度和内外边距共用阅读字号。自定字号或自动居中仍用作者盒。
        if (cascade.role == CssBoxRole.ShortEntry && !axes.vertical && cascade.winner(FontSize) == null &&
            cascade.winner(MarginLeft, MARGINS.logical[axes.logicalAtPhysical(3)])?.value != CssKeyword.Auto &&
            cascade.hasScopedWinner(Width) && (cascade.winner(Width, InlineSize)?.value as? CssMeasure)?.unit == CssUnit.Em
        ) return false
        // 自定字号的标题外框按书内字号换算留白，标题文字独立应用阅读比例。
        if (cascade.role == CssBoxRole.HeadingFrame && cascade.winner(FontSize) != null) return true
        return BOX_DIMENSIONS.any {
            when ((cascade.winner(it)?.value as? CssMeasure)?.unit) {
                CssUnit.Em, CssUnit.Rem, CssUnit.Ex, CssUnit.Calc -> true
                else -> false
            }
        }
    }

    private fun resolveFontSize(base: Float, parentSize: Float, root: Float): Float {
        val declaration = cascade.winner(FontSize)
        val measure = declaration?.value as? CssMeasure
        if (measure == null) return if (declaration.inherits(FontSize)) parentSize else base
        val reference = if (measure.unit == CssUnit.Number) base else parentSize
        return measure.length(reference, root).resolveOrNull(reference) ?: parentSize
    }

    private fun boxDecorationBreak(property: CssProperty, parentValue: CssBoxDecorationBreak?): CssBoxDecorationBreak? =
        when (val value = cascade.winner(property)?.value) {
            null -> null
            CssKeyword.Inherit -> parentValue ?: CssBoxDecorationBreak.Other
            else -> value as CssBoxDecorationBreak
        }

    private fun fontWeight(): Int {
        val declaration = cascade.winner(FontWeight)
        return when (val weight = declaration?.value) {
            is Int -> weight
            CssRelativeWeight.Bolder -> when {
                inherited.fontWeight < 350 -> 400
                inherited.fontWeight < 550 -> 700
                else -> maxOf(900, inherited.fontWeight)
            }
            CssRelativeWeight.Lighter -> when {
                inherited.fontWeight < 550 -> minOf(100, inherited.fontWeight)
                inherited.fontWeight < 750 -> 400
                else -> 700
            }
            else -> if (declaration.inherits(FontWeight)) inherited.fontWeight else 400
        }
    }

    private fun lineHeight(): CssLineHeight? {
        val declaration = cascade.winner(LineHeight)
        val measure = declaration?.value as? CssMeasure
        return when {
            measure == null -> if (declaration.inherits(LineHeight)) parent.lineHeight else null
            measure.unit == CssUnit.Number -> CssLineHeight(measure.amount, proportional = true)
            measure.calculation != null -> measure.calculation.evaluate(fontSize, rootFont, fontSize)?.let {
                CssLineHeight(it.coerceAtLeast(0f), proportional = measure.calculation.lengthPower == 0)
            }
            else -> measure.elementLength().resolveOrNull(fontSize)?.let { CssLineHeight(it, proportional = false) }
        }
    }

    private fun fontVariantCaps(): CssFontVariantCaps = when (val value = cascade.winner(FontVariantCaps)?.value) {
        is CssFontVariantCapsValue -> value.mode ?: inherited.fontVariantCaps
        CssKeyword.Initial -> CssFontVariantCaps.Normal
        else -> if (cascade.winner(FontVariantCaps).inherits(FontVariantCaps)) inherited.fontVariantCaps else CssFontVariantCaps.Normal
    }

    private fun fontKerning(): CssFontKerning = when (val value = cascade.winner(FontKerning)?.value) {
        is CssFontKerningValue -> value.mode ?: inherited.fontKerning
        CssKeyword.Initial -> CssFontKerning.Auto
        else -> if (cascade.winner(FontKerning).inherits(FontKerning)) inherited.fontKerning else CssFontKerning.Auto
    }

    private fun fontVariantLigatures(): CssFontVariantLigatures = when (val value = cascade.winner(FontVariantLigatures)?.value) {
        is CssFontVariantLigaturesValue -> value.mode ?: inherited.fontVariantLigatures
        CssKeyword.Initial -> CssFontVariantLigatures.Normal
        else -> if (cascade.winner(FontVariantLigatures).inherits(FontVariantLigatures)) inherited.fontVariantLigatures else CssFontVariantLigatures.Normal
    }

    private fun fontFeatureSettings(): CssFontFeatureSettingsValue? = when (val value = cascade.winner(FontFeatureSettings)?.value) {
        CssKeyword.Inherit -> cssFontFeatureSettings(parent.fontFeatureSettingsRaw ?: "normal")
        CssKeyword.Initial, CssKeyword.Unset -> cssFontFeatureSettings("normal")
        is CssFontFeatureSettingsValue -> value
        else -> null
    }

    private fun fontStretch(): Float = when (val value = cascade.winner(FontStretch)?.value) {
        is CssFontStretchValue -> value.percent ?: inherited.fontStretch
        CssKeyword.Initial -> 100f
        else -> if (cascade.winner(FontStretch).inherits(FontStretch)) inherited.fontStretch else 100f
    }

    private fun fontSizeAdjust(): Float? = when (val value = cascade.winner(FontSizeAdjust)?.value) {
        is CssFontSizeAdjustValue -> if (value.valid) value.ratio else inherited.fontSizeAdjust
        CssKeyword.Initial -> null
        else -> if (cascade.winner(FontSizeAdjust).inherits(FontSizeAdjust)) inherited.fontSizeAdjust else null
    }

    private fun initialLetter(): Int? {
        val declaration = cascade.winner(InitialLetter) ?: return null
        return when (val value = declaration.value) {
            CssKeyword.Inherit -> inherited.initialLetterLines
            CssKeyword.Initial, CssKeyword.Unset, CssKeyword.Revert -> null
            is CssInitialLetter -> value.lines
            else -> null
        }
    }

    private fun transformList(): List<CssTransform> = when (val value = cascade.winner(Transform)?.value) {
        CssKeyword.Inherit -> inherited.transforms
        is List<*> -> value.filterIsInstance<CssTransform>()
        else -> emptyList()
    }

    private fun mixBlendMode(): CssMixBlendMode {
        val declaration = cascade.winner(MixBlendMode)
        if (declaration.inherits(MixBlendMode)) return inherited.mixBlendMode
        return (declaration?.value as? CssMixBlendMode) ?: CssMixBlendMode.Normal
    }

    private fun transformOrigin(): Pair<CssLength, CssLength> = when (val value = cascade.winner(TransformOrigin)?.value) {
        CssKeyword.Inherit -> inherited.transformOriginX to inherited.transformOriginY
        is Pair<*, *> -> (value.first as? CssLength ?: CssLength(50f, CssLengthUnit.Percent)) to
            (value.second as? CssLength ?: CssLength(50f, CssLengthUnit.Percent))
        else -> CssLength(50f, CssLengthUnit.Percent) to CssLength(50f, CssLengthUnit.Percent)
    }

    private fun filterList(declaration: CssDeclaration?, parent: List<CssFilter>, color: UInt?): List<CssFilter> =
        when (val value = declaration?.value) {
            CssKeyword.Inherit -> parent
            is CssFilterList -> value.resolve(color)
            else -> emptyList()
        }

    private fun clipPath(): CssClipPath? =
        when (val value = cascade.winner(ClipPath)?.value) {
            CssKeyword.Inherit -> inherited.clipPath
            is CssClipPath -> value
            else -> null
        }

    private fun color(): UInt? = when {
        inheritsColor -> inherited.color
        fillGradient != null -> fillGradient.stops.first().color
        modernColor != null -> modernColor.argb
        else -> colorDeclaration?.value as? UInt
    }

    private fun backgroundColor(textColor: UInt?): UInt? = when {
        backgroundUsesCurrentColor -> textColor ?: 0xFF000000u
        backgroundInk == CssKeyword.Inherit -> inherited.backgroundColor
        else -> backgroundInk as? UInt
    }

    private val CssBackgroundLayer.clipsGlyphs: Boolean
        get() = clip == CssBackgroundClip.Text && url == null && position.components.background.following.isEmpty()

    private fun textFill(inline: Boolean, layer: CssBackgroundLayer?, background: UInt?, textColor: UInt?): CssTextFill? {
        val parent = inherited.components.text.fill
        val gradient = fillGradient
        val fill = cascade.winner(WebkitTextFillColor)
        if (gradient == null && fill == null && layer == null && parent?.duokan == null) {
            return parent?.inheritColor(textColor)
        }
        val webkit = if (fill.inherits(WebkitTextFillColor)) parent?.webkitColor else fill?.value as? UInt
        val scope = if (inline && (gradient != null || layer?.gradient != null)) {
            inlineGradientScope(parent?.scope)
        } else parent?.scope
        val duokan = when {
            gradient != null -> CssGlyphFill(gradient.stops.first().color, gradient, scope)
            inheritsColor -> parent?.duokan
            else -> null
        }
        val clipped = if (layer == null) parent?.clipped else layer.glyphBackground(background, scope)
        if (webkit == null && duokan == null && clipped == null && scope == null) return null
        return CssTextFill(webkit, duokan, clipped, scope, textColor)
    }

    private fun inlineGradientScope(parent: CssGradientScope?): CssGradientScope {
        val clone = (decorationBreak ?: webkitDecorationBreak) == CssBoxDecorationBreak.Clone
        return CssGradientScope(parent, clone, inherited.direction == CssDirection.Rtl)
    }

    private fun CssBackgroundLayer.glyphBackground(background: UInt?, scope: CssGradientScope?): CssGlyphFill? {
        val first = gradient?.stops?.firstOrNull()?.color ?: background ?: return null
        val fill = CssGlyphFill(first, gradient, scope)
        if (gradient == null || background == null || background shr 24 == 0u) return fill
        return fill.mapColors { it.overColor(background) }
    }

    private fun computeBackground(color: UInt?): CssBackgroundLayer {
        val bleed = when (val value = cascade.winner(DuokanBleed)?.value) {
            null -> null
            CssKeyword.Inherit -> inherited.bleed
            else -> value as? CssBleed ?: defaultBleed
        }
        val images = cascade.winner(BackgroundImage)?.value
        val count = when (images) {
            is List<*> -> images.size
            CssKeyword.Inherit -> 1 + inherited.components.background.following.size
            else -> 1
        }
        val first = backgroundLayer(0, color)
        val radius = borderRadiusClip()
        if (radius == null && count == 1 && bleed == null && first.origin == defaultBackgroundArea.origin &&
            first.clip == defaultBackgroundArea.clip) return first
        val area = CssBackgroundArea(first.origin, first.clip, bleed,
            List(count - 1) { backgroundLayer(it + 1, color) }, radius, first.attachment)
        return first.copy(position = first.position.withComponents(CssStyleComponents(background = area)))
    }

    private fun computeComponents(
        layer: CssBackgroundLayer, color: UInt?, background: UInt?, display: CssDisplay,
    ): CssStyleComponents {
        val base = layer.position.components
        val text = textProperties(color, textFill(display == CssDisplay.Inline, layer.takeIf { it.clipsGlyphs }, background, color))
        val position = positionProperties()
        val box = boxProperties()
        val decoration = decorationProperties(color)
        if (text === defaultTextProperties && position === defaultPositionProperties &&
            box === defaultBoxProperties && decoration === defaultDecorationProperties) return base
        return base.copy(text = text, position = position, box = box, decoration = decoration)
    }

    private fun textProperties(color: UInt?, fill: CssTextFill?): CssTextProperties {
        val hang = computed(HangingPunctuation, inherited.hangEnd, false)
        val ellipsis = computed(TextOverflow, inherited.ellipsis, false)
        val shadows = cascade.textShadows(inherited.textShadows, color, fontSize, rootFont)
        val embed = computed(UnicodeBidi, inherited.components.text.bidiEmbed, false)
        if (!hang && !ellipsis && shadows.isEmpty() && fill == null && !embed) return defaultTextProperties
        return CssTextProperties(hang, ellipsis, shadows, fill, bidiEmbed = embed)
    }

    private fun positionProperties(): CssPositionProperties {
        val z = computed(ZIndex, inherited.zIndex, 0)
        val parent = inherited.overflow
        val x = computed(OverflowX, parent.x, CssOverflowAxis.Visible)
        val y = computed(OverflowY, parent.y, CssOverflowAxis.Visible)
        // 一轴为 hidden、auto 或 scroll 时，另一轴的 visible 和 clip 分别计算为 auto 和 hidden。
        val overflow = when {
            x == CssOverflowAxis.ScrollContainer || y == CssOverflowAxis.ScrollContainer -> CssOverflow.ScrollContainer
            x == CssOverflowAxis.Clip && y == CssOverflowAxis.Clip -> CssOverflow.ClipBoth
            x == CssOverflowAxis.Clip -> CssOverflow.ClipX
            y == CssOverflowAxis.Clip -> CssOverflow.ClipY
            else -> CssOverflow.Visible
        }
        val offsets = positionOffsets()
        if (z == 0 && overflow == CssOverflow.Visible && offsets == null) return defaultPositionProperties
        return CssPositionProperties(z, overflow, offsets)
    }

    private fun boxProperties(): CssBoxProperties {
        val align = computed(AlignSelf, inherited.alignSelf, null)
        val fit = computed(ObjectFit, inherited.objectFit, null)
        val position = computed(ObjectPosition, inherited.objectPosition, null)
        val intrinsic = aspect?.preferIntrinsic == true
        val localTop = display == CssDisplay.Block && cascade.preserveOpeningMargin(MARGINS.logical[axes.logicalAtPhysical(0)])
        val grid = if (display == CssDisplay.Grid || inherited.display == CssDisplay.Grid) gridProperties() else null
        if (!intrinsic && fit == null && position == null && align == null && !localTop && grid == null) return defaultBoxProperties
        return CssBoxProperties(intrinsic, fit, position, align, localTop, grid)
    }

    private fun gridProperties(): CssGrid {
        val parent = inherited.grid
        fun axis(column: Boolean): CssGridAxis {
            val base = if (column) parent?.columns else parent?.rows
            val template = computed(if (column) GridTemplateColumns else GridTemplateRows,
                base?.template ?: CssGridTemplate(), CssGridTemplate())
            val implicit = computed(if (column) GridAutoColumns else GridAutoRows,
                CssGridTemplate(base?.implicit.orEmpty()), CssGridTemplate())
            val gapKey = if (column) ColumnGap else RowGap
            val gap = cascade.winner(gapKey)
            val length = if (gap.inherits(gapKey)) base?.gap else (gap?.value as? CssMeasure)?.elementLength()
            return CssGridAxis(template, implicit.tracks,
                computed(if (column) GridColumnStart else GridRowStart, base?.start ?: CssGridLine(), CssGridLine()),
                computed(if (column) GridColumnEnd else GridRowEnd, base?.end ?: CssGridLine(), CssGridLine()), length)
        }
        val justify = when (computed<CssJustifyContent?>(JustifyContent, inherited.justifyContent, null)) {
            null -> CssAlignContent.Stretch
            CssJustifyContent.FlexStart -> CssAlignContent.FlexStart
            CssJustifyContent.FlexEnd -> CssAlignContent.FlexEnd
            CssJustifyContent.Center -> CssAlignContent.Center
            CssJustifyContent.SpaceBetween -> CssAlignContent.SpaceBetween
            CssJustifyContent.SpaceAround -> CssAlignContent.SpaceAround
            CssJustifyContent.SpaceEvenly -> CssAlignContent.SpaceEvenly
        }
        return CssGrid(axis(true), axis(false), computed(GridAutoFlow, parent?.flow ?: CssGridFlow(), CssGridFlow()),
            computed(GridTemplateAreas, parent?.areas ?: CssGridAreas(), CssGridAreas()), justify,
            computed(JustifyItems, parent?.justifyItems ?: CssAlignItems.Stretch, CssAlignItems.Stretch),
            computed(JustifySelf, parent?.justifySelf, null), boxFont, boxRoot)
    }

    private fun decorationProperties(color: UInt?): CssDecorationProperties {
        val parentDecoration = inherited.components.decoration
        val decoration = cascade.boxDecoration(parentDecoration.box, color, boxFont, boxRoot)
        val thickness = when (val value = cascade.winner(TextDecorationThickness)?.value) {
            CssKeyword.Inherit -> parentDecoration.thickness
            is CssMeasure -> value.elementLength().resolve(fontSize).coerceAtLeast(0f)
            else -> null
        }
        val offset = length(TextUnderlineOffset) { parentDecoration.underlineOffset }
        if (decoration == null && thickness == null && offset == null) return defaultDecorationProperties
        return CssDecorationProperties(decoration, thickness, offset)
    }

    private fun positionOffsets(): CssPositionOffsets? {
        if (OFFSETS.physical.none { cascade.winner(it) != null } && OFFSETS.logical.none { cascade.winner(it) != null }) return null
        val parent = inherited.positionOffsets
        fun offset(index: Int) = length(OFFSETS.physical[index], OFFSETS.logical[axes.logicalAtPhysical(index)]) {
            when (OFFSETS.inheritedSide(it, inherited)) {
                0 -> parent?.top
                1 -> parent?.right
                2 -> parent?.bottom
                else -> parent?.left
            }
        }
        return CssPositionOffsets(offset(0), offset(1), offset(2), offset(3))
    }

    private fun borderRadiusClip(): CssClipPath? {
        if (radiusProperties.none { cascade.winner(it) != null } &&
            logicalRadii.none { cascade.winner(it) != null }) return null
        val zero = CssLength(0f)
        val x = mutableListOf<CssLength>()
        val y = mutableListOf<CssLength>()
        for ((index, property) in radiusProperties.withIndex()) {
            val raw = cascade.winner(property, axes.logicalCorner(index))?.value
            val parent = inherited.borderRadiusClip.takeIf { raw == CssKeyword.Inherit }
            val radius = raw as? CssCornerRadius
            x += radius?.x?.elementLength() ?: parent?.insetRadiiX?.get(index) ?: zero
            y += radius?.y?.elementLength() ?: parent?.insetRadiiY?.get(index) ?: zero
        }
        if ((x + y).all { it.value == 0f && it.calculation == null }) return null
        return CssClipPath(CssClipPathKind.Inset, insetRadiiX = x, insetRadiiY = y)
    }

    /** 每个长属性独立级联，按最终图像数量循环使用较短的声明。 */
    private fun backgroundLayer(index: Int, color: UInt?): CssBackgroundLayer {
        fun value(property: CssProperty): Any? {
            val raw = cascade.winner(property)?.value
            val resolved = if (raw == CssKeyword.Inherit) {
                parent.backgroundLists[property] ?: inheritedBackground(property)
            } else raw
            val values = when {
                resolved is List<*> -> resolved
                // 单层同样要对后代保留未解算的色标，普通单层继续直接返回。
                resolved is CssBackgroundImage && (resolved.gradient?.stops as? InterpolatedStops)?.current != null ->
                    listOf(resolved)
                else -> return resolved
            }
            if (index == 0) {
                val lists = backgroundLists ?: mutableMapOf<CssProperty, List<*>>().also { backgroundLists = it }
                lists[property] = values
            }
            return values[index % values.size]
        }
        val image = value(BackgroundImage) as? CssBackgroundImage
        return CssBackgroundLayer(
            image?.url, image?.gradient?.resolveCurrentColor(color, modernColor),
            value(BackgroundRepeat) as? CssBackgroundRepeat ?: CssBackgroundRepeat.Repeat,
            value(BackgroundSize) as? CssBackgroundSize ?: CssBackgroundSize.Auto,
            CssBackgroundPosition(
                value(BackgroundPositionX) as? CssLength ?: CssLength(0f, CssLengthUnit.Percent),
                value(BackgroundPositionY) as? CssLength ?: CssLength(0f, CssLengthUnit.Percent),
            ).withAttachment(value(BackgroundAttachment) as? CssBackgroundAttachment ?: CssBackgroundAttachment.Scroll),
            value(BackgroundOrigin) as? CssBackgroundOrigin ?: CssBackgroundOrigin.PaddingBox,
            value(BackgroundClip) as? CssBackgroundClip ?: CssBackgroundClip.BorderBox,
        )
    }

    private fun inheritedBackground(property: CssProperty): Any = when (property) {
        BackgroundImage -> CssBackgroundImage(inherited.backgroundImageUrl, inherited.backgroundGradient)
        BackgroundRepeat -> inherited.backgroundRepeat
        BackgroundSize -> inherited.backgroundSize
        BackgroundPositionX -> inherited.backgroundPosition.x
        BackgroundPositionY -> inherited.backgroundPosition.y
        BackgroundOrigin -> inherited.backgroundOrigin
        BackgroundClip -> inherited.backgroundClip
        BackgroundAttachment -> inherited.backgroundAttachment
        else -> error("非背景属性 $property")
    }

    private fun borderImage(): CssBorderImage? = when (val value = cascade.winner(BorderImage)?.value) {
        CssKeyword.Inherit -> inherited.borderImage
        is CssBorderImage -> value
        else -> null
    }

    private fun textEmphasis(): Pair<CssTextEmphasisStyle, String?> {
        val declaration = cascade.winner(TextEmphasisStyle)
        val spec = declaration?.value as? CssTextEmphasisSpec
        return when {
            spec != null -> spec.resolve(axes.vertical && textOrientation != CssTextOrientation.Sideways) to spec.custom
            declaration.inherits(TextEmphasisStyle) -> inherited.textEmphasisStyle to inherited.textEmphasisString
            else -> CssTextEmphasisStyle.None to null
        }
    }

    private fun computedBorderSpacing(): CssBorderSpacing {
        val declaration = cascade.winner(BorderSpacing)
        val spec = declaration?.value as? CssBorderSpacingSpec
        return when {
            spec != null -> CssBorderSpacing(
                spec.horizontal.elementLength().let { if (it.calculation == null) it else CssLength(it.resolveOrNull(0f) ?: 0f) },
                spec.vertical.elementLength().let { if (it.calculation == null) it else CssLength(it.resolveOrNull(0f) ?: 0f) },
            )
            declaration.inherits(BorderSpacing) -> inherited.borderSpacing
            else -> CssBorderSpacing()
        }
    }

    private inline fun <reified T> computed(property: CssProperty, inheritedValue: T, initialValue: T): T {
        val declaration = cascade.winner(property)
        return (declaration?.value as? T) ?: if (declaration.inherits(property)) inheritedValue else initialValue
    }

    private fun length(
        property: CssProperty,
        logical: CssProperty? = null,
        parentLength: (CssProperty) -> CssLength?,
    ): CssLength? {
        val declaration = cascade.winner(property, logical)
        if (declaration.inherits(property)) return parentLength(declaration?.property ?: property)
        if (declaration?.value === fitContentWidth) return fitContentWidth
        if (declaration?.value == CssKeyword.Auto && property in MARGINS.physical) {
            // 普通块的上下自动外边距为零，弹性、网格和脱离文流的定位盒留到布局时分配。
            val item = inherited.display == CssDisplay.Flex || inherited.isInlineFlex || inherited.display == CssDisplay.Grid
            val positioned = positionType == CssPosition.Absolute || positionType == CssPosition.Fixed
            return if (item || positioned || property == MarginLeft || property == MarginRight) autoMargin else null
        }
        val measure = declaration?.value as? CssMeasure ?: return null
        return when (property) {
            TextIndent, VerticalAlign, TextUnderlineOffset -> measure.elementLength()
            // 普通标题外框的纵向留白按作者字号解算，标题文字仍使用阅读字号。
            PaddingTop, PaddingBottom -> if (cascade.role == CssBoxRole.HeadingFrame && !axes.vertical &&
                display == CssDisplay.Block && authorFont != null && computed(FloatFlow, CssFloat.None, CssFloat.None) == CssFloat.None
            ) measure.length(authorFont.size, authorFont.root) else measure.length(boxFont, boxRoot)
            else -> measure.length(boxFont, boxRoot)
        }
    }

    private fun parentDimension(property: CssProperty): CssLength? = when (property) {
        Width -> inherited.width
        Height -> inherited.height
        InlineSize -> if (inherited.writingMode == CssWritingMode.HorizontalTb) inherited.width else inherited.height
        else -> if (inherited.writingMode == CssWritingMode.HorizontalTb) inherited.height else inherited.width
    }

    private fun insets(isMargin: Boolean): CssInsets {
        val group = if (isMargin) MARGINS else PADDINGS
        val parentInsets = if (isMargin) inherited.margin else inherited.padding
        val values = group.physical.mapIndexed { index, property ->
            val logical = group.logical[axes.logicalAtPhysical(index)]
            length(property, logical) {
                parentInsets.at(group.inheritedSide(it, inherited))
            } ?: CssLength(0f)
        }
        val used = if (isMargin) values else values.map {
            it.copy(value = it.value.coerceAtLeast(0f), calculation = it.calculation?.nonNegative())
        }
        return CssInsets(used[0], used[1], used[2], used[3])
    }
}

internal fun CssDeclaration?.inherits(property: CssProperty): Boolean = when (this?.value) {
    CssKeyword.Inherit -> true
    null, CssKeyword.Unset -> property.inherited
    else -> false
}

private val BOX_DIMENSIONS = listOf(
    Width, Height, InlineSize, BlockSize, MinWidth, MaxWidth, MinHeight, MaxHeight,
    MinInlineSize, MaxInlineSize, MinBlockSize, MaxBlockSize,
)

internal data class InsetGroup(val physical: List<CssProperty>, val logical: List<CssProperty>)
// 显式继承逻辑边时，先按父元素的书写方向读取，再按子元素方向落到物理边。
private fun InsetGroup.inheritedSide(property: CssProperty, parent: CssStyle): Int =
    physical.indexOf(property).takeIf { it >= 0 }
        ?: CssAxes(parent.direction, parent.writingMode).physicalAtLogical(logical.indexOf(property))

private val OFFSETS = InsetGroup(
    listOf(Top, Right, Bottom, Left),
    listOf(InsetBlockStart, InsetBlockEnd, InsetInlineStart, InsetInlineEnd),
)
internal val MARGINS = InsetGroup(
    listOf(MarginTop, MarginRight, MarginBottom, MarginLeft),
    listOf(MarginBlockStart, MarginBlockEnd, MarginInlineStart, MarginInlineEnd),
)
internal val PADDINGS = InsetGroup(
    listOf(PaddingTop, PaddingRight, PaddingBottom, PaddingLeft),
    listOf(PaddingBlockStart, PaddingBlockEnd, PaddingInlineStart, PaddingInlineEnd),
)

private val logicalRadii = listOf(
    BorderStartStartRadius, BorderStartEndRadius, BorderEndStartRadius, BorderEndEndRadius,
)

internal class CssAxes(direction: CssDirection, writingMode: CssWritingMode) {
    val vertical = writingMode != CssWritingMode.HorizontalTb
    private val reversed = direction == CssDirection.Rtl
    private val blockStart = when (writingMode) {
        CssWritingMode.HorizontalTb -> 0
        CssWritingMode.VerticalRl -> 1
        CssWritingMode.VerticalLr -> 3
    }
    private val inlineStart = if (vertical) (if (reversed) 2 else 0) else (if (reversed) 1 else 3)

    fun physicalAtLogical(index: Int): Int = when (index) {
        0 -> blockStart
        1 -> opposite(blockStart)
        2 -> inlineStart
        else -> opposite(inlineStart)
    }

    fun logicalAtPhysical(index: Int): Int = when (index) {
        blockStart -> 0
        opposite(blockStart) -> 1
        inlineStart -> 2
        else -> 3
    }

    // 左上角起顺时针编号，每角由相邻两边决定。逻辑边 0、1 是块轴，2、3 是行内轴。
    fun logicalCorner(index: Int): CssProperty {
        val a = logicalAtPhysical(index)
        val b = logicalAtPhysical((index + 3) % 4)
        return logicalRadii[2 * minOf(a, b) + (maxOf(a, b) - 2)]
    }

    private fun opposite(side: Int): Int = (side + 2) % 4
}

private fun CssInsets.at(index: Int): CssLength = when (index) {
    0 -> top
    1 -> right
    2 -> bottom
    else -> left
}
