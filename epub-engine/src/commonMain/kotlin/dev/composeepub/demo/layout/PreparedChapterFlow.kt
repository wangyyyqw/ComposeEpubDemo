package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextLayoutResult
import dev.composeepub.demo.css.CssBackgroundSize
import dev.composeepub.demo.css.CssBoxDecorationBreak
import dev.composeepub.demo.css.CssClear
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssMixBlendMode
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssTextEmphasisStyle
import dev.composeepub.demo.css.CssVerticalAlign
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.canGrowForReaderText
import dev.composeepub.demo.css.documentBody
import dev.composeepub.demo.css.isPercentBased
import dev.composeepub.demo.css.isRubyAnnotation
import dev.composeepub.demo.position.ChapterTextCoordinates

internal enum class ChapterFitPolicy(val tolerance: Float) {
    Pending(0f), NormalTolerance2(2f), CloneStrict0(0f), FloatStrict0(0f), NestedStrict0(0f),
}

/** 只估算调用期准备队列持有的引用及共享布局/位图，不是 RSS 或内存硬上限。 */
internal data class PreparedFlowUsage(
    val policy: ChapterFitPolicy,
    val queuedEvents: Int,
    val estimatedBytes: Long,
    val peakQueuedEvents: Int,
    val peakEstimatedBytes: Long,
    val retainedContainers: Int,
    val clonedContainers: Int,
)

internal class PreparedBox(
    val node: StyledElement,
    val band: PageBand,
    val insetTop: Float,
    val insetBottom: Float,
    private val heightResolver: (Float, Boolean) -> Float,
    val promoted: Boolean,
    val marginTop: Float,
    val marginBottom: Float,
    initialHasBlockChild: Boolean = false,
) {
    var clearBeforeText = CssClear.None
    var lastListItem: StyledElement? = null
    var lastItemMargin = 0f
    var hasBlockChild = initialHasBlockChild
    var hasPromotedChild = false
    var lastContent: PreparedContent? = null
    var hasContent = false
    var hasFlowText = false
    var atomicBreaks = false
    var verticalEvents = 0
    val hasEmptyExtent get() = insetTop + insetBottom + resolveHeight(0f) > 0f
    val needsCapture get() = insetTop > 0f || insetBottom > 0f || node.style.height != null ||
        node.style.minHeight != null || node.style.maxHeight != null || node.style.breakInsideAvoid ||
        node.style.clonesDecoration()
    val retains get() = node.retainsFlowRole(promoted || hasPromotedChild)

    fun resolveHeight(measured: Float): Float {
        // 关闭盒后才确认：单个竖排事件已按声明高度选列，重排列后不再补回旧列长。
        val verticalHeightResolved = verticalEvents == 1 && !hasBlockChild && (lastContent as? PreparedVertical)?.owner === this
        val height = heightResolver(measured, verticalHeightResolved)
        val style = node.style
        // 仅普通文字框随阅读样式增高；含块子节点的版面容器保留作者声明高度。
        if (!hasFlowText || hasBlockChild || height >= measured || !style.canGrowForReaderText) return height
        return if (style.display == CssDisplay.Block || style.display == CssDisplay.ListItem) measured else height
    }
}

/** 身份由正式构流关闭的真实块产生，不能以 DOM 边框扫描代替。 */
internal class RetainedContainer(val top: Float, val bottom: Float, val clone: Boolean)

internal sealed interface PreparedEvent {
    fun consume(pages: PageComposer)
}

internal sealed class PreparedContent : PreparedEvent {
    val endings = mutableListOf<PreparedBox>()
}

internal class PreparedLine(val measured: MeasuredLine, val left: Float) : PreparedContent() {
    override fun consume(pages: PageComposer) = pages.line(measured, left, endings)
}

internal class PreparedParagraph(
    val paragraph: InlineParagraph,
    val css: CssStyle,
    val box: FlowBox,
    val lines: List<MeasuredLine>,
    val measureFrom: (Int, Float) -> List<MeasuredLine>,
) : PreparedContent() {
    /** 完整捕获后确认的定高叶段落，换行占位和正文溢出分别决定是否整块放置。 */
    var declaredHeightBox: PreparedBox? = null

    override fun consume(pages: PageComposer) = pages.paragraph(this, endings)
}

internal class PreparedVertical(
    val measured: MeasuredVerticalParagraph,
    val box: FlowBox,
    val specifiedHeight: Float?,
    val owner: PreparedBox,
) : PreparedContent() {
    override fun consume(pages: PageComposer) = pages.vertical(measured, box, specifiedHeight, endings)
}

internal class PreparedImage(
    val node: StyledElement, val image: ResolvedImage, val box: FlowBox, val layoutWidth: Float,
) : PreparedContent() {
    override fun consume(pages: PageComposer) = pages.image(node, image, box, layoutWidth, endings)
}

internal class PreparedFloatImage(
    val node: StyledElement,
    val image: ResolvedImage,
    val box: FlowBox,
    val sourceText: String,
    val inlineAnchor: Int? = null,
) : PreparedContent() {
    override fun consume(pages: PageComposer) = pages.floatImage(this)
}

internal class PreparedFloatBox(
    val node: StyledElement,
    val paragraph: PreparedParagraph?,
    val containingBox: FlowBox,
    val contentSize: Size,
    val blockPages: List<ReaderPage> = emptyList(),
) : PreparedContent() {
    override fun consume(pages: PageComposer) = pages.floatBox(this)
}

internal class PreparedDropCap(val layout: DropCapLayout, val box: FlowBox) : PreparedContent() {
    override fun consume(pages: PageComposer) = pages.dropCap(layout, box, endings)
}

internal class PreparedTable(val table: MeasuredTable, val box: FlowBox) : PreparedContent() {
    override fun consume(pages: PageComposer) = pages.table(table, box, endings)
}

internal class PreparedMulticol(val multicol: MeasuredMulticol, val box: FlowBox) : PreparedContent() {
    override fun consume(pages: PageComposer) = pages.multicol(multicol, box, endings)
}

internal class PreparedGallery(val gallery: ReaderGallery) : PreparedContent() {
    override fun consume(pages: PageComposer) = pages.gallery(gallery, endings)
}

private class PreparedBegin(val box: PreparedBox) : PreparedEvent {
    override fun consume(pages: PageComposer) = pages.beginBlock(box)
}

private class PreparedEnd(val box: PreparedBox) : PreparedContent() {
    override fun consume(pages: PageComposer) = pages.endBlock(box, endings)
}

private class PreparedMargin(val value: Float) : PreparedEvent {
    override fun consume(pages: PageComposer) = pages.margin(value)
}

private class PreparedBreak : PreparedEvent {
    override fun consume(pages: PageComposer) = pages.breakPage(forced = true)
}

private class PreparedClear(val clear: CssClear) : PreparedEvent {
    override fun consume(pages: PageComposer) = pages.clearFloat(clear)
}

private class PreparedGroup(
    val events: List<PreparedEvent>, val avoid: Boolean, val keepAfter: Boolean, val figure: Boolean,
) : PreparedEvent {
    // 去掉 figure 自身的起止盒和外边距，只对普通流中的相邻插图做前瞻。
    val children = if (figure && !avoid && events[1] is PreparedBegin) events.subList(2, events.size - 2) else emptyList()
    val caption = if (children.size > 5) textBlock(children.takeLast(5))?.takeIf { it.isShortCaption() } else null
    val needsNext get() = keepAfter || caption != null
    var captionPairHeight = 0f
    var captionMargin: Float? = null

    override fun consume(pages: PageComposer) {
        // figure才是冻结整组；普通div的avoid不能包住竖排拆列后再试排搬页。
        val vertical = pages.publicationSpecialAxis && events.any(::containsVertical)
        if (pages.publicationSpecialAxis && figure) pages.publicationGroup(events.publicationExtent())
        pages.keepTogether(avoid && !(pages.publicationSpecialAxis && (vertical || figure))) {
            events.forEachIndexed { index, event ->
                if (event === caption?.paragraph && captionPairHeight > 0f) pages.publicationGroup(captionPairHeight, captionMargin)
                keepWithNext(events.subList(index, events.size), pages, complete = true)
                event.consume(pages)
            }
        }
    }
}

private fun containsVertical(event: PreparedEvent): Boolean = event is PreparedVertical ||
    event is PreparedGroup && event.events.any(::containsVertical)

/** 组首检查使用原测量占高；不以试拆后的页数倒推figure身份。 */
private fun List<PreparedEvent>.publicationExtent(): Float {
    val natural = sumOf { event ->
        when (event) {
            is PreparedGroup -> event.events.publicationExtent()
            is PreparedBegin -> event.box.insetTop
            is PreparedEnd -> event.box.insetBottom + if (!event.box.hasContent) event.box.resolveHeight(0f) else 0f
            is PreparedMargin -> event.value
            is PreparedParagraph -> event.lines.sumOf { it.box.height.toDouble() }.toFloat()
            is PreparedLine -> event.measured.box.height
            is PreparedVertical -> maxOf(event.measured.publicationInitialColumns.maxOfOrNull { it.line.rect.height } ?: 0f,
                event.specifiedHeight ?: 0f)
            is PreparedImage -> event.image.size.height
            is PreparedGallery -> event.gallery.rect.height
            else -> 0f
        }.toDouble()
    }.toFloat()
    val box = filterIsInstance<PreparedBegin>().firstOrNull()?.box ?: return natural
    val content = (natural - box.insetTop - box.insetBottom - box.marginTop - box.marginBottom).coerceAtLeast(0f)
    // 原测量组占高必须消费真实作者height/min/max，不能只把文字自然行高相加。
    return natural + box.resolveHeight(content) - content
}

internal data class PreparedTextBlock(val box: PreparedBox, val paragraph: PreparedParagraph) {
    val height get() = box.insetTop + box.resolveHeight(paragraph.lines.sumOf { it.box.height.toDouble() }.toFloat()) + box.insetBottom
}

/** 仅匹配真实构流产生的普通横排文字叶块，不猜测容器、浮动或表格的首片。 */
private fun textBlock(events: List<PreparedEvent>): PreparedTextBlock? {
    if (events.size != 5 || events[0] !is PreparedMargin || events[4] !is PreparedMargin) return null
    val box = (events[1] as? PreparedBegin)?.box ?: return null
    val paragraph = events[2] as? PreparedParagraph ?: return null
    if ((events[3] as? PreparedEnd)?.box !== box || box.hasBlockChild ||
        box.node.style.writingMode != CssWritingMode.HorizontalTb || box.node.style.float != CssFloat.None ||
        box.node.style.position != CssPosition.Static || box.node.style.display != CssDisplay.Block
    ) return null
    return PreparedTextBlock(box, paragraph)
}

private fun PreparedTextBlock.isShortCaption(): Boolean {
    if (box.node.tag != "figcaption" || paragraph.css.textAlign != CssTextAlign.Center ||
        paragraph.lines.size !in 1..2) return false
    val text = paragraph.paragraph.text
    return text.trim().length in 1..40 && '\uFFFC' !in text
}

/** 与后图同页时只预留图框及折叠边距，后图的图注仍独立分页。 */
private fun PreparedGroup.captionPairExtent(current: PreparedGroup): Float {
    val caption = current.caption ?: return 0f
    if (children.isEmpty()) return 0f
    val container = (events[1] as PreparedBegin).box
    // 显式高度的图片在准备阶段会被捕获为独立组，自动高度图片直接处于容器内。
    val first = (children.first() as? PreparedGroup)?.events ?: children
    val image = (first.getOrNull(1) as? PreparedBegin)?.box ?: return 0f
    val content = first.getOrNull(2) as? PreparedImage ?: return 0f
    val bottom = (current.events.last() as PreparedMargin).value
    val gap = maxOf(0f, bottom, caption.box.marginBottom, container.marginTop, image.marginTop) +
        minOf(0f, bottom, caption.box.marginBottom, container.marginTop, image.marginTop)
    return caption.box.marginTop + caption.height + gap + container.insetTop +
        image.insetTop + content.image.size.height + image.insetBottom
}

/** 最多保留当前叶块与后继叶块，等后继的闭合边界确认单行尾部占高。 */
private fun keepWithNext(events: List<PreparedEvent>, pages: PageComposer, complete: Boolean): Boolean {
    val current = (events.firstOrNull() as? PreparedGroup)?.takeIf { it.needsNext } ?: return true
    val following = events.getOrNull(1) ?: return complete
    if (current.caption != null && following is PreparedGroup && !pages.publicationSpecialAxis) {
        current.captionPairHeight = following.captionPairExtent(current)
    }
    val block = textBlock(current.events) ?: current.caption?.takeIf { pages.floatPagination } ?: return true
    val next: PreparedTextBlock
    val after: Int
    if (following is PreparedGroup) {
        next = textBlock(following.events) ?: return true
        after = 2
    } else {
        val types = listOf(PreparedMargin::class, PreparedBegin::class, PreparedParagraph::class, PreparedEnd::class, PreparedMargin::class)
        for (index in types.indices) {
            val event = events.getOrNull(index + 1) ?: return complete
            if (event::class != types[index]) return true
        }
        next = textBlock(events.subList(1, 6)) ?: return true
        after = 6
    }
    val boundary = events.getOrNull(after)
    if (boundary == null && !complete) return false
    val trailing = if (boundary == null || boundary is PreparedEnd) next.box.marginBottom else 0f
    if (block === current.caption) {
        // 浮动章节的短图注跟随后段首行。换页保留图注自身的上距，不带走整幅前图。
        val bottom = (current.events.last() as PreparedMargin).value
        val gap = maxOf(0f, bottom, block.box.marginBottom, next.box.marginTop) +
            minOf(0f, bottom, block.box.marginBottom, next.box.marginTop)
        val first = if (next.paragraph.lines.size == 1) next.height + trailing
            else next.box.insetTop + next.paragraph.lines.first().box.height
        current.captionPairHeight = block.box.marginTop + block.height + gap + first
        current.captionMargin = block.box.marginTop
    } else pages.keepWithNext(block, next, trailing)
    return true
}

/** 普通块立即消费；未决政策、装饰块及 avoid 只暂存正式测量结果，试排不再次加载资源。 */
internal class PreparedChapterFlow(
    root: StyledElement,
    private val pages: PageComposer,
    private val checkCancellation: () -> Unit,
    private val observer: ((PreparedFlowUsage) -> Unit)?,
    initialOffset: Int = 0,
    private val layoutContract: ChapterLayoutContract = ChapterLayoutContract.RawViewport,
    strictHeight: Boolean = false,
    val coordinates: Lazy<ChapterTextCoordinates>? = null,
) {
    private val soleBodyChild = root.documentBody()?.children?.asSequence()
        ?.filterNot { it is StyledText && it.text.isBlank() }?.singleOrNull() as? StyledElement
    private val verticalBody = layoutContract == ChapterLayoutContract.FrozenPublication &&
        root.documentBody()?.style?.writingMode == CssWritingMode.VerticalRl
    private val preflight = inspectFlow(root, checkCancellation)
    private val floatFlow = root.hasFloatFlow(checkCancellation)
    // 子页会整体嵌入格位，不能把普通章节的两像素容差带到外部边框。
    private val normalPolicy = if (strictHeight) ChapterFitPolicy.NestedStrict0 else ChapterFitPolicy.NormalTolerance2
    // 冻结浮动分页整章按完整行盒判定页底，清除浮动后也不使用普通章节的两像素余量。
    private var policy = when {
        layoutContract == ChapterLayoutContract.FrozenPublication && preflight.maySpecialAxis -> ChapterFitPolicy.Pending
        floatFlow -> ChapterFitPolicy.FloatStrict0
        preflight.mayClone -> ChapterFitPolicy.Pending
        else -> normalPolicy
    }
    private val pending = ArrayDeque<PreparedEvent>()
    private val captures = mutableListOf<MutableList<PreparedEvent>>()
    private val boxes = mutableListOf<PreparedBox>()
    private val meter = PreparedReferenceMeter()
    private var retained = 0
    private var cloned = 0
    private var actualSpecialAxis = false
    private val retainedBands = mutableListOf<PageBand>()
    var offset = initialOffset
        private set

    init {
        if (policy != ChapterFitPolicy.Pending) pages.setFitPolicy(policy)
    }

    suspend fun block(box: PreparedBox, content: suspend () -> Unit) {
        val capture = box.needsCapture || box.node.style.breakAfterAvoid ||
            layoutContract == ChapterLayoutContract.FrozenPublication && box.node.tag == "figure"
        if (capture) captures.add(mutableListOf())
        boxes += box
        emit(PreparedMargin(box.marginTop))
        val clear = box.node.style.clear
        if (clear != CssClear.None) {
            if (box.node.children.any { it is StyledElement && isParagraphFloat(it) }) box.clearBeforeText = clear
            else emit(PreparedClear(clear))
        }
        emit(PreparedBegin(box))
        content()
        checkCancellation()
        closeBox(box)
        val end = PreparedEnd(box)
        if (!box.hasContent && box.hasEmptyExtent) {
            if (box.node.style.hasSpecialAxis()) actualSpecialAxis = true
            for (parent in boxes.dropLast(1)) parent.lastContent = end
        }
        emit(end)
        emit(PreparedMargin(bottomMargin(box)))
        boxes.removeAt(boxes.lastIndex)
        if (box.hasContent || box.hasEmptyExtent) boxes.lastOrNull()?.let { parent ->
            parent.hasBlockChild = true
            parent.hasContent = true
            if (box.promoted) parent.hasPromotedChild = true
        }
        if (capture) {
            val events = captures.removeAt(captures.lastIndex)
            if (box.node === soleBodyChild) box.band.pageBackgroundCandidate = isPageBackground(box, events)
            markDeclaredParagraph(box, events)
            emit(PreparedGroup(events, box.node.style.breakInsideAvoid, box.node.style.breakAfterAvoid,
                layoutContract == ChapterLayoutContract.FrozenPublication && box.node.tag == "figure"))
        }
    }

    // 末项下距归入列表外距后才参与兄弟折叠。
    private fun bottomMargin(box: PreparedBox): Float {
        val parent = boxes.getOrNull(boxes.lastIndex - 1)
        if (box.node.tag == "li" && parent != null && parent.lastListItem === box.node) {
            parent.lastItemMargin = box.marginBottom
            return 0f
        }
        return box.marginBottom + box.lastItemMargin
    }

    /** 独立背景必须只有一个排版块，实际是否占满版心由分页后的边框盒决定。 */
    private fun isPageBackground(box: PreparedBox, events: List<PreparedEvent>): Boolean {
        val style = box.node.style
        if (style.height == null || style.backgroundImageUrl == null || style.backgroundSize != CssBackgroundSize.Cover ||
            style.float != CssFloat.None || style.position == CssPosition.Absolute || style.position == CssPosition.Fixed ||
            style.hasBorderRadius || style.transforms.isNotEmpty() || style.clipPath != null || style.hasDeclaredBleed ||
            box.marginTop != 0f || box.marginBottom != 0f || box.hasBlockChild
        ) return false
        if (events.size != 5 || events[1] !is PreparedBegin || events[3] !is PreparedEnd) return false
        return when (events[2]) {
            is PreparedParagraph -> true
            is PreparedTable -> style.display == CssDisplay.Flex
            else -> false
        }
    }

    private fun markDeclaredParagraph(box: PreparedBox, events: List<PreparedEvent>) {
        val style = box.node.style
        if (style.height == null && style.maxHeight == null) return
        if (box.hasBlockChild || box.promoted || box.node.source != StyledElementSource.Document ||
            box.node.tag in setOf("html", "body") || style.display != CssDisplay.Block
        ) return
        if (events.size != 5 || events[0] !is PreparedMargin ||
            (events[1] as? PreparedBegin)?.box !== box ||
            (events[3] as? PreparedEnd)?.box !== box || events[4] !is PreparedMargin
        ) return
        val paragraph = events[2] as? PreparedParagraph ?: return
        // 只认最终布局中的硬换行。行内图片和行内盒带有对象占位符，不能当作空行。
        val text = paragraph.paragraph.text
        if (style.height != null && !style.height.isPercentBased() && style.writingMode == CssWritingMode.HorizontalTb &&
            style.float == CssFloat.None && (style.position == CssPosition.Static || style.position == CssPosition.Relative) &&
            text.isNotEmpty() && text.all { it == '\n' }
        ) {
            box.atomicBreaks = true
            paragraph.declaredHeightBox = box
            return
        }
        if (!style.isPlainHeightTextFlow()) return
        // 不把祖先高度、特殊排版或合成组的语义扩入这个叶段落分支。
        if (boxes.any {
                val parent = it.node.style
                parent.display != CssDisplay.Block || !parent.isPlainHeightTextFlow() || parent.height != null ||
                    parent.minHeight != null || parent.maxHeight != null
            }
        ) return
        if (paragraph.paragraph.images.isNotEmpty() || paragraph.paragraph.rubies.isNotEmpty() ||
            paragraph.paragraph.sourceMarkers.any { it.kind != ReaderSourceMarkerKind.HardBreak } ||
            !hasOnlyPlainText(box.node)
        ) return
        paragraph.declaredHeightBox = box
    }

    private fun hasOnlyPlainText(node: StyledElement): Boolean = node.children.all { child ->
        checkCancellation()
        when (child) {
            is StyledText -> true
            is StyledElement -> child.source == StyledElementSource.Document &&
                child.style.display == CssDisplay.Inline && child.style.isPlainHeightTextFlow() &&
                child.tag !in setOf("img", "svg", "image", "object", "ruby", "rt", "rtc", "rp") &&
                hasOnlyPlainText(child)
        }
    }

    private fun closeBox(box: PreparedBox) {
        box.lastContent?.endings?.add(box)
        if (!box.hasBlockChild || !box.retains) return
        val clone = box.node.style.clonesDecoration()
        box.band.container = RetainedContainer(box.insetTop, box.insetBottom, clone)
        if (layoutContract == ChapterLayoutContract.FrozenPublication && preflight.maySpecialAxis) retainedBands += box.band
        if (box.node.style.hasSpecialAxis()) actualSpecialAxis = true
        retained++
        if (clone) {
            cloned++
            if (policy == ChapterFitPolicy.Pending && preflight.horizontal &&
                !(layoutContract == ChapterLayoutContract.FrozenPublication && preflight.maySpecialAxis)
            ) decide(ChapterFitPolicy.CloneStrict0)
        }
    }

    fun line(line: MeasuredLine, left: Float) {
        offset = line.line.endOffset
        emitContent(PreparedLine(line, left))
    }

    suspend fun paragraph(
        paragraph: InlineParagraph,
        css: CssStyle,
        box: FlowBox,
        lines: List<MeasuredLine>,
        checkpoint: (suspend () -> Unit)? = null,
        measureFrom: (Int, Float) -> List<MeasuredLine>,
    ) {
        if (lines.isEmpty()) return
        val owner = boxes.lastOrNull()
        if (owner != null && owner.clearBeforeText != CssClear.None) {
            emit(PreparedClear(owner.clearBeforeText))
            owner.clearBeforeText = CssClear.None
        }
        offset = lines.last().line.endOffset
        val event = PreparedParagraph(paragraph, css, box, lines, measureFrom)
        registerContent(event)
        // 只有立即消费的段落可以在稳定页边界让出。回滚、捕获和延迟事件仍由原队列消费。
        emit(event) {
            if (checkpoint == null) event.consume(pages) else pages.paragraphCooperatively(event, checkpoint)
        }
    }

    fun dropCap(layout: DropCapLayout, box: FlowBox) {
        offset = layout.firstLines.lastOrNull()?.line?.endOffset ?: layout.cap.line.endOffset
        emitContent(PreparedDropCap(layout, box))
    }

    // 只有竖排正文中的普通自动尺寸块跨段续栏，局部竖排和明确尺寸的独立盒仍单独布局。
    fun vertical(paragraph: InlineParagraph, paragraphs: ParagraphLayout, style: CssStyle, box: FlowBox) {
        val continuous = verticalBody && style.writingMode == CssWritingMode.VerticalRl &&
            style.float == CssFloat.None && !style.outOfFlowPosition && style.width == null &&
            style.height == null && !box.centerVerticalText
        val length = if (continuous) {
            val margins = boxes.sumOf { (it.marginTop + it.marginBottom).toDouble() }.toFloat()
            (box.height - box.pageInsets - margins).coerceAtLeast(1f)
        } else null
        val measured = paragraphs.vertical(paragraph, style, box, length)
        val specifiedHeight = box.height.takeIf { style.height != null }
        offset = measured.endOffset
        if (measured.initialColumns.isEmpty()) return
        val owner = boxes.last()
        owner.verticalEvents++
        emitContent(PreparedVertical(measured, box, specifiedHeight, owner))
    }

    fun image(node: StyledElement, image: ResolvedImage, box: FlowBox, layoutWidth: Float) {
        if (image.size.width > 0f && image.size.height > 0f) emitContent(PreparedImage(node, image, box, layoutWidth))
    }

    fun positioningOwner(): PreparedBox? = boxes.lastOrNull { it.node.style.position != CssPosition.Static }

    fun positioned(event: PreparedPositioned) {
        if (event.style.position == CssPosition.Fixed) {
            pages.registerFixed(event)
            preflight.pendingFixed--
        }
        offset = event.page.endOffset
        // 原文占用 DOM 偏移，但不能成为父框的流内末项或决定末行保留高度。
        emit(event)
    }

    fun isParagraphFloat(node: StyledElement): Boolean {
        val parent = boxes.lastOrNull()?.node ?: return false
        return parent.tag == "p" && parent.style.writingMode == CssWritingMode.HorizontalTb &&
            node.style.float != CssFloat.None && node.sourcePath?.let { coordinates?.value?.floatSources?.containsKey(it) } == true
    }

    fun floatImage(node: StyledElement, image: ResolvedImage, box: FlowBox, inlineAnchor: Int? = null) {
        if (image.size.width <= 0f || image.size.height <= 0f) return
        val source = if (inlineAnchor != null) "" else node.sourcePath?.let { coordinates?.value?.floatSources?.get(it) }.orEmpty()
        offset += source.length
        emitContent(PreparedFloatImage(node, image, box, source, inlineAnchor))
    }

    fun floatBox(node: StyledElement, paragraph: PreparedParagraph?, containingBox: FlowBox, contentSize: Size,
        blockPages: List<ReaderPage> = emptyList()) {
        paragraph?.lines?.lastOrNull()?.let { offset = it.line.endOffset }
        blockPages.lastOrNull()?.let { offset = it.endOffset }
        emitContent(PreparedFloatBox(node, paragraph, containingBox, contentSize, blockPages))
    }

    fun table(table: MeasuredTable, box: FlowBox) {
        offset = table.endOffset
        if (table.cells.isEmpty()) return
        // 表格行和格合并成单个事件，仍需为每一片预留表框和内边距。
        if (table.element.style.display == CssDisplay.Table) boxes.last().hasBlockChild = true
        emitContent(PreparedTable(table, box))
    }

    fun multicol(multicol: MeasuredMulticol, box: FlowBox) {
        offset = multicol.endOffset
        if (multicol.items.isNotEmpty()) {
            // 多栏片段跨页时按块级容器保留装饰，clone 边界才能续绘。
            boxes.lastOrNull()?.hasBlockChild = true
            emitContent(PreparedMulticol(multicol, box))
        }
    }

    /** 帧按 DOM 顺序占用原文范围，但只以一个画廊事件进入正文流。 */
    fun gallery(gallery: ReaderGallery) {
        offset = maxOf(offset, gallery.endOffset)
        emitContent(PreparedGallery(gallery))
    }

    private fun emitContent(event: PreparedContent) {
        registerContent(event)
        emit(event)
    }

    private fun registerContent(event: PreparedContent) {
        // 只认正式输出块与真实容器链；行内声明和零输出候选不决定政策。
        if (event is PreparedVertical || event is PreparedMulticol || boxes.lastOrNull()?.node?.style?.hasSpecialAxis() == true ||
            event is PreparedImage && event.node.style.hasSpecialAxis() ||
            event is PreparedFloatImage && event.node.style.hasSpecialAxis() ||
            event is PreparedFloatBox && event.node.style.hasSpecialAxis()
        ) actualSpecialAxis = true
        val text = event is PreparedDropCap || event is PreparedParagraph && event.paragraph.hasTextContent()
        for (box in boxes) {
            if (text) box.hasFlowText = true
            box.lastContent = event
            box.hasContent = true
        }
    }

    fun breakPage() = emit(PreparedBreak())

    fun finish() {
        if (layoutContract == ChapterLayoutContract.FrozenPublication && actualSpecialAxis) {
            val replacements = mutableMapOf<RetainedContainer, RetainedContainer>()
            for (band in retainedBands) {
                checkCancellation()
                val original = checkNotNull(band.container)
                band.container = replacements.getOrPut(original) { RetainedContainer(original.top, original.bottom, false) }
            }
            cloned = 0
            pages.configurePublicationSpecialAxis()
        }
        if (policy == ChapterFitPolicy.Pending) decide(
            when {
                floatFlow -> ChapterFitPolicy.FloatStrict0
                cloned > 0 -> ChapterFitPolicy.CloneStrict0
                else -> normalPolicy
            },
        )
        drain(complete = true)
    }

    /** 取消、资源异常、稳定页观察者异常均走相同释放入口，且原异常不被诊断回调覆盖。 */
    fun clear() {
        pending.clear()
        captures.clear()
        boxes.clear()
        retainedBands.clear()
        meter.clear()
        report()
    }

    private fun decide(value: ChapterFitPolicy) {
        check(policy == ChapterFitPolicy.Pending)
        policy = value
        pages.setFitPolicy(value)
        report()
    }

    private fun emit(event: PreparedEvent) = emit(event) { event.consume(pages) }

    private inline fun emit(event: PreparedEvent, consumeNow: () -> Unit) {
        checkCancellation()
        val capture = captures.lastOrNull()
        if (capture != null) {
            capture += event
            meter.add(event)
        } else if (policy == ChapterFitPolicy.Pending || preflight.pendingFixed > 0 || pending.isNotEmpty() ||
            event is PreparedGroup && event.needsNext
        ) {
            pending += event
            meter.add(event)
            if (policy != ChapterFitPolicy.Pending && preflight.pendingFixed <= 0) drain()
        } else {
            consumeNow()
            meter.remove(event)
        }
        report()
    }

    private fun drain(complete: Boolean = false) {
        while (pending.isNotEmpty()) {
            checkCancellation()
            if (pending.first() is PreparedGroup && (pending.first() as PreparedGroup).needsNext &&
                !keepWithNext(pending.take(7), pages, complete)
            ) break
            val event = pending.first()
            event.consume(pages)
            pending.removeFirst()
            meter.remove(event)
        }
        report()
    }

    private fun report() = observer?.invoke(PreparedFlowUsage(
        policy, meter.count, meter.bytes, meter.peakCount, meter.peakBytes, retained, cloned,
    ))
}

private fun CssStyle.isPlainHeightTextFlow(): Boolean =
    writingMode == CssWritingMode.HorizontalTb && direction == CssDirection.Ltr &&
        visibility == CssVisibility.Visible && float == CssFloat.None && clear == CssClear.None &&
        position == CssPosition.Static && initialLetterLines == null && !breakInsideAvoid &&
        opacity == 1f && mixBlendMode == CssMixBlendMode.Normal && clipPath == null &&
        transforms.isEmpty() && filters.isEmpty() && backdropFilters.isEmpty() &&
        backgroundLayers.none { it.url != null } && borderImage == null && (columnCount ?: 1) == 1 && columnWidth == null &&
        textEmphasisStyle == CssTextEmphasisStyle.None && textDecorationLines.isEmpty() &&
        verticalAlign == CssVerticalAlign.Baseline && verticalAlignOffset == null

internal enum class FlowRole { Inline, Block, PromotedBlock }

/** 与正式 flush 分派相同；跨过行内祖先的是子块，行内前后文仍使用原段落。 */
internal fun StyledElement.flowRole(inlineDepth: Int): FlowRole = when {
    tag == "br" || isRubyAnnotation && style.display != CssDisplay.Block || style.display == CssDisplay.None ||
        style.display == CssDisplay.Inline || style.display == CssDisplay.InlineBlock -> FlowRole.Inline
    inlineDepth > 0 || style.display == CssDisplay.Block && tag !in parsedBlockTags -> FlowRole.PromotedBlock
    else -> FlowRole.Block
}

internal fun StyledElement.retainsFlowRole(promoted: Boolean): Boolean =
    style.writingMode == CssWritingMode.HorizontalTb && tag != "html" && tag != "body" &&
        (tag in containerTags || promoted || style.display == CssDisplay.Table)

private val containerTags = setOf("div", "section", "article", "aside", "main", "header", "footer", "blockquote", "figure", "h1", "h2", "h3", "h4", "h5", "h6")
// 冻结 BlockBuilder 的默认块角色；CSS 把默认行内节点设为 block 后才产生提升事件。
private val parsedBlockTags = containerTags + setOf("html", "body", "p", "pre", "nav", "ul", "ol", "li", "dl", "dt", "dd",
    "figcaption", "table", "caption", "thead", "tbody", "tfoot", "tr", "td", "th", "hr", "form", "fieldset")

internal fun CssStyle.clonesDecoration(table: CssStyle? = null): Boolean = when (
    boxDecorationBreak ?: webkitBoxDecorationBreak ?: table?.boxDecorationBreak ?: table?.webkitBoxDecorationBreak
) {
    CssBoxDecorationBreak.Slice -> false
    CssBoxDecorationBreak.Clone -> true
    // 表格边线默认分片闭合，九宫格边图仅在作者显式指定 clone 时重复。
    else -> (borderImage == null || table == null && display != CssDisplay.Table) && border.horizontal + border.vertical > 0f
}

private fun CssStyle.hasSpecialAxis(): Boolean = writingMode != CssWritingMode.HorizontalTb ||
    (columnCount ?: 1) > 1 || columnWidth != null

private class FlowPreflight {
    var mayClone = false
    var horizontal = true
    var maySpecialAxis = false
    // 固定层可能在正文之后声明，全部完成测量前不能发布缺失固定层的前页。
    var pendingFixed = 0
}

private fun inspectFlow(root: StyledElement, checkCancellation: () -> Unit): FlowPreflight {
    val result = FlowPreflight()
    fun visit(node: StyledElement, parent: StyledElement?, inlineDepth: Int) {
        checkCancellation()
        if (node.style.display == CssDisplay.None || node.tag == "br" ||
            node.isRubyAnnotation && node.style.display != CssDisplay.Block) return
        if (node !== root && node.style.position == CssPosition.Fixed &&
            (parent == null || !node.isFramedCaption(parent))) result.pendingFixed++
        if (node.style.writingMode != CssWritingMode.HorizontalTb) result.horizontal = false
        if (node.style.hasSpecialAxis()) result.maySpecialAxis = true
        val role = node.flowRole(inlineDepth)
        if (node.style.display == CssDisplay.InlineBlock && node.style.canGrowForReaderText &&
            node.style.clonesDecoration()) result.mayClone = true
        if (role != FlowRole.Inline && parent != null) {
            if (parent.retainsFlowRole(role == FlowRole.PromotedBlock) && parent.style.clonesDecoration()) result.mayClone = true
            // 提升盒自身可能包含实际块；这里只保持候选，不承诺形成片段。
            if (role == FlowRole.PromotedBlock && node.style.clonesDecoration()) result.mayClone = true
        }
        val block = if (role == FlowRole.Inline) parent else node
        val depth = if (role == FlowRole.Inline) inlineDepth + 1 else 0
        for (child in node.children) if (child is StyledElement) visit(child, block, depth)
    }
    visit(root, null, 0)
    return result
}

private class PreparedReferenceMeter {
    private val events = mutableSetOf<Identity<PreparedEvent>>()
    private val layouts = mutableMapOf<Identity<TextLayoutResult>, Int>()
    private val bitmaps = mutableMapOf<Identity<ImageBitmap>, Int>()
    var bytes = 0L
        private set
    var peakBytes = 0L
        private set
    var peakCount = 0
        private set
    val count get() = events.size

    fun add(event: PreparedEvent) {
        if (!events.add(Identity(event))) return
        bytes += event.ownBytes()
        resources(event, 1)
        peakCount = maxOf(peakCount, count)
        peakBytes = maxOf(peakBytes, bytes)
    }

    fun remove(event: PreparedEvent) {
        if (events.remove(Identity(event))) {
            bytes -= event.ownBytes()
            resources(event, -1)
        }
        if (event is PreparedGroup) event.events.forEach(::remove)
    }

    fun clear() {
        events.clear()
        layouts.clear()
        bitmaps.clear()
        bytes = 0L
    }

    private fun resources(event: PreparedEvent, delta: Int) {
        if (event is PreparedPositioned) event.page.resources(delta, ::layout, ::bitmap)
        if (event is PreparedFloatBox) event.blockPages.forEach { it.resources(delta, ::layout, ::bitmap) }
        if (event is PreparedGallery) {
            event.gallery.frames.forEach { frame ->
                frame.pages.forEach { page -> page.resources(delta, ::layout, ::bitmap) }
            }
            return
        }
        if (event is PreparedTable) {
            resources(event.table, delta)
            return
        }
        if (event is PreparedMulticol) {
            for (item in event.multicol.items) {
                item.nested?.resources(delta, ::layout, ::bitmap)
                for (measured in item.lines) resources(measured, delta)
            }
            return
        }
        val lines = when (event) {
            is PreparedLine -> listOf(event.measured)
            is PreparedParagraph -> event.lines
            is PreparedFloatBox -> event.paragraph?.lines.orEmpty()
            is PreparedVertical -> event.measured.initialColumns
            else -> emptyList()
        }
        for (measured in lines) {
            resources(measured, delta)
        }
        if (event is PreparedImage) event.image.bitmap?.let { bitmap(it, delta) }
        if (event is PreparedFloatImage) event.image.bitmap?.let { bitmap(it, delta) }
    }

    private fun resources(measured: MeasuredLine, delta: Int) {
        layout(measured.line.textLayout, delta)
        measured.line.verticalGlyphs.forEach { layout(it.layout, delta) }
        measured.line.verticalRubies.forEach { ruby -> ruby.glyphs.forEach { layout(it.layout, delta) } }
        measured.rubies.forEach { layout(it.layout, delta) }
        measured.images.forEach { it.bitmap?.let { bitmap -> bitmap(bitmap, delta) } }
        measured.boxes.forEach { resources(it, delta) }
    }

    private fun resources(placed: MeasuredInlineBox, delta: Int) {
        val content = placed.box.content ?: return
        content.lines.forEach { resources(it, delta) }
        content.flex?.let { resources(it, delta) }
    }

    private fun resources(table: MeasuredTable, delta: Int) {
        for (cell in table.cells) {
            cell.nestedFlex?.page?.resources(delta, ::layout, ::bitmap)
            cell.nested.forEach { resources(it.piece.table, delta) }
            for (tableLine in cell.lines) {
                layout(tableLine.line.textLayout, delta)
                tableLine.line.verticalGlyphs.forEach { layout(it.layout, delta) }
                tableLine.line.verticalRubies.forEach { ruby -> ruby.glyphs.forEach { layout(it.layout, delta) } }
                tableLine.boxes.forEach { resources(it, delta) }
                tableLine.images.forEach { image -> image.bitmap?.let { bitmap(it, delta) } }
            }
        }
    }

    private fun layout(value: TextLayoutResult, delta: Int) {
        bytes += reference(layouts, value, delta) * (128L + value.layoutInput.text.length * 26L + value.lineCount * 64L)
    }

    private fun bitmap(value: ImageBitmap, delta: Int) {
        bytes += reference(bitmaps, value, delta) * value.width.toLong() * value.height * 4L
    }
}

private fun PreparedEvent.ownBytes(): Long = when (this) {
    is PreparedLine -> measured.preparedBytes()
    is PreparedParagraph -> 128L + lines.sumOf { it.preparedBytes() }
    is PreparedVertical -> 96L + measured.initialColumns.sumOf { it.preparedBytes() }
    is PreparedImage -> 144L + (node.sourcePath?.size ?: 0) * 4L
    is PreparedPositioned -> 128L + page.estimatedPreparedBytes()
    is PreparedFloatImage -> 144L + (node.sourcePath?.size ?: 0) * 4L
    is PreparedFloatBox -> 128L + paragraph?.lines.orEmpty().sumOf { it.preparedBytes() } +
        blockPages.sumOf { it.estimatedPreparedBytes() }
    is PreparedTable -> table.preparedBytes()
    is PreparedMulticol -> 512L + multicol.items.sumOf { item ->
        128L + item.lines.sumOf { it.preparedBytes() } + (item.nested?.estimatedPreparedBytes() ?: 0L)
    }
    is PreparedGallery -> 128L + gallery.sourceText.length * 2L + gallery.frames.sumOf { frame ->
        64L + frame.sourcePath.size * 4L + (frame.imageResourcePath?.length ?: 0) * 2L +
            frame.pages.sumOf { page -> page.estimatedPreparedBytes() }
    }
    is PreparedGroup -> 48L + events.size * 8L
    else -> 64L
}

private fun MeasuredTable.preparedBytes(): Long = 512L + rows.sumOf { (it.flexSource?.length ?: 0) * 2L } + cells.sumOf { cell ->
    128L + cell.lines.sumOf { 96L + it.sourceText.length * 2L + it.boxes.sumOf { box -> box.preparedBytes() } } +
        cell.nested.sumOf { it.piece.table.preparedBytes() + it.sourceText.length * 2L } +
        (cell.nestedFlex?.page?.estimatedPreparedBytes() ?: 0L)
}

private fun MeasuredInlineBox.preparedBytes(): Long {
    val base = 160L + (box.domPath?.size ?: 0) * 4L
    val content = box.content ?: return base
    return base + 96L + content.paragraph.sourceText.length * 2L + content.lines.sumOf { it.preparedBytes() } +
        (content.flex?.preparedBytes() ?: 0L)
}

private fun MeasuredLine.preparedBytes(): Long =
    192L + sourceText.length * 2L + line.sourceRuns.sumOf {
        160L + it.domPath.size * 4L + it.aliases.sumOf { alias -> 128L + alias.domPath.size * 4L }
    } + line.sourceMarkers.sumOf { 128L + (it.domPath?.size ?: 0) * 4L } +
        line.verticalGlyphs.size * 96L + line.verticalRubies.sumOf { 48L + it.glyphs.size * 96L } +
        boxes.sumOf { it.preparedBytes() }

private fun ReaderPage.estimatedPreparedBytes(): Long = 160L + sourceText.length * 2L +
    lines.sumOf { it.preparedBytes() } + tableLines.sumOf { it.preparedBytes() } + images.size * 144L +
    galleries.sumOf { gallery -> gallery.frames.sumOf { frame -> frame.pages.sumOf(ReaderPage::estimatedPreparedBytes) } }

private fun ReaderLine.preparedBytes(): Long = 192L + textLayout.layoutInput.text.length * 2L +
    sourceRuns.sumOf { 160L + it.domPath.size * 4L + it.aliases.sumOf { alias -> 128L + alias.domPath.size * 4L } } +
    sourceMarkers.sumOf { 128L + (it.domPath?.size ?: 0) * 4L } + verticalGlyphs.size * 96L +
    verticalRubies.sumOf { 48L + it.glyphs.size * 96L }

private fun ReaderPage.resources(
    delta: Int,
    layout: (TextLayoutResult, Int) -> Unit,
    bitmap: (ImageBitmap, Int) -> Unit,
) {
    for (line in lines + tableLines) {
        layout(line.textLayout, delta)
        line.verticalGlyphs.forEach { layout(it.layout, delta) }
        line.verticalRubies.forEach { ruby -> ruby.glyphs.forEach { layout(it.layout, delta) } }
    }
    textSlices.forEach { layout(it.layout, delta) }
    rubies.forEach { layout(it.layout, delta) }
    images.forEach { it.bitmap?.let { image -> bitmap(image, delta) } }
    backgrounds.forEach { it.image?.forEachBitmap { image -> bitmap(image, delta) } }
    borders.forEach { it.borderImage?.bitmap?.let { image -> bitmap(image, delta) } }
    authorPageBackgroundImage?.forEachBitmap { bitmap(it, delta) }
    galleries.forEach { gallery ->
        gallery.frames.forEach { frame -> frame.pages.forEach { it.resources(delta, layout, bitmap) } }
    }
}

private fun <T : Any> reference(map: MutableMap<Identity<T>, Int>, value: T, delta: Int): Int {
    val key = Identity(value)
    val old = map[key] ?: 0
    val next = old + delta
    if (next == 0) map.remove(key) else map[key] = next
    return if (old == 0) 1 else if (next == 0) -1 else 0
}

private class Identity<T : Any>(val value: T) {
    override fun equals(other: Any?) = other is Identity<*> && value === other.value
    override fun hashCode() = value.hashCode()
}
