package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubResourcePaths
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.ChapterDocumentIndex

private val DESCRIPTION_CONTAINERS = setOf("div", "section", "article", "aside")
private val DESCRIPTION_HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")

internal fun StyledElement.documentBody(): StyledElement? = if (tag == "body") this else children.firstOrNull {
    it is StyledElement && it.tag == "body"
} as? StyledElement

internal fun StyledElement.authorPageBackgroundRoot(checkCancellation: () -> Unit): StyledElement? {
    checkCancellation()
    if (style.display == CssDisplay.None) return null
    // 根元素有非透明底色或图层时优先传播，body 样式仍按普通内容盒绘制。
    if (source == StyledElementSource.Document && (tag == "html" || tag == "body")) {
        val paints = (style.backgroundColor?.shr(24) ?: 0u) != 0u ||
            style.backgroundLayers.any { it.url != null || it.gradient != null }
        if (style.visibility == CssVisibility.Visible && paints) return this
        if (tag == "body") return null
    }
    return children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.authorPageBackgroundRoot(checkCancellation) }
}

/** 横排块流和固定铺满画布的背景共用同一视口。局部盒的固定背景不改变页面宽度。 */
internal fun StyledElement.usesFixedCanvas(background: StyledElement?) =
    style.display == CssDisplay.Block && style.writingMode == CssWritingMode.HorizontalTb &&
        background?.style?.isFixedCover() == true

internal fun StyledElement.standaloneOpeningBody(viewportHeight: Float?, checkCancellation: () -> Unit): StyledElement? {
    val body = documentBody() ?: return null
    if (body.usesFixedCanvas(authorPageBackgroundRoot(checkCancellation)) || body.isFlexIntroduction(viewportHeight)) return body
    if (body.style.isCenteredFlex(CssFlexDirection.Column)) {
        val full = CssLength(100f, CssLengthUnit.Percent)
        return body.takeIf { style.height == full && body.style.height == full && body.isShortDedication() }
    }
    if (body.style.display != CssDisplay.Block || body.style.textAlign != CssTextAlign.Center) return null
    val frame = body.children.singleOrNull { it.hasContent() } as? StyledElement ?: return null
    if (frame.tag !in DESCRIPTION_CONTAINERS || frame.style.writingMode != CssWritingMode.HorizontalTb) return null
    return body.takeIf { frame.style.isCenteredFrame() && frame.hasShortDescription(0..1) && frame.hasCreditsLayout() }
}

/** 横向居中的单张简介可在内容层外留空装饰块。普通弹性行、长文和图集仍按正文分页。 */
private fun StyledElement.isFlexIntroduction(viewportHeight: Float?): Boolean {
    if (viewportHeight == null || style.minHeight?.resolve(viewportHeight) != viewportHeight ||
        style.writingMode != CssWritingMode.HorizontalTb || !style.isCenteredFlex(CssFlexDirection.Row)
    ) return false
    val card = children.singleOrNull { it.hasContent() } as? StyledElement ?: return false
    if (card.tag !in DESCRIPTION_CONTAINERS || !card.style.isPaddedFrame() ||
        (card.style.backgroundColor?.shr(24) ?: 0u) == 0u) return false
    val content = card.children.singleOrNull {
        it.hasContent() && !(it is StyledElement && it.tag == "div" && it.children.none { child -> child.hasContent() })
    } as? StyledElement
    val frame = content?.takeIf { it.tag in DESCRIPTION_CONTAINERS } ?: card
    return frame.hasShortDescription(1..1)
}

/** 按作者声明和结构识别固定背景介绍页。背景或装饰图缺失不改变页面身份。 */
internal fun StyledElement.isFixedIntroduction(): Boolean {
    if (tag != "body" || style.display != CssDisplay.Block || style.writingMode != CssWritingMode.HorizontalTb ||
        !style.isFixedCover()
    ) return false
    val blocks = children.filter { it.hasContent() }.map { it as? StyledElement ?: return false }
    if (blocks.size < 3 || !blocks.first().isIntroBanner() || !blocks[1].isSpacerHeading()) return false
    return blocks.last().isIntroQuote() && blocks.subList(2, blocks.lastIndex).all { spacer ->
        spacer.tag == "p" && (spacer.children.singleOrNull { it.hasContent() } as? StyledElement)?.tag == "br"
    }
}

private fun CssStyle.isFixedCover() = backgroundLayers.any {
    it.url != null && it.attachment == CssBackgroundAttachment.Fixed && it.size == CssBackgroundSize.Cover
}

private fun StyledElement.isIntroBanner(): Boolean {
    val image = children.singleOrNull { it.hasContent() } as? StyledElement ?: return false
    return tag == "div" && image.tag == "img" && image.attributes["alt"] == "" &&
        image.style.display == CssDisplay.Inline && image.style.width == CssLength(100f, CssLengthUnit.Percent)
}

private fun StyledElement.isSpacerHeading(): Boolean {
    if (tag !in DESCRIPTION_HEADINGS) return false
    val items = children.filter { it.hasContent() }
    return (items.firstOrNull() as? StyledElement)?.tag == "br" && items.all { item ->
        item is StyledElement && item.style.display == CssDisplay.Inline && item.tag !in setOf("img", "svg", "object") &&
            item.children.none { it.hasContent() }
    }
}

private fun StyledElement.isIntroQuote(): Boolean {
    if (tag != "p" || style.textAlign != CssTextAlign.Center) return false
    val inline = children.singleOrNull { it.hasContent() }
    val text = if (inline is StyledElement && inline.style.display == CssDisplay.Inline) inline.children.singleOrNull() else inline
    return (text as? StyledText)?.text?.trim()?.length in 1..40
}

/** 允许空标题参与居中，排除带章节标题、长正文、图片或其他组件的页面。 */
private fun StyledElement.isShortDedication(): Boolean {
    if (style.writingMode != CssWritingMode.HorizontalTb) return false
    val blocks = children.filter { it.hasContent() }
    val heading = blocks.firstOrNull() as? StyledElement ?: return false
    val start = if (heading.tag in DESCRIPTION_HEADINGS && heading.children.none { it.hasContent() }) 1 else 0
    if (blocks.size - start !in 1..4) return false
    return blocks.drop(start).all { block ->
        block is StyledElement && block.tag == "p" && block.style.textAlign == CssTextAlign.Center &&
            block.style.position == CssPosition.Static && block.style.float == CssFloat.None &&
            (block.children.singleOrNull() as? StyledText)?.text?.trim()?.length in 1..40
    }
}

private fun StyledElement.hasCreditsLayout(): Boolean {
    val blocks = children.filter { it.hasContent() }
    val cover = blocks.firstOrNull() as? StyledElement ?: return false
    val image = if (cover.tag == "img") cover else cover.children.singleOrNull { it.hasContent() } as? StyledElement
    if (image?.tag != "img" || (blocks.getOrNull(1) as? StyledElement)?.tag !in DESCRIPTION_HEADINGS) return false
    var rows = 0
    for (block in blocks.drop(2)) {
        if (block !is StyledElement || block.tag != "p") return false
        if (block.isCreditRow()) rows++
        else if (block.style.textAlign != CssTextAlign.Center) return false
    }
    return rows >= 2
}

private fun StyledElement.isCreditRow(): Boolean {
    val cells = children.filter { it.hasContent() }
    return cells.size == 2 && (cells.first() as? StyledElement)?.style?.float == CssFloat.Left &&
        (cells.last() as? StyledElement)?.style?.float == CssFloat.Right
}

private fun StyledNode.hasContent() = when (this) {
    is StyledText -> text.isNotBlank()
    is StyledElement -> style.display != CssDisplay.None
}

/** 图集保留正文版心。仅在标题、图行和简短说明独占一章时保留页首间距。 */
internal fun StyledElement.isStandaloneGallery(): Boolean {
    val body = documentBody() ?: return false
    if (body.style.display != CssDisplay.Block || body.style.writingMode != CssWritingMode.HorizontalTb) return false
    val title = body.children.firstOrNull { it.hasContent() } as? StyledElement ?: return false
    if (title.tag !in DESCRIPTION_HEADINGS || title.style.textAlign != CssTextAlign.Center) return false
    var images = 0
    for (child in body.children) {
        if (child === title || !child.hasContent()) continue
        if (child !is StyledElement) return false
        images += child.galleryImageCount() ?: return false
    }
    return images > 1
}

private fun StyledElement.galleryImageCount(): Int? = when {
    attributes["class"].hasCssToken("duokan-image-single") -> {
        val row = children.filter { it.hasContent() }
        row.size.takeIf { it > 0 && row.all { item -> item is StyledElement && item.tag == "img" } }
    }
    tag == "hr" -> 0
    tag == "p" && style.textAlign == CssTextAlign.Center && isShortCaption() -> 0
    tag == "table" && isAudioPanel() -> 0
    else -> null
}

private fun StyledElement.isShortCaption(): Boolean {
    var length = 0
    fun caption(node: StyledNode): Boolean = when (node) {
        is StyledText -> {
            length += node.text.trim().length
            length <= 40
        }
        is StyledElement -> node.style.display == CssDisplay.Inline && node.tag != "img" && node.children.all(::caption)
    }
    return children.all(::caption)
}

// 多看音频在级联后已转为带原始类名的占位图，含正文的表格仍走正常排版。
private fun StyledElement.isAudioPanel(): Boolean {
    if (tag == "img") return attributes["class"].hasCssToken("duokan-audio")
    val items = children.filter { it.hasContent() }
    return items.isNotEmpty() && items.all { it is StyledElement && it.isAudioPanel() }
}

/** 固定底图上的单张简介卡片。定位遮罩不占文流，封面和信息表可与短简介共存。 */
internal fun StyledElement.isFullscreenDescription(viewportHeight: Float): Boolean {
    if (tag != "body" || !style.isFullscreenFlex(viewportHeight)) return false
    val frame = children.singleOrNull {
        when (it) {
            is StyledText -> it.text.isNotBlank()
            is StyledElement -> it.style.display != CssDisplay.None &&
                (it.source == StyledElementSource.Document || it.style.position != CssPosition.Absolute)
        }
    } as? StyledElement ?: return false
    return frame.tag in DESCRIPTION_CONTAINERS && frame.style.isDescriptionBox() && frame.hasShortDescription()
}

private fun CssStyle.isCenteredFlex(direction: CssFlexDirection) =
    display == CssDisplay.Flex && flexDirection == direction &&
        justifyContent == CssJustifyContent.Center && alignItems == CssAlignItems.Center

private fun CssStyle.isFullscreenFlex(viewportHeight: Float) =
    isCenteredFlex(CssFlexDirection.Column) &&
        backgroundImageUrl != null && backgroundSize == CssBackgroundSize.Cover &&
        backgroundAttachment == CssBackgroundAttachment.Fixed && minHeight?.resolve(viewportHeight) == viewportHeight

private fun CssStyle.isPaddedFrame() =
    display == CssDisplay.Block && width?.unit == CssLengthUnit.Percent &&
        padding.left.value + padding.right.value > 0f && padding.top.value + padding.bottom.value > 0f

private fun CssStyle.isCenteredFrame() = isPaddedFrame() && margin.left == autoMargin && margin.right == autoMargin

private fun CssStyle.isDescriptionBox() = isCenteredFrame() && (backgroundColor?.shr(24) ?: 0u) != 0u

private fun StyledElement.hasShortDescription(imageCount: IntRange = 0..Int.MAX_VALUE): Boolean {
    var length = 0
    var images = 0
    fun fits(node: StyledNode): Boolean = when (node) {
        is StyledText -> {
            length += node.text.trim().length
            length <= 600
        }
        is StyledElement -> {
            if (node.tag == "img") images++
            images <= imageCount.last && node.children.all(::fits)
        }
    }
    return children.any { it is StyledElement && it.tag in DESCRIPTION_HEADINGS } &&
        children.any { it is StyledElement && it.tag == "p" } && fits(this) && images in imageCount
}

/**
 * 计算章节样式并保留 EPUB 原始节点和子节点下标。布局遍历应在 display: none 处跳过子树。
 * baseFontSize 为 CSS px，baseLineHeight 为无单位的行高倍率，null 表示 normal。作者声明可覆盖这些初始值。
 */
fun styleChapter(
    chapter: EpubChapter,
    baseFontSize: Float = DEFAULT_FONT_SIZE,
    baseLineHeight: Float? = DEFAULT_LINE_HEIGHT,
    loadResource: (String) -> ByteArray? = { null },
): StyledElement = prepareChapterStyles(chapter, baseFontSize, baseLineHeight, loadResource = loadResource).root

fun styleChapter(chapter: EpubChapter, loadResource: (String) -> ByteArray?): StyledElement =
    styleChapter(chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT, loadResource)

/** 阅读预设指定字号时用它作为初始字号，未指定时沿用 baseFontSize。 */
fun styleChapter(
    chapter: EpubChapter,
    readerStyle: CssReaderStyle,
    baseFontSize: Float = DEFAULT_FONT_SIZE,
    baseLineHeight: Float? = DEFAULT_LINE_HEIGHT,
    loadResource: (String) -> ByteArray? = { null },
): StyledElement = prepareChapterStyles(chapter, baseFontSize, baseLineHeight, readerStyle, loadResource).root

data class StyledChapter(
    val root: StyledElement,
    val fontFaces: List<CssFontFace>,
    internal val resourcePaths: EpubResourcePaths? = null,
)

/** 一次读取作者样式表及其导入，返回样式树与按声明顺序排列的书内字体描述符。 */
fun prepareChapterStyles(
    chapter: EpubChapter,
    baseFontSize: Float = DEFAULT_FONT_SIZE,
    baseLineHeight: Float? = DEFAULT_LINE_HEIGHT,
    readerStyle: CssReaderStyle? = null,
    loadResource: (String) -> ByteArray? = { null },
): StyledChapter = prepareChapterStylesWithCancellation(
    chapter, baseFontSize, baseLineHeight, readerStyle, loadResource,
) {}

/** 同步准备的调用期取消入口，不把回调放入完成的样式树或字体描述符。 */
internal fun prepareChapterStylesWithCancellation(
    chapter: EpubChapter,
    baseFontSize: Float,
    baseLineHeight: Float?,
    readerStyle: CssReaderStyle?,
    loadResource: (String) -> ByteArray?,
    checkCancellation: () -> Unit,
): StyledChapter = prepareStyledChapter(chapter, baseFontSize, baseLineHeight, readerStyle, loadResource, null, checkCancellation)

/** 一次点击的生成内容和回退内容复用相同的媒体条件与作者规则。 */
internal class FootnoteStyleContext(
    val readerStyle: CssReaderStyle?, val viewport: CssViewport, val author: CssAuthorStyles,
)

/** 弹窗只让真实引用链参加 after 的 hover 匹配；正文及其父级仍按普通样式计算。 */
internal fun prepareFootnotePopupWithCancellation(
    chapter: EpubChapter, referencePath: List<Int>, styles: FootnoteStyleContext?,
    loadResource: (String) -> ByteArray?, checkCancellation: () -> Unit,
): StyledChapter? {
    val context = elementContextAt(chapter.root, referencePath, true, checkCancellation) ?: return null
    val readerStyle = styles?.readerStyle
    val styled = prepareStyledChapter(chapter, if (readerStyle == null) DEFAULT_FONT_SIZE else 16f,
        if (readerStyle == null) DEFAULT_LINE_HEIGHT else null, readerStyle, loadResource, context, checkCancellation,
        styles?.viewport, styles?.author)
    var root = styled.root
    for (depth in referencePath.indices) {
        checkCancellation()
        val path = referencePath.take(depth + 1)
        root = root.children.filterIsInstance<StyledElement>().firstOrNull {
            checkCancellation()
            it.source == StyledElementSource.Document && it.sourcePath == path
        } ?: return null
    }
    checkCancellation()
    val popup = root.children.filterIsInstance<StyledElement>().firstOrNull { it.source == StyledElementSource.After }
        ?: return null
    return styled.copy(root = popup)
}

// 只构造目标祖先与所需前兄弟，不复制整章图；兄弟共享正确父上下文且不进入 hover 集合。
private fun elementContextAt(
    root: EpubElement, path: List<Int>, hovered: Boolean, checkCancellation: () -> Unit,
): CssElementContext? {
    checkCancellation()
    var context = CssElementContext(root, isHovered = hovered, checkCancellation = checkCancellation)
    for (index in path) {
        checkCancellation()
        val children = context.element.children
        if (children.getOrNull(index) !is EpubElement) return null
        val count = children.count { checkCancellation(); it is EpubElement }
        var previous: CssElementContext? = null
        for (childIndex in 0..index) {
            checkCancellation()
            val child = children[childIndex] as? EpubElement ?: continue
            previous = CssElementContext(child, context, previous, count, isHovered = hovered && childIndex == index)
        }
        context = checkNotNull(previous)
    }
    return context
}

/** 生成失败后，按冻结最近 id 精简树收集引用可见内容；不把属性中的原注文套引用样式。 */
internal fun prepareDirectFootnoteFallbackWithCancellation(
    chapter: EpubChapter, referencePath: List<Int>, styles: FootnoteStyleContext?,
    loadResource: (String) -> ByteArray?, checkCancellation: () -> Unit,
): StyledChapter? {
    val context = footnoteTreeContext(chapter, referencePath, checkCancellation) ?: return null
    val readerStyle = styles?.readerStyle
    val author = styles?.author ?: CssStyleSheets(chapter.resourcePaths, loadResource = loadResource)
        .readAuthor(chapter.styleSheets, checkCancellation)
    val baseSize = readerStyle?.fontSize ?: if (readerStyle == null) DEFAULT_FONT_SIZE else 16f
    val lineHeight = readerStyle?.lineHeightMultiplier ?: DEFAULT_LINE_HEIGHT.takeIf { readerStyle == null }
    val index = ChapterDocumentIndex(chapter, checkCancellation)
    val prefersDark = styles?.viewport?.dark == true
    val defaults = ComputedCss(CssStyle(fontSize = baseSize, lineHeight = lineHeight?.let { baseSize * it },
        fontFamilies = readerStyle?.defaultFontFamilies.orEmpty()), lineHeight?.let { CssLineHeight(it, proportional = true) },
        prefersDark = prefersDark, documentDark = index.defaultDark(prefersDark))
    val rules = UA_RULES + author.rules
    val styler = ChapterStyler(rules, baseSize, readerStyle, index, null, checkCancellation, styles?.viewport)
    val html = chapter.root.takeIf { it.tag == "html" }
    val styled = styler.styleFootnote(context, defaults, html)
    return StyledChapter(FootnoteStyleIdentities(rules, checkCancellation).restore(styled, context),
        author.fontFaces, chapter.resourcePaths)
}

private fun footnoteTreeContext(
    chapter: EpubChapter, path: List<Int>, checkCancellation: () -> Unit,
): CssElementContext? {
    var element = chapter.root
    val chain = mutableListOf(element)
    for (index in path) {
        checkCancellation()
        element = element.children.getOrNull(index) as? EpubElement ?: return null
        chain += element
    }
    val nearest = chain.indices.reversed().firstOrNull { depth ->
        checkCancellation()
        val node = chain[depth]
        if (node.attributes["id"]?.trim()?.isNotEmpty() == true) true
        else if (node.tag == "body") return null else false
    } ?: return null
    val body = chain.firstOrNull { it.tag == "body" } ?: return null
    val id = checkNotNull(chain[nearest].attributes["id"]).trim()
    val original = firstFootnoteIdContext(CssElementContext(body, checkCancellation = checkCancellation), id, checkCancellation) ?: return null
    val compact = compactFootnoteTree(chain[nearest], path.drop(nearest), checkCancellation)
    // 冻结链替换末节点，却不改原父的 children；替换根没有原兄弟身份，外层链仍保留。
    return CssElementContext(compact, original.parent, siblingCount = original.siblingCount,
        isSiblingMember = original.parent == null)
}

private fun firstFootnoteIdContext(
    context: CssElementContext, id: String, checkCancellation: () -> Unit,
): CssElementContext? {
    checkCancellation()
    if (context.element.attributes["id"]?.trim() == id) return context
    val children = context.element.children.mapNotNull { checkCancellation(); it as? EpubElement }
    var previous: CssElementContext? = null
    for (child in children) {
        checkCancellation()
        val current = CssElementContext(child, context, previous, children.size)
        firstFootnoteIdContext(current, id, checkCancellation)?.let { return it }
        previous = current
    }
    return null
}

private fun compactFootnoteTree(
    root: EpubElement, path: List<Int>, checkCancellation: () -> Unit,
): EpubElement {
    checkCancellation()
    if (path.isEmpty()) return root
    return root.copy(children = root.children.mapIndexedNotNull { index, child ->
        checkCancellation()
        if (child !is EpubElement) null
        else if (index == path.first()) compactFootnoteTree(child, path.drop(1), checkCancellation)
        else child.copy(children = emptyList())
    })
}

/** 只复用本次精简树中冻结 chainStyle 的样式身份，不进入普通章节样式缓存。 */
private class FootnoteStyleIdentities(rules: List<CssRule>, private val checkCancellation: () -> Unit) {
    private val groups = mutableListOf<MutableList<CssRule>>().apply {
        for (rule in rules) {
            checkCancellation()
            if (rule.selector.source != StyledElementSource.Document) continue
            val group = firstOrNull { checkCancellation(); it.first().declarations === rule.declarations }
            if (group == null) add(mutableListOf(rule)) else group.add(rule)
        }
    }.filter { group -> group.any { checkCancellation(); it.selector.usesTreePosition } }
    private val identities = mutableMapOf<CssElementContext, Int>()
    private val styles = mutableMapOf<String, CssStyle>()

    fun restore(node: StyledElement, context: CssElementContext): StyledElement {
        checkCancellation()
        val key = generateSequence(context) { it.parent }.toList().asReversed().joinToString(">") { view ->
            checkCancellation()
            val attrs = view.element.attributes.keys.sorted().joinToString(";") { name ->
                checkCancellation(); "$name=${view.element.attributes.getValue(name)}"
            }
            val positioned = groups.any { group -> group.any { checkCancellation(); it.selector.isRuleCandidate(view) } }
            val identity = if (positioned) identities.getOrPut(view) { identities.size }.toString() else ""
            "${view.tag}|$attrs|$identity"
        }
        // 新精简 view 不在冻结 retainedContainers 中；本次所有链共享同一外层原链及 containingWidth。
        val style = styles.getOrPut(key) { node.style }
        val raw = context.element.children
        val count = raw.count { checkCancellation(); it is EpubElement }
        var previous: CssElementContext? = null
        val children = node.children.map { child ->
            checkCancellation()
            if (child !is StyledElement || child.source != StyledElementSource.Document) child else {
                val index = checkNotNull(child.sourcePath).last()
                val current = CssElementContext(raw[index] as EpubElement, context, previous, count)
                previous = current
                restore(child, current)
            }
        }
        return node.copy(style = style, children = children)
    }
}

internal fun prepareStyledChapter(
    chapter: EpubChapter, baseFontSize: Float, baseLineHeight: Float?, readerStyle: CssReaderStyle?,
    loadResource: (String) -> ByteArray?, popupContext: CssElementContext?, checkCancellation: () -> Unit,
    viewport: CssViewport? = null,
    parsedAuthor: CssAuthorStyles? = null,
): StyledChapter = ChapterDocumentIndex(chapter, checkCancellation).prepareStyles(
    ChapterStyleOptions(readerStyle, viewport, parsedAuthor, baseFontSize, baseLineHeight),
    loadResource, checkCancellation, popupContext,
)

internal class ChapterStyleOptions(
    val readerStyle: CssReaderStyle? = null,
    val viewport: CssViewport? = null,
    val parsedAuthor: CssAuthorStyles? = null,
    val baseFontSize: Float = if (readerStyle == null) DEFAULT_FONT_SIZE else 16f,
    val baseLineHeight: Float? = if (readerStyle == null) DEFAULT_LINE_HEIGHT else null,
    val diagnostics: CssStyleDiagnostics? = null,
    val runtimeObserver: CssRuntimeObserver? = null,
)

internal fun ChapterDocumentIndex.prepareStyles(
    options: ChapterStyleOptions, loadResource: (String) -> ByteArray?, checkCancellation: () -> Unit,
    popupContext: CssElementContext? = null, definitionPath: List<Int>? = null,
): StyledChapter {
    checkCancellation()
    val viewport = options.viewport
    val readerStyle = options.readerStyle
    val baseFontSize = readerStyle?.fontSize ?: options.baseFontSize
    val author = options.parsedAuthor ?: CssStyleSheets(chapter.resourcePaths, viewport, options.runtimeObserver, loadResource)
        .readAuthor(chapter.styleSheets, checkCancellation)
    checkCancellation()
    // 阅读字号与行高先参与继承，后续相对长度直接按最终字号求值。
    val cascadeLineHeight = readerStyle?.lineHeightMultiplier ?: options.baseLineHeight
    val defaults = ComputedCss(
        CssStyle(
            fontSize = baseFontSize,
            lineHeight = cascadeLineHeight?.let { baseFontSize * it },
            fontFamilies = readerStyle?.defaultFontFamilies.orEmpty(),
        ),
        cascadeLineHeight?.let { CssLineHeight(it, proportional = true) },
        prefersDark = viewport?.dark == true,
        documentDark = defaultDark(viewport?.dark == true),
    )
    val rules = UA_RULES + author.rules
    checkCancellation()
    val styler = ChapterStyler(rules, baseFontSize, readerStyle, this, popupContext, checkCancellation,
        viewport, definitionPath, options.diagnostics, options.runtimeObserver)
    val root = styler.styleRoot(chapter.root, defaults)
    checkCancellation()
    return StyledChapter(root, author.fontFaces, chapter.resourcePaths)
}

/** 每条规则只入一条链。按源序号倒序建链，合并多个匹配链后恢复样式表顺序。 */
private class ChapterRuleIndex(private val rules: List<CssRule>, private val checkCancellation: () -> Unit) {
    private val ids = HashMap<String, Int>()
    private val classes = HashMap<String, Int>()
    private val tags = HashMap<String, Int>()
    private var fallback = -1
    private val next = IntArray(rules.size)
    private val candidates = IntArray(rules.size)

    init {
        for (i in rules.indices.reversed()) {
            checkCancellation()
            val test = rules[i].selector.candidate
            if (test == null) {
                next[i] = fallback
                fallback = i
                continue
            }
            val index = when {
                test.specificity.ids > 0 -> ids
                test.specificity.classes > 0 -> classes
                else -> tags
            }
            next[i] = index.put(checkNotNull(test.candidateName), i) ?: -1
        }
    }

    private fun append(first: Int, start: Int): Int {
        var i = first
        var count = start
        while (i >= 0) {
            candidates[count++] = i
            i = next[i]
        }
        return count
    }

    // 暂存区仅供本章单次元素匹配，不能交给作者规则缓存或样式树。
    private fun collect(context: CssElementContext): Int {
        var count = append(fallback, 0)
        count = append(tags[context.tag] ?: -1, count)
        context.id?.let { count = append(ids[it] ?: -1, count) }
        for (name in context.classes) count = append(classes[name] ?: -1, count)
        for (i in 1 until count) if (candidates[i] < candidates[i - 1]) {
            candidates.sort(0, count)
            break
        }
        return count
    }

    fun match(context: CssElementContext): Int {
        var matched = 0
        for (i in 0 until collect(context)) {
            checkCancellation()
            val position = candidates[i]
            if (rules[position].selector.matches(context)) candidates[matched++] = position
        }
        return matched
    }

    fun sameMatches(positions: IntArray, count: Int): Boolean =
        positions.size == count && (0 until count).all { positions[it] == candidates[it] }

    fun matchedPositions(count: Int): IntArray = candidates.copyOf(count)

    operator fun get(index: Int): Int = candidates[index]
}

private class ChapterStyler(
    private val rules: List<CssRule>,
    private val baseFontSize: Float,
    private val readerStyle: CssReaderStyle?,
    private val index: ChapterDocumentIndex,
    private val popupContext: CssElementContext?,
    private val checkCancellation: () -> Unit,
    private val viewport: CssViewport? = null,
    private val definitionPath: List<Int>? = null,
    private val diagnostics: CssStyleDiagnostics? = null,
    private val runtimeObserver: CssRuntimeObserver? = null,
) {
    private val reading = CssReadingDeclarations.from(readerStyle, disableFixedFrame = diagnostics?.disableFixedFrame == true)
    private val chapterPath = index.chapter.path
    private val ruleIndex = ChapterRuleIndex(rules, checkCancellation)
    private val resourcePaths = index.chapter.resourcePaths
    private val cachedStyles = if (diagnostics == null && runtimeObserver == null && popupContext == null && definitionPath == null) {
        arrayOfNulls<CachedElementStyle>(16)
    } else emptyArray()
    private var footnote = false
    private val hiddenNotes = index.hidden
    private val readerStyles = mutableMapOf<Pair<List<Int>, StyledElementSource>, ReaderStyleEntry>()
    private val counters = mutableMapOf<String, Int>()
    private val excludedPointerPaths = mutableSetOf<List<Int>>()

    fun styleRoot(root: EpubElement, defaults: ComputedCss): StyledElement {
        checkCancellation()
        counters.clear()
        val styled = style(CssElementContext(root, checkCancellation = checkCancellation), emptyList(), defaults)
        if (readerStyle != null && popupContext == null && definitionPath == null &&
            !index.chapter.layoutExtension.isFixedLike &&
            (styled.standaloneOpeningBody(viewport?.size?.height?.toFloat(), checkCancellation) != null ||
                styled.isStandaloneGallery() ||
                viewport != null && styled.documentBody()?.style?.writingMode == CssWritingMode.VerticalRl)) {
            // 只替换根字号，复用已解析的规则重新级联，保留作者字体、固定长度和自然行高。
            val initial = defaults.copy(style = defaults.style.copy(lineHeight = null), lineHeight = null)
            return ChapterStyler(rules, baseFontSize, null, index, null, checkCancellation, viewport,
                diagnostics = diagnostics).styleRoot(root, initial)
        }
        return finishReaderStyle(styled, defaults).also {
            if (excludedPointerPaths.isNotEmpty()) it.excludedPointerPaths = excludedPointerPaths
        }
    }

    private fun finishReaderStyle(styled: StyledElement, defaults: ComputedCss): StyledElement {
        val reader = readerStyle ?: return styled
        val reading = resolveReaderStyle(styled, reader)
        val body = reading.documentBody()
        // 独立简介页只继承阅读字号。作者未声明行高的部分回到字体度量，显式行高继续级联。
        val height = defaults.lineHeight.takeUnless {
            viewport != null && body?.isFullscreenDescription(viewport.size.height.toFloat()) == true
        }
        return resolveReaderLineHeight(reading, height, height, emptyList())
    }

    fun styleFootnote(context: CssElementContext, defaults: ComputedCss, html: EpubElement?): StyledElement {
        footnote = true
        val chain = generateSequence(context) { it.parent }.toList().asReversed()
        val prefixes = mutableListOf<StyledElement>()
        var parent = defaults
        var rootFont: Float? = null
        fun prefix(view: CssElementContext) {
            val path = List(prefixes.size) { 0 }
            val (computed) = computeElement(view, path, parent, rootFont)
            parent = computed
            rootFont = rootFont ?: computed.style.fontSize
            prefixes += StyledElement(view.tag, view.element.attributes, computed.style, emptyList(), sourcePath = path)
        }
        html?.let { prefix(CssElementContext(it)) }
        chain.dropLast(1).forEach { checkCancellation(); prefix(it) }
        var result = style(context, List(prefixes.size) { 0 }, parent, rootFont)
        for (ancestor in prefixes.asReversed()) {
            checkCancellation()
            result = ancestor.copy(children = listOf(result))
        }
        result = finishReaderStyle(result, defaults)
        repeat(prefixes.size) { checkCancellation(); result = result.children.filterIsInstance<StyledElement>().single() }
        return result
    }

    private fun style(
        context: CssElementContext,
        path: List<Int>,
        parent: ComputedCss,
        chapterRootFont: Float? = null,
        countersActive: Boolean = true,
    ): StyledElement {
        val (computed, matched, reused) = computeElement(context, path, parent, chapterRootFont)
        if (!computed.pointerEvents) excludedPointerPaths += path
        val rootFont = chapterRootFont ?: computed.style.fontSize
        val applyCounters = countersActive && computed.style.display != CssDisplay.None && (footnote || path !in hiddenNotes)
        if (applyCounters) applyCounterDeclarations(computed.counterReset, computed.counterIncrement)
        val style = when {
            !footnote && path in hiddenNotes -> computed.style.copy(display = CssDisplay.None)
            reused -> computed.style.copy() // 排版和脚注仍可按节点样式的引用区分来源。
            else -> computed.style
        }
        // 用原始媒体标签完成选择器匹配，仅将静态封面送入图片排版，保留原 DOM 路径。
        context.mediaPoster()?.let { poster ->
            val attributes = context.element.attributes + ("src" to poster)
            return StyledElement("img", attributes, style, emptyList(), sourcePath = path)
        }
        val firstLetterStyle = matched?.get(StyledElementSource.FirstLetter)?.let { rules ->
            val result = CssStyleComputer(rules, computed.style.firstLine ?: computed, rootFont, baseFontSize, checkCancellation).compute()
            rememberReaderInput(path, StyledElementSource.FirstLetter, result, rules)
            result.style.copy(
                hasExplicitFontSize = rules.hasExplicitAuthorWinner(CssProperty.FontSize),
            ).takeIf { rules.hasLocalDeclarations() }
        }
        fun pseudo(source: StyledElementSource): StyledElement? {
            checkCancellation()
            val rules = if (source == StyledElementSource.After && popupContext?.element === context.element) {
                matchRules(popupContext, path)?.get(source)
            } else matched?.get(source)
            if (rules == null) return null
            val result = CssStyleComputer(rules, computed, rootFont, baseFontSize, checkCancellation).compute()
            checkCancellation()
            val content = result.content ?: return null
            if (result.style.display == CssDisplay.None) return null
            if (content.any { it == CssContentPart.OpaqueContent }) return null
            rememberReaderInput(path, source, result, rules)
            if (applyCounters) applyCounterDeclarations(result.counterReset, result.counterIncrement)
            return generated(source, context, content, result.style)
        }
        val children = buildList {
            if (computed.style.display != CssDisplay.None) {
                pseudo(StyledElementSource.Before)?.let(::add)
            }
            addAll(styleChildren(context, path, computed, rootFont, applyCounters))
            if (computed.style.display != CssDisplay.None) {
                pseudo(StyledElementSource.After)?.let(::add)
            }
        }
        checkCancellation()
        val element = StyledElement(context.element.tag, context.element.attributes, style, children, sourcePath = path,
            firstLetterStyle = firstLetterStyle)
        return if (readerStyle == null) element.resolveInlineFlex() else element
    }

    private fun computeElement(
        context: CssElementContext, path: List<Int>, parent: ComputedCss, chapterRootFont: Float?,
    ): ElementStyle {
        checkCancellation()
        val count = ruleIndex.match(context)
        val hints = presentationalHints(context)
        val inline = context.element.attributes["style"]
        val description = context.isDescriptionCandidate()
        val title = reading != null && !index.chapter.layoutExtension.isFixedLike && context.isWrappedTitle()
        val slot = reusableSlot(context, parent, !description && !title && hints.isEmpty() && inline.isNullOrBlank())
        val cached = if (slot >= 0) cachedStyles[slot] else null
        if (cached != null && cached.parent === parent &&
            cached.tag == context.tag && cached.rootFont == chapterRootFont && ruleIndex.sameMatches(cached.positions, count)
        ) {
            checkCancellation()
            cached.winners?.let { readerStyles[path to StyledElementSource.Document] = ReaderStyleEntry(cached.result.computed, it) }
            return cached.result
        }
        val cascade = cascadeFor(context.tag, path, StyledElementSource.Document, title)
        val matched = matchRules(context, path, count, cascade)
        addElementDeclarations(cascade, hints, inline, path)
        val computed = CssStyleComputer(cascade, parent, chapterRootFont, baseFontSize, checkCancellation, description)
            .compute(hasParent = path.isNotEmpty())
        checkCancellation()
        val pseudoLine = matched?.get(null)
        val line = computeFirstLine(cascade, pseudoLine, computed, parent, chapterRootFont)
        val styled = if (line == null) computed else computed.copy(style = computed.style.withFirstLine(line))
        if (slot >= 0 && matched == null && computed.canReuseStyle()) {
            val winners = if (readerStyle != null) cascade.takeReaderWinners() else null
            cachedStyles[slot] = CachedElementStyle(parent, context.tag, chapterRootFont, ruleIndex.matchedPositions(count),
                ElementStyle(computed, null, reused = true), winners)
            winners?.let { readerStyles[path to StyledElementSource.Document] = ReaderStyleEntry(computed, it) }
        } else rememberReaderInput(path, StyledElementSource.Document, styled, cascade)
        if (line != null) {
            val lineCascade = pseudoLine ?: cascade
            if (readerStyle != null) readerStyles.getValue(path to StyledElementSource.Document).firstLineCascade = lineCascade
            else traceStyle(path, null, lineCascade, line.style)
        }
        return ElementStyle(styled, matched)
    }

    private fun addElementDeclarations(cascade: CssCascade, hints: List<CssDeclaration>, inline: String?, path: List<Int>) {
        cascade.add(hints, CssOrigin.Presentation)
        checkCancellation()
        if (!inline.isNullOrBlank()) {
            checkCancellation()
            val declarations = parseCssDeclarations(
                CssCursor(viewport?.resolve(inline, checkCancellation) ?: inline, checkCancellation).withoutComments(), checkCancellation,
                basePath = chapterPath, resourcePaths = resourcePaths,
            )
            checkCancellation()
            cascade.add(declarations, CssOrigin.Inline)
            runtimeObserver?.record(CssRuntimeEvent.Inline(path, declarations.runtimePropertyNames()))
        }
        checkCancellation()
    }

    private fun computeFirstLine(
        cascade: CssCascade, pseudoLine: CssCascade?, computed: ComputedCss, parent: ComputedCss, chapterRootFont: Float?,
    ): ComputedCss? = when {
        pseudoLine != null && computed.style.display != CssDisplay.Inline ->
            CssStyleComputer(pseudoLine, computed, chapterRootFont, baseFontSize, checkCancellation).compute()
        computed.style.display == CssDisplay.Inline -> parent.style.firstLine?.let {
            // 行内作者声明仍以首行使用值为父级重算，不能用首行样式整体盖掉局部字号和颜色。
            CssStyleComputer(cascade, it, chapterRootFont, baseFontSize, checkCancellation).compute()
        }
        else -> null
    }

    /** 导出书常用整段 span 包住逐字加粗的标题或注号。正文里的局部强调仍跟随阅读字号。 */
    private fun CssElementContext.isWrappedTitle(): Boolean {
        if (tag != "span" || siblingCount != 1 || parent == null) return false
        if (parent.tag != "p" && parent.tag !in DESCRIPTION_HEADINGS) return false
        if (parent.element.children.any { it is EpubText && it.text.isNotBlank() }) return false
        var boldRuns = 0
        for (child in element.children) {
            if (child is EpubText && child.text.isBlank()) continue
            if (child !is EpubElement || child.tag != "b" && child.tag != "strong") return false
            boldRuns++
        }
        return boldRuns > 1
    }

    /** 只识别正文顶层的封面、标题和说明组合，避免把普通居中段落当成书籍卡片。 */
    private fun CssElementContext.isDescriptionCandidate(): Boolean {
        if (parent?.tag != "body" || element.children.size < 3 || tag !in DESCRIPTION_CONTAINERS) return false
        val blocks = element.children.filterIsInstance<EpubElement>()
        if (blocks.size < 3) return false
        val first = blocks.first()
        val cover = if (first.tag == "img") first else first.children.filterIsInstance<EpubElement>().singleOrNull()
        return cover?.tag == "img" && (blocks[1].tag == "p" || blocks[1].tag in DESCRIPTION_HEADINGS) &&
            blocks.asSequence().drop(2).any { block -> block.children.any { it is EpubText && it.text.isNotBlank() } }
    }

    private fun reusableSlot(context: CssElementContext, parent: ComputedCss, noLocalInput: Boolean): Int {
        if (cachedStyles.isEmpty() || footnote || !noLocalInput || parent.style.firstLine != null) return -1
        val owner = context.parent ?: return -1
        // 只尝试复用同级重复结构及其子树。固定槽冲突只会引起重新计算。
        if (context.siblingCount <= 1 && cachedStyles[styleSlot(owner.tag)]?.result?.computed !== parent) return -1
        return styleSlot(context.tag)
    }

    private fun styleSlot(tag: String): Int = tag.hashCode() and cachedStyles.lastIndex

    /** 简单横排项复用行内盒。需要独立构流的子树仍由块级弹性布局处理。 */
    private fun StyledElement.resolveInlineFlex(): StyledElement {
        if (!style.isInlineFlex) return this
        if (style.writingMode != CssWritingMode.HorizontalTb || style.position != CssPosition.Static ||
            style.float != CssFloat.None || children.any { !it.isInlineFlexItem() }
        ) return copy(style = style.copy(display = CssDisplay.Flex))
        if (children.singleOrNull() is StyledText) return this
        // 格位由弹性布局分配，子项在原文聚合时不形成独立段落。
        return copy(children = children.map { child ->
            when {
                child !is StyledElement || child.style.isInlineFlex -> child
                child.style.display == CssDisplay.Flex -> child.copy(style = child.style.copy(display = CssDisplay.InlineBlock))
                child.style.display == CssDisplay.Block || child.style.display == CssDisplay.InlineBlock ->
                    child.copy(style = child.style.copy(display = CssDisplay.Inline))
                else -> child
            }
        })
    }

    private fun StyledNode.isInlineFlexItem(direct: Boolean = true): Boolean {
        checkCancellation()
        if (this is StyledText) return true
        if (this !is StyledElement || style.display == CssDisplay.None) return true
        if (style.position != CssPosition.Static || style.float != CssFloat.None ||
            style.writingMode != CssWritingMode.HorizontalTb || style.visibility != CssVisibility.Visible ||
            tag in setOf("br", "ruby", "rt", "rtc", "rp")
        ) return false
        // 内层弹性盒已自底向上检查过，作为一个整体参与外层测量。
        if (style.isInlineFlex) return true
        return when (style.display) {
            CssDisplay.Inline, CssDisplay.InlineBlock -> true
            CssDisplay.Block, CssDisplay.Flex -> direct
            else -> false
        } && children.all { it.isInlineFlexItem(direct = false) }
    }

    private fun rememberReaderInput(
        path: List<Int>, source: StyledElementSource, computed: ComputedCss, cascade: CssCascade,
    ) {
        if (readerStyle != null) readerStyles[path to source] = ReaderStyleEntry(computed, cascade)
        else traceStyle(path, source, cascade, computed.style)
    }

    private fun traceStyle(
        path: List<Int>, source: StyledElementSource?, cascade: CssCascade, computed: CssStyle,
        effective: CssStyle = computed, text: CssReaderTextStyle? = null,
    ) {
        val sink = diagnostics ?: return
        if (sink.matches(path, source)) sink.collect(cascade, computed, effective, readerStyle, text)
    }

    // 级联已计算字号和盒模型，这里只处理阅读模式下的段距、行高与特殊文字列。
    private fun resolveReaderStyle(
        node: StyledElement,
        reader: CssReaderStyle,
        parent: CssReaderScope? = null,
        ownerPath: List<Int> = emptyList(),
    ): StyledElement {
        checkCancellation()
        val path = node.sourcePath ?: ownerPath
        val entry = readerStyles.getValue(path to node.source)
        val scope = if (node.source == StyledElementSource.Document) {
            CssReaderScope(node, entry.computed, entry.winners, parent, reader, checkCancellation)
        } else null
        checkCancellation()
        val text = scope?.textStyle(node.children) ?: checkNotNull(parent).generatedStyle(entry.computed, checkNotNull(entry.cascade))
        checkCancellation()
        entry.text = text
        val children = if (scope == null) node.children else node.children.map { child ->
            checkCancellation()
            if (child is StyledElement) resolveReaderStyle(child, reader, scope, path) else child
        }
        checkCancellation()
        val style = when {
            !footnote && path in hiddenNotes -> text.style.copy(display = CssDisplay.None)
            node.tag == "body" && text.style.display == CssDisplay.Block && isDescriptionPage(children) ->
                text.style.withoutFixedPagePadding()
            else -> text.style
        }
        return node.copy(style = style, children = children).resolveInlineFlex()
    }

    private fun isDescriptionPage(children: List<StyledNode>): Boolean {
        val only = children.singleOrNull { it.hasContent() } as? StyledElement ?: return false
        val path = only.sourcePath ?: return false
        return readerStyles[path to only.source]?.computed?.descriptionFrame == true
    }

    /** 独立简介页沿用阅读器的上下留白，保留作者按页面比例设置的内边距。 */
    private fun CssStyle.withoutFixedPagePadding(): CssStyle {
        fun CssLength.pageInset() = if (unit == CssLengthUnit.Px && calculation == null) CssLength(0f) else this
        return copy(padding = padding.copy(top = padding.top.pageInset(), bottom = padding.bottom.pageInset()))
    }

    // 阅读行高作用于当前文本块和其中的行内内容。独立块按作者继承值评估自己的阅读覆盖。
    private fun resolveReaderLineHeight(
        node: StyledElement,
        authoredParent: CssLineHeight?,
        usedParent: CssLineHeight?,
        ownerPath: List<Int>,
        parentLine: ComputedCss? = null,
    ): StyledElement {
        checkCancellation()
        val path = node.sourcePath ?: ownerPath
        val entry = readerStyles[path to node.source]
        val text = entry?.text
        val local = text?.localLineHeight
        val authored = if (local == null) authoredParent else local.value
        val used = when {
            text?.overrideHeight != null -> text.overrideHeight
            local == null && node.inheritsInlineLineHeight() -> usedParent
            else -> authored
        }
        val pixels = used?.resolve(node.style.fontSize)
        val factor = used?.multiplier
        val normal = if (pixels == node.style.lineHeight && factor == node.style.unitlessLineHeight) node.style
            else node.style.copy(lineHeight = pixels, unitlessLineHeight = factor)
        val line = if (normal.firstLine == null) null else readerFirstLine(path, normal, used, parentLine)
        val style = if (line == null) normal else normal.withFirstLine(line)
        var childrenChanged = false
        val children = node.children.map { child ->
            checkCancellation()
            val resolved = if (child is StyledElement) resolveReaderLineHeight(child, authored, used, path, line) else child
            if (resolved !== child) childrenChanged = true
            resolved
        }
        checkCancellation()
        val letter = node.firstLetterStyle?.let { current ->
            val cascade = readerStyles[path to StyledElementSource.FirstLetter]?.cascade
            if (line != null && cascade != null) return@let readerLineChild(cascade, line).style
                .copy(hasExplicitFontSize = current.hasExplicitFontSize)
            val declaration = cascade?.winner(CssProperty.LineHeight)
            if (declaration == null || declaration.inherits(CssProperty.LineHeight)) {
                current.copy(lineHeight = used?.resolve(current.fontSize))
            } else current
        }
        if (diagnostics != null && entry != null) {
            traceStyle(path, node.source, checkNotNull(entry.cascade), entry.computed.style, style, text)
            if (node.source == StyledElementSource.Document) {
                if (line != null) entry.firstLineCascade?.let { traceStyle(path, null, it, line.style) }
                if (letter != null) readerStyles[path to StyledElementSource.FirstLetter]?.let {
                    traceStyle(path, StyledElementSource.FirstLetter, checkNotNull(it.cascade), it.computed.style, letter)
                }
            }
        }
        if (!childrenChanged && style === node.style && letter == node.firstLetterStyle) return node
        return node.copy(style = style, children = if (childrenChanged) children else node.children,
            firstLetterStyle = letter)
    }

    /** 读者字号及行高确定后才重算首行的相对值，显式行内声明继续逐层覆盖。 */
    private fun readerFirstLine(
        path: List<Int>, style: CssStyle, used: CssLineHeight?, parent: ComputedCss?,
    ): ComputedCss? {
        val entry = readerStyles[path to StyledElementSource.Document] ?: return null
        val rules = entry.firstLineCascade ?: return null
        val base = if (style.display == CssDisplay.Inline && parent != null) parent
            else entry.computed.copy(style = style, lineHeight = used)
        return readerLineChild(rules, base)
    }

    private fun readerLineChild(cascade: CssCascade, parent: ComputedCss): ComputedCss {
        val rootFont = readerStyles[emptyList<Int>() to StyledElementSource.Document]?.computed?.style?.fontSize
        return CssStyleComputer(cascade, parent, rootFont, baseFontSize, checkCancellation).compute()
    }

    private fun cascadeFor(tag: String, path: List<Int>, source: StyledElementSource?, title: Boolean = false) = CssCascade(reading, tag,
        preserveTitleSize = title,
        trace = diagnostics?.matches(path, source) == true ||
            source == StyledElementSource.Document && diagnostics?.matches(path, null) == true)

    /** 文档规则直接进入正文级联。只有实际命中伪元素时才分配额外的表。 */
    private fun matchRules(
        context: CssElementContext, path: List<Int>, count: Int = ruleIndex.match(context), document: CssCascade? = null,
    ): Map<StyledElementSource?, CssCascade>? {
        var pseudos: MutableMap<StyledElementSource?, CssCascade>? = null
        for (i in 0 until count) {
            checkCancellation()
            val rulePosition = ruleIndex[i]
            val rule = rules[rulePosition]
            if (runtimeObserver != null && rule.origin == CssOrigin.Author) runtimeObserver.matched(rulePosition - UA_RULES.size, path)
            val source = rule.selector.source
            val cascade = if (source == StyledElementSource.Document) document ?: continue else {
                val matched = pseudos ?: mutableMapOf<StyledElementSource?, CssCascade>().also { pseudos = it }
                matched.getOrPut(source) { cascadeFor(context.tag, path, source) }
            }
            cascade.add(rule.declarations, rule.origin, rule.selector.specificity, rule.selector.locallyScoped)
        }
        return pseudos
    }

    private fun styleChildren(
        context: CssElementContext,
        path: List<Int>,
        parent: ComputedCss,
        rootFont: Float,
        countersActive: Boolean,
    ): List<StyledNode> {
        val raw = context.element.children
        val siblingCount = raw.count {
            checkCancellation()
            it is EpubElement
        }
        checkCancellation()
        var previous: CssElementContext? = null
        // 弹窗只计算定义路径和定义子树，保留真实兄弟上下文供相邻选择器和序号选择器使用。
        val target = definitionPath?.getOrNull(path.size)
        if (target != null) {
            for (index in 0 until target) {
                checkCancellation()
                val sibling = raw[index] as? EpubElement ?: continue
                previous = CssElementContext(sibling, context, previous, siblingCount)
            }
            val child = raw[target] as EpubElement
            val selected = CssElementContext(child, context, previous, siblingCount)
            return listOf(style(selected, path + target, parent, rootFont, countersActive))
        }
        return raw.mapIndexed { index, child ->
            checkCancellation()
            val childPath = path + index
            when (child) {
                is EpubText -> {
                    if (!parent.pointerEvents) excludedPointerPaths += childPath
                    StyledText(child.text, childPath)
                }
                is EpubElement -> {
                    val childContext = CssElementContext(child, context, previous, siblingCount)
                    previous = childContext
                    style(childContext, childPath, parent, rootFont, countersActive)
                }
            }
        }
    }

    private fun generated(
        source: StyledElementSource,
        context: CssElementContext,
        content: List<CssContentPart>,
        style: CssStyle,
    ): StyledElement? {
        checkCancellation()
        val resolvesPopupQuotes = source == StyledElementSource.After && popupContext?.element === context.element
        val quoteDepth = if (resolvesPopupQuotes) 0 else quoteAncestorDepth(context)
        val text = buildString {
            for (part in content) {
                checkCancellation()
                append(when (part) {
                    is CssContentPart.Image -> return StyledElement(
                        "img", mapOf("src" to part.src), style, emptyList(), source = source,
                    )
                    is CssContentPart.Text -> part.text
                    is CssContentPart.Attribute -> context.element.attributes[part.name].orEmpty()
                    is CssContentPart.Counter -> cssCounterText(
                        counters[part.name] ?: 0,
                        part.style ?: "decimal",
                    )
                    is CssContentPart.Counters -> cssCounterText(
                        counters[part.name] ?: 0,
                        part.style ?: "decimal",
                    )
                    is CssContentPart.Quote -> {
                        when (part.token) {
                            CssQuoteToken.Open -> cssQuotePairAt(style.quotes, quoteDepth).open
                            CssQuoteToken.Close -> cssQuotePairAt(style.quotes, quoteDepth).close
                            CssQuoteToken.NoOpen, CssQuoteToken.NoClose -> ""
                        }
                    }
                    CssContentPart.OpaqueContent -> return null
                })
            }
        }
        checkCancellation()
        val tag = if (source == StyledElementSource.Before) "::before" else "::after"
        return StyledElement(tag, emptyMap(), style, listOf(StyledText(text)), source = source)
    }

    private fun applyCounterDeclarations(reset: String?, increment: String?) {
        fun apply(raw: String?, resetValue: Boolean) {
            if (raw.isNullOrEmpty()) return
            val tokens = raw.split(Regex("\\s+"))
            var index = 0
            while (index < tokens.size) {
                val name = tokens[index]
                if (name.isEmpty() || name == "none") {
                    index++
                    continue
                }
                var amount = if (resetValue) 0 else 1
                if (index + 1 < tokens.size) {
                    tokens[index + 1].toIntOrNull()?.let { amount = it; index++ }
                }
                counters[name] = if (resetValue) amount else (counters[name] ?: 0) + amount
                index++
            }
        }

        apply(reset, resetValue = true)
        apply(increment, resetValue = false)
    }

    private fun quoteAncestorDepth(context: CssElementContext): Int {
        var depth = 0
        var ancestor = context.parent
        while (ancestor != null) {
            checkCancellation()
            if (ancestor.tag == "q") depth++
            ancestor = ancestor.parent
        }
        return depth
    }

    private class ReaderStyleEntry(val computed: ComputedCss, val winners: CssReaderWinners) {
        val cascade: CssCascade? get() = winners as? CssCascade
        var firstLineCascade: CssCascade? = null
        var text: CssReaderTextStyle? = null
    }

    private data class ElementStyle(
        val computed: ComputedCss, val matched: Map<StyledElementSource?, CssCascade>?, val reused: Boolean = false,
    )

    private class CachedElementStyle(
        val parent: ComputedCss, val tag: String, val rootFont: Float?, val positions: IntArray,
        val result: ElementStyle, val winners: CssReaderWinners?,
    )
}

private fun ComputedCss.canReuseStyle(): Boolean =
    content == null && counterReset == null && counterIncrement == null && style.components.text.fill?.scope == null

private fun StyledElement.inheritsInlineLineHeight(): Boolean = source != StyledElementSource.Document ||
    style.display == CssDisplay.Inline || style.display == CssDisplay.InlineBlock

private fun CssElementContext.mediaPoster(): String? = when (tag) {
    "video" -> element.attributes["poster"]
    "audio" -> element.attributes["placeholder"]?.takeIf { "duokan-audio" in classes }
    else -> null
}?.cssTrim()?.takeIf { it.isNotEmpty() }

private val SIZE_ATTRIBUTES = setOf("img", "image", "svg", "video", "canvas", "object", "embed", "iframe", "input", "table", "td", "th")
private val ALIGN_ATTRIBUTES = setOf("p", "div", "table", "td", "th", "h1", "h2", "h3", "h4", "h5", "h6")

private fun presentationalHints(context: CssElementContext): List<CssDeclaration> = buildList {
    val attributes = context.element.attributes
    attributes["dir"]?.lowercase()?.let(::cssDirection)?.let { add(CssDeclaration(CssProperty.Direction, it)) }
    if (context.tag == "video") add(CssDeclaration(CssProperty.ObjectFit, CssObjectFit.Contain))
    if (context.tag in ALIGN_ATTRIBUTES) {
        attributes["align"]?.lowercase()?.let(::cssTextAlign)?.let { add(CssDeclaration(CssProperty.TextAlign, it)) }
    }
    if (context.tag == "table" || context.tag == "td" || context.tag == "th") {
        addTableBorderHints(context)
    }
    if (context.tag == "table") {
        // HTML 间距属于表现提示，作者的 border-spacing（包含显式零）优先。
        val raw = attributes["cellspacing"]?.cssTrim()?.lowercase()?.removeSuffix("px")
        val spacing = raw?.takeIf(CSS_NUMBER::matches)?.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }
        if (spacing != null) {
            val length = CssMeasure(spacing, CssUnit.Px)
            add(CssDeclaration(CssProperty.BorderSpacing, CssBorderSpacingSpec(length, length)))
        }
    }
    if (context.tag in SIZE_ATTRIBUTES) {
        for ((name, property) in listOf("width" to CssProperty.Width, "height" to CssProperty.Height)) {
            val raw = attributes[name]?.cssTrim()?.lowercase() ?: continue
            val size = cssMeasure(raw)?.takeIf { it.value >= 0f } ?: raw.toIntOrNull()?.takeIf { it >= 0 }
                ?.let { CssMeasure(it.toFloat(), CssUnit.Px) }
            if (size != null) add(CssDeclaration(property, size))
        }
    }
}

/** HTML border 指定外框宽度，最近一层表格的单元格只取一像素。作者可逐边覆盖。 */
private fun MutableList<CssDeclaration>.addTableBorderHints(context: CssElementContext) {
    val table = generateSequence(context) { it.parent }.firstOrNull { it.tag == "table" } ?: return
    val raw = table.element.attributes["border"] ?: return
    val width = raw.cssTrim().removePrefix("+").takeWhile { it in '0'..'9' }.toIntOrNull() ?: 1
    if (width == 0) return
    val frame = table === context
    val length = CssMeasure(if (frame) width.toFloat() else 1f, CssUnit.Px)
    val style = if (frame) CssBorderStyle.Outset else CssBorderStyle.Inset
    for (side in BORDER_WIDTHS) add(CssDeclaration(side, length))
    for (side in BORDER_STYLES) add(CssDeclaration(side, style))
}
