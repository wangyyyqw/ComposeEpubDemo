package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextDirection
import dev.composeepub.demo.css.CssBleed
import dev.composeepub.demo.css.canGrowForReaderText
import dev.composeepub.demo.css.isPercentBased
import dev.composeepub.demo.css.CssOverflow
import dev.composeepub.demo.css.CssBorderCollapse
import dev.composeepub.demo.css.CssBorderSide
import dev.composeepub.demo.css.CssBorderStyle
import dev.composeepub.demo.css.CssClipPath
import dev.composeepub.demo.css.CssClear
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssEmptyCells
import dev.composeepub.demo.css.CssBorders
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFilter
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.positionOffsets
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssMixBlendMode
import dev.composeepub.demo.css.overflow
import dev.composeepub.demo.css.clipOverflow
import dev.composeepub.demo.css.zIndex
import dev.composeepub.demo.css.CssTransform
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt

internal class PageBand(
    val color: Color?,
    val gradient: ReaderBackgroundGradient?,
    val backgroundImage: ReaderBackgroundImage?,
    val left: Float,
    val width: Float,
    val border: CssBorders?,
    val borderImage: ReaderBorderImage? = null,
    val opacity: Float = 1f,
    val clipPath: CssClipPath? = null,
    val filters: List<CssFilter> = emptyList(),
    val transforms: List<CssTransform> = emptyList(),
    val transformOriginX: dev.composeepub.demo.css.CssLength = dev.composeepub.demo.css.CssLength(50f, dev.composeepub.demo.css.CssLengthUnit.Percent),
    val transformOriginY: dev.composeepub.demo.css.CssLength = dev.composeepub.demo.css.CssLength(50f, dev.composeepub.demo.css.CssLengthUnit.Percent),
    val borderBox: Rect = Rect.Zero,
    val padding: dev.composeepub.demo.css.CssInsets = dev.composeepub.demo.css.CssInsets(),
    val margin: dev.composeepub.demo.css.CssInsets = dev.composeepub.demo.css.CssInsets(),
    val backdropFilters: List<CssFilter> = emptyList(),
    val mixBlendMode: dev.composeepub.demo.css.CssMixBlendMode =
        dev.composeepub.demo.css.CssMixBlendMode.Normal,
    val backgroundBox: ReaderBackgroundBox? = null,
    val bleed: CssBleed = noBleed,
    val paper: Rect = Rect.Zero,
    val zIndex: Int = 0,
    val overflow: CssOverflow = CssOverflow.Visible,
    val relativeOffset: Offset = Offset.Zero,
) {
    /** 保留普通流父盒，未创建绘制组的容器也可能有负外边距。 */
    var parentBand: PageBand? = null
    var pageBackgroundCandidate = false
    val clipOverflow get() = overflow != CssOverflow.Visible
    var container: RetainedContainer? = null
    var stretchDecorations: List<CssStyle> = emptyList()
    /** 定位、合成效果和需要整体绘制的元素独立分组。 */
    var effectGroupId: Int? = null
    /** 连续滚动中可由宿主视口叠层绘制的、单页 body 直属 sticky top。 */
    var stickyTop: Float? = null
    /** 最近效果组 id；非效果元素继承祖先组。 */
    var ownerGroupId: Int? = null
    /** 最近祖先效果组 id，用于构建嵌套合成层。 */
    var parentGroupId: Int? = null
}

private data class ActiveBand(val box: PreparedBox, val start: Double, var startLeading: Float, var continued: Boolean = false,
    var pendingTop: Boolean = false, var sliceEnded: Boolean = false, var hasFlowContent: Boolean = false,
    var pendingPositioned: List<PreparedPositioned> = emptyList(), var floatBottom: Float = 0f) {
    val band get() = box.band
}
/** 每片按实际可见网格几何判断边归属：竖边归左格、横边归上格，后一格整条重合时省略对应边线。 */
private class CollapsedCellEdges {
    private data class Record(val cell: MeasuredTableCell, val rect: Rect, val sides: CssBorders)
    private val records = mutableListOf<Record>()

    // 表头与正文的文字色可能不同，等宽的 HTML 格线由上方或左侧单元格绘制。
    private fun CssBorderSide.sharesEdge(other: CssBorderSide): Boolean = when (style) {
        CssBorderStyle.Solid -> this == other
        CssBorderStyle.Inset -> other.style == style && width == other.width &&
            (color == other.color || color?.shr(24) == 255u && other.color?.shr(24) == 255u)
        else -> false
    }

    /**
     * 在“已绘记录 + 本区域全部可见格”中判断当前格的上边/左边是否被邻格整条覆盖，再追加本区记录。
     * 重复表头先解析并记录，随后正文首行即可按实际坐标与表头共享横线。
     */
    fun resolve(visibleCells: List<Triple<Int, MeasuredTableCell, Rect>>, rows: IntRange): Map<Int, Pair<Boolean, Boolean>> {
        val candidates = records + visibleCells.mapNotNull { (_, cell, rect) ->
            if (cell.style.visibility != CssVisibility.Visible || cell.style.borderImage != null) null
            else Record(cell, rect, cell.style.border)
        }
        val shared = mutableMapOf<Int, Pair<Boolean, Boolean>>()
        for ((index, cell, rect) in visibleCells) {
            if (cell.style.visibility != CssVisibility.Visible || cell.style.borderImage != null) continue
            val sides = cell.style.border
            val columns = cell.column until cell.column + cell.colspan
            val sharedTop = columns.all { column ->
                candidates.any { other ->
                    other.cell !== cell && column in other.cell.column until other.cell.column + other.cell.colspan &&
                        abs(other.rect.bottom - rect.top) < .01f && sides.top.sharesEdge(other.sides.bottom)
                }
            }
            val visibleRows = maxOf(rows.first, cell.row)..minOf(rows.last, cell.row + cell.rowspan - 1)
            val sharedLeft = visibleRows.all { row ->
                candidates.any { other ->
                    other.cell !== cell && row in other.cell.row until other.cell.row + other.cell.rowspan &&
                        abs(other.rect.right - rect.left) < .01f && sides.left.sharesEdge(other.sides.right)
                }
            }
            if (sharedTop || sharedLeft) shared[index] = sharedTop to sharedLeft
        }
        for ((_, cell, rect) in visibleCells) {
            if (cell.style.visibility == CssVisibility.Visible && cell.style.borderImage == null) {
                records += Record(cell, rect, cell.style.border)
            }
        }
        return shared
    }

    fun merge(border: ReaderBorder, shared: Pair<Boolean, Boolean>?): ReaderBorder {
        if (border.borderImage != null || shared == null) return border
        val (sharedTop, sharedLeft) = shared
        if (!sharedTop && !sharedLeft) return border
        return border.copy(sides = border.sides.copy(
            top = if (sharedTop) CssBorderSide() else border.sides.top,
            left = if (sharedLeft) CssBorderSide() else border.sides.left,
        ))
    }
}

private class PositionedPlacement(val event: PreparedPositioned, val staticTop: Float, val order: Int)
private data class BandRange(val top: Float, val bottom: Float, val starts: Boolean, val ends: Boolean = false,
    val order: Int = 0, val publication: Boolean = false, val bannerBleed: CssBleed? = null, val columnBox: Rect? = null)
private data class VerticalPageLayout(val chunks: List<List<MeasuredLine>>, val extent: Float, val split: Boolean)
/** 正式竖排片：绘制范围和块leading/trailing分开，分页累加由提交器统一处理。 */
private data class PreparedSlice(val columns: List<MeasuredLine>, val height: Float,
    val leading: Float, val trailing: Float, val recolumned: Boolean)
/** 已测量段落的候选页界。字体与几何均在当次排版线程上校验。 */
internal class TextPageBreaks(
    val matchesLayout: () -> Boolean,
    val lookup: (Int, ReaderLine) -> TextPageCut?,
) {
    var accepted = 0
}

internal data class TextPageCut(val endOffset: Int, val domEnd: Int)

internal class PageComposer(
    private val chapter: EpubChapter,
    private val width: Int,
    private val height: Int,
    private val cfi: ChapterCfiIndex,
    private val trimTextEdges: Boolean,
    val authorPageBackground: Color? = null,
    private val authorPageGradient: ReaderBackgroundGradient? = null,
    private val authorPageBackgroundImage: ReaderBackgroundImage? = null,
    private val authorPageOpacity: Float = 1f,
    private val checkCancellation: () -> Unit = {},
    private val onStablePages: ((List<ReaderPage>, Boolean) -> Unit)? = null,
    initialOffset: Int = 0,
    private val backgroundImageFor: (CssStyle) -> ReaderBackgroundImage? = { null },
    private val borderImageFor: (CssStyle) -> ReaderBorderImage? = { null },
    private val preserveScrollViewport: Boolean = false,
    /** 浮动章节自然换页保留待消费段距，独立于整章文字裁边开关。 */
    private val preservePageStartMargin: Boolean = trimTextEdges,
    private val layoutContract: ChapterLayoutContract = ChapterLayoutContract.RawViewport,
    private val pageBreaks: TextPageBreaks? = null,
    private val excludedPointerPaths: Set<List<Int>> = emptySet(),
) {
    private val pages = mutableListOf<ReaderPage>()
    private val activeBands = mutableListOf<ActiveBand>()
    private val fixed = mutableListOf<PreparedPositioned>()
    private val floats = FloatOccupancy()
    private var draft = PageDraft(initialOffset)
    private var used = 0f
    private var flowPosition = 0.0
    private var leading = 0f
    private var cloneLeading = 0f
    private var acceptedEnds: Set<PreparedBox> = emptySet()
    private var fitPolicy = ChapterFitPolicy.Pending
    private var positiveMargin = 0f
    private var negativeMargin = 0f
    private var probing = false
    private val rollbackFloors = mutableListOf<Int>()
    private var publishedCount = 0
    private val pendingMargin get() = positiveMargin + negativeMargin
    var offset = initialOffset
        private set
    private val position get() = flowPosition + leading + pendingMargin
    private var nextPaintGroupId = 1
    var publicationSpecialAxis = false
        private set

    fun configurePublicationSpecialAxis() {
        check(layoutContract == ChapterLayoutContract.FrozenPublication && pages.isEmpty() && !draft.hasContent)
        publicationSpecialAxis = true
    }

    /** 含特殊书写方向的章节先按原始图组占高检查，避免提前重分列。 */
    fun publicationGroup(extent: Float) {
        if (draft.hasContent && extent > height - used + fitPolicy.tolerance && extent <= height + fitPolicy.tolerance) {
            breakPage()
        }
    }

    /** 已准备的当前帧页流末端，保留普通流末尾尚未由后继事件消费的段距。 */
    internal val flowExtentForCurrentPage: Float get() = flowTop(trimMargin = false)

    fun setFitPolicy(policy: ChapterFitPolicy) {
        check(fitPolicy == ChapterFitPolicy.Pending && policy != ChapterFitPolicy.Pending)
        fitPolicy = policy
    }

    private fun PreparedBox.paintsTogether(): Boolean {
        val style = node.style
        if (style.position != CssPosition.Static || band.zIndex != 0 || band.mixBlendMode != CssMixBlendMode.Normal) return true
        if (style.display == CssDisplay.Table || style.display == CssDisplay.Flex || style.display == CssDisplay.Grid || band.clipOverflow) return true
        if (node.isImage() && (band.color != null || band.backgroundImage != null || band.gradient != null ||
                style.border.horizontal + style.border.vertical > 0f || band.borderImage != null)) return true
        return band.opacity < 1f || band.clipPath != null || band.filters.isNotEmpty() ||
            band.backdropFilters.isNotEmpty() || band.transforms.isNotEmpty()
    }

    fun beginBlock(box: PreparedBox) {
        checkCancellation()
        check(fitPolicy != ChapterFitPolicy.Pending)
        if (draft.forcedStart && extendsPastPageSpacer(box)) draft.headingBackdrop = box.band
        // 首个子块的上距可能已经折叠到祖先，仍按原声明判断是否保留。
        if (layoutContract == ChapterLayoutContract.FrozenPublication && pages.isEmpty() && !draft.hasContent) {
            val style = box.node.style
            if (style.margin.top.value > 0f &&
                (style.components.box.preserveOpeningMargin || style.margin.top.unit == CssLengthUnit.Percent)
            ) {
                draft.keepOpeningMargin = true
            }
        }
        val startLeading = leading + pendingMargin
        // 隐藏或滚动溢出时，容器外距仍与兄弟折叠，首尾子块的外距留在容器内。
        if (!publicationSpecialAxis && (box.insetTop > 0f || box.band.overflow == CssOverflow.ScrollContainer)) {
            leading += pendingMargin + box.insetTop
            clearMargin()
        }
        val parentGroup = activeBands.lastOrNull { it.band.effectGroupId != null }?.band?.effectGroupId
        box.band.stickyTop = stickyTopInset(box)
        if (box.band.effectGroupId == null && box.paintsTogether()) {
            box.band.effectGroupId = nextPaintGroupId++
        }
        box.band.parentBand = activeBands.lastOrNull()?.band
        box.band.parentGroupId = parentGroup
        box.band.ownerGroupId = box.band.effectGroupId ?: parentGroup
        val start = if (publicationSpecialAxis) position + publicationPendingTop() + box.insetTop else position
        activeBands += ActiveBand(box, start, startLeading, pendingTop = publicationSpecialAxis)
    }

    /** 强制分页后的空行照常占位。标题负外边距同时覆盖空行和上内边距时，仅延伸首片底色。 */
    private fun extendsPastPageSpacer(box: PreparedBox): Boolean {
        if (box.marginTop >= 0f || box.node.tag !in HEADINGS || (box.band.color?.alpha ?: 0f) == 0f) return false
        val style = box.node.style
        if (style.float != CssFloat.None || style.position == CssPosition.Absolute || style.position == CssPosition.Fixed ||
            draft.images.isNotEmpty() || draft.hasFloats || draft.tableLines.isNotEmpty() || draft.galleries.isNotEmpty()
        ) return false
        val line = draft.lines.singleOrNull() ?: return false
        if (!line.hardBreak || draft.sourceText.isNotBlank()) return false
        val padding = box.insetTop - style.border.top.effectiveWidth
        return padding > 0f && -box.marginTop >= padding && -box.marginTop >= used + leading + positiveMargin
    }

    private fun stickyTopInset(box: PreparedBox): Float? {
        val node = box.node
        val parent = activeBands.lastOrNull()?.box?.node ?: return null
        val offsets = node.style.positionOffsets ?: return null
        if (node.style.position != CssPosition.Sticky || node.tag == "body" || node.tag == "html" ||
            node.sourcePath == null || parent.sourcePath == null || node.sourcePath.dropLast(1) != parent.sourcePath ||
            parent.tag != "body" || node.style.display !in setOf(CssDisplay.Block, CssDisplay.ListItem) ||
            node.style.float != CssFloat.None || node.style.writingMode != CssWritingMode.HorizontalTb ||
            node.style.mixBlendMode != CssMixBlendMode.Normal ||
            offsets.top == null || offsets.right != null || offsets.bottom != null || offsets.left != null
        ) return null
        if (activeBands.any { active ->
                val style = active.box.node.style
                style.transforms.isNotEmpty() || style.opacity < 1f || style.mixBlendMode != CssMixBlendMode.Normal ||
                    style.clipPath != null || style.clipOverflow || style.filters.isNotEmpty() || style.backdropFilters.isNotEmpty()
            }) return null
        return offsets.top.resolve(height.toFloat())
    }

    fun endBlock(box: PreparedBox, endings: List<PreparedBox>) {
        checkCancellation()
        val active = activeBands.last()
        check(active.box === box)
        if (publicationSpecialAxis && active.sliceEnded) {
            activeBands.removeAt(activeBands.lastIndex)
            acceptedEnds = acceptedEnds - box
            publishStable()
            return
        }
        consumePublicationTop()
        val band = box.band
        // 建立独立格式上下文的自动高度盒要包住自己的浮动，避免昵称行下方的消息气泡被裁掉。
        if (active.floatBottom > flowTop(false)) space(active.floatBottom - flowTop(false))
        val beforeRange = draft.bands[band]
        val isolate = band.overflow == CssOverflow.ScrollContainer
        if (isolate || box.insetBottom > 0f && box in acceptedEnds) limitPageEndMargin()
        val measured = (position - active.start).toFloat().coerceAtLeast(0f)
        val difference = box.resolveHeight(measured) - measured
        if (difference < 0f && !active.continued) {
            // 单页 overflow:visible 保留文字和原文索引，只回退后续盒的流位置。
            val target = (flowTop(trimMargin = false) + difference).coerceAtLeast(0f)
            flowPosition += target - used
            used = target
            leading = 0f
            clearMargin()
            draft.bottomEdge = null
        }
        // 未走整片分支的跨页盒保持逐行结果，不能倒回已完成页面。
        val trailing = blockTail(box, difference)
        // 章节开头的空块可用百分比上边距给背景图留位。保留折叠结果，避免后续首行将其当作段距裁掉。
        val margin = box.node.style.margin.top
        if (pages.isEmpty() && !draft.hasContent && !box.hasContent &&
            margin.unit == CssLengthUnit.Percent && margin.value > 0f) draft.keepOpeningMargin = true
        val chapterBanner = pages.isEmpty() && !draft.hasContent && !box.hasContent && trailing > 0f &&
            band.bleed.top && !band.bleed.bottom && (band.backgroundImage != null || band.gradient != null)
        if (trailing > 0f || leading > 0f || isolate && (positiveMargin != 0f || negativeMargin != 0f)) {
            space(trailing, box in acceptedEnds, endings)
        }
        draft.bands[band]?.let { range ->
            // 仅实际贴到正文顶边的头图扣除纸面上边距。
            if (chapterBanner && pages.isEmpty() && range.top <= .01f) used += band.paper.top
            val bottom = if (range.publication) beforeRange?.let { it.bottom + difference } ?: range.bottom else used
            draft.bands[band] = range.copy(bottom = maxOf(range.top, bottom), ends = true)
        }
        releasePositioned(active)
        activeBands.removeAt(activeBands.lastIndex)
        acceptedEnds = acceptedEnds - box
        publishStable()
    }

    // 整块占位的换行和已落页的单行 Flex 随内容绘制尾部装饰。
    private fun PreparedBox.keepsAtomicTail(extent: Float): Boolean {
        if (atomicBreaks) return true
        if (extent > insetBottom || node.style.display != CssDisplay.Flex || hasBlockChild) return false
        val table = (lastContent as? PreparedTable)?.table ?: return false
        return table.rowHeights.size == 1 && table.height <= height + fitPolicy.tolerance
    }

    private fun blockTail(
        box: PreparedBox, difference: Float, pendingExtent: Float = 0f, prospective: Boolean = false,
    ): Float {
        // 放置前预估时，内容超过声明内容盒高后下内边距只补到边框盒底；收块回滚后仍需补完整下内边距。
        val tail = if (prospective) (difference + box.insetBottom).coerceAtLeast(0f)
        else difference.coerceAtLeast(0f) + box.insetBottom
        val style = box.node.style
        // 预排末行和实际收框共用同一预算。定高文字容器放不下的空白不参与分页，底边和内距仍留位。
        if (difference > 0f && box.hasFlowText && box.hasBlockChild && style.display == CssDisplay.Block &&
            style.canGrowForReaderText && style.height != null && !style.height.isPercentBased() && style.minHeight == null &&
            flowTop(false) + pendingExtent + tail > height + fitPolicy.tolerance
        ) return box.insetBottom
        if (pages.isNotEmpty() || !draft.hasContent || box.node.tag != "html" && box.node.tag != "body") return tail
        // 根元素的单页补白与折叠外边距合计可能超高，不能因此把末行挤到下一页。
        val declared = style.height
        if (declared == null) {
            val minimum = style.minHeight ?: return tail
            if (difference <= 0f || minimum.resolve(height.toFloat()) > height) return tail
        } else if (declared.unit != CssLengthUnit.Percent || declared.value > 100f || style.minHeight != null) return tail
        return minOf(tail, (height - flowTop(trimMargin = false) - pendingExtent).coerceAtLeast(0f))
    }

    /** 只在新页确实容得下时搬移；超长组恢复原分页，强制断页及源索引随试排一起恢复。 */
    fun keepTogether(enabled: Boolean, content: () -> Unit) {
        checkCancellation()
        if (!enabled || probing || !draft.hasContent) {
            content()
            publishStable()
            return
        }
        val base = pages.size
        val before = checkpoint()
        rollbackFloors += base
        try {
            content()
            checkCancellation()
            if (spansPages(base)) {
                val originalPages = pages.drop(base)
                val original = checkpoint()
                pages.subList(base, pages.size).clear()
                restore(before)
                breakPage()
                val fresh = pages.size
                probing = true
                try { content() } finally { probing = false }
                checkCancellation()
                if (spansPages(fresh)) {
                    pages.subList(base, pages.size).clear()
                    pages.addAll(originalPages)
                    restore(original)
                }
            }
        } finally {
            rollbackFloors.removeAt(rollbackFloors.lastIndex)
        }
        publishStable()
    }

    private fun spansPages(first: Int): Boolean = pages.size > first + 1 || pages.size == first + 1 && draft.hasContent

    /** 使用正式行盒与折叠段距判断标题及后继首行；不把页尾文字裁切额度当成组容量。 */
    fun keepWithNext(current: PreparedTextBlock, next: PreparedTextBlock, nextTrailing: Float) {
        if (!draft.hasContent || draft.hasFloats || current.box.node.style.breakAfter || next.box.node.style.breakBefore) return
        val topMargin = maxOf(positiveMargin, current.box.marginTop) + minOf(negativeMargin, current.box.marginTop)
        val currentExtent = leading + cloneLeading + topMargin + current.height
        val between = maxOf(0f, current.box.marginBottom, next.box.marginTop) + minOf(0f, current.box.marginBottom, next.box.marginTop)
        val firstHeight = next.paragraph.lines.first().box.height
        val nextExtent = between + if (next.paragraph.lines.size == 1) {
            next.height + nextTrailing
        } else next.box.insetTop + firstHeight
        val pairExtent = currentExtent + nextExtent
        val limit = height + fitPolicy.tolerance
        if (used + currentExtent <= limit && pairExtent <= limit && used + pairExtent > limit) breakPage()
    }

    private fun space(extent: Float, accepted: Boolean = false, endings: List<PreparedBox> = emptyList()) {
        var remaining = extent
        advanceLeading()
        if (accepted && (flowTop(false) + extent <= height + fitPolicy.tolerance ||
                activeBands.last().box.keepsAtomicTail(extent))) {
            advanceSpace(extent, endings)
            return
        }
        do {
            checkCancellation()
            val top = flowTop(trimMargin = false)
            val finalTail = if (activeBands.isEmpty()) 0f
                else tailExtent(remaining, endings) + cloneBottom(endings + activeBands.last().box)
            if (top + remaining + finalTail <= height + fitPolicy.tolerance) {
                advanceSpace(remaining, endings)
                remaining = 0f
            } else {
                val bottom = cloneBottom(emptyList())
                val repeatedTop = activeBands.sumOf {
                    it.band.container?.takeIf { container -> container.clone }?.top?.toDouble() ?: 0.0
                }.toFloat()
                // 装饰本身超过整页时，作者留白仍必须取得正进度；正常续片照常保留上下内缩。
                val fitsDecoration = repeatedTop + bottom < height
                val capacity = (height - top - if (fitsDecoration) bottom else 0f).coerceAtLeast(0f)
                val part = minOf(remaining, capacity)
                advanceSpace(part, if (part == remaining) endings else emptyList())
                remaining -= part
                if (remaining > 0f) writePage(repeatDecoration = fitsDecoration)
            }
        } while (remaining > 0f)
        acceptedEnds = endings.toSet()
    }

    private fun advanceSpace(extent: Float, endings: List<PreparedBox> = emptyList()) {
        val top = flowTop(trimMargin = false)
        paintBands(top, top + extent, endings)
        flowPosition += top - used + extent - cloneLeading
        used = top + extent
        draft.bottomEdge = null
        leading = 0f
        cloneLeading = 0f
        clearMargin()
    }

    fun margin(value: Float) {
        positiveMargin = maxOf(positiveMargin, value)
        negativeMargin = minOf(negativeMargin, value)
    }

    fun line(
        measured: MeasuredLine, left: Float, endings: List<PreparedBox>,
        emphasis: HorizontalEmphasisBounds? = measured.line.horizontalEmphasisBounds(measured.box.ascent),
    ) {
        checkCancellation()
        // 章首负外距允许背景和注音延伸到页眉，正文和命中区域从版心开始。
        if (pages.isEmpty() && !draft.hasContent && !publicationSpecialAxis &&
            measured.sourceText.any { it != '\uFFFC' && !it.isWhitespace() }
        ) {
            val margin = if (measured.box.trimMargin && !draft.keepOpeningMargin) negativeMargin else pendingMargin
            leading = maxOf(leading, -margin)
        }
        val (top, topTrim) = place(measured.box, endings, emphasis = emphasis)
        placeLine(measured, left, top, topTrim)
        val bottomEdge = measured.box.bottomEdge
        draft.bottomEdge = if (emphasis == null || bottomEdge == null) bottomEdge else lazy {
            val bottom = emphasis.bottom - emphasis.trimOffset(topTrim)
            minOf(bottomEdge.value, (measured.box.height - topTrim - bottom).coerceAtLeast(0f))
        }
        publishStable()
    }

    /** Gallery 以一段占位高度参与正式流；所有帧内容已完整构造后才可见于稳定页。 */
    fun gallery(gallery: ReaderGallery, endings: List<PreparedBox>) {
        checkCancellation()
        val (top) = place(LineBox(0f, gallery.rect.height), endings)
        draft.bottomEdge = null
        draft.galleries += gallery.copy(
            rect = gallery.rect.translate(Offset(0f, top)),
            paintGroupId = currentPaintGroupId(),
            paintOrder = draft.nextOrder(),
        )
        draft.appendSource(gallery.sourceText)
        draft.recordAnchors(gallery.firstCfi, gallery.endCfi)
        offset = maxOf(offset, gallery.endOffset)
        publishStable()
    }

    private inline fun placeParagraphLines(
        paragraph: PreparedParagraph,
        endings: List<PreparedBox>,
        naturalHeight: Float,
        afterStablePage: () -> Unit,
    ) {
        val lines = paragraph.lines
        val left = paragraph.box.left
        val cuts = pageBreaks?.takeIf {
            naturalHeight > height && lines.size >= 4 && canReuseParagraph() && it.matchesLayout()
        }
        var i = 0
        while (i < lines.size) {
            val measured = lines[i]
            val publishedBefore = publishedCount
            line(measured, left, if (i == lines.lastIndex) endings else emptyList())
            i++
            if (publishedCount > publishedBefore) afterStablePage()
            // 首行由正式路径消化页首裁边、外边距和前页发布。末行和跨段边界也交还正式路径。
            if (cuts == null || draft.lines.size != 1 || i + 1 >= lines.lastIndex || !measured.plainText()) continue
            if (draft.firstOffset != measured.line.firstOffset || activeBands.any { it.band !in draft.bands }) continue
            val cut = cuts.lookup(pages.size, measured.line) ?: continue
            val end = verifiedEnd(lines, i, cut) ?: continue
            appendMeasuredLines(lines, i, end, left)
            cuts.accepted++
            i = end
        }
    }

    private fun canReuseParagraph(): Boolean {
        if (fitPolicy != ChapterFitPolicy.NormalTolerance2 || publicationSpecialAxis || probing || rollbackFloors.isNotEmpty()) return false
        if (fixed.isNotEmpty() || draft.positioned.isNotEmpty() || !floats.isEmpty) return false
        return activeBands.none {
            val box = it.box
            box.needsCapture || box.marginTop < 0f || box.marginBottom < 0f || box.node.style.position != CssPosition.Static ||
                it.pendingPositioned.isNotEmpty() || it.band.container?.clone == true
        }
    }

    private fun MeasuredLine.plainText(): Boolean = images.isEmpty() && boxes.isEmpty() && rubies.isEmpty() &&
        line.emphasisRuns.isEmpty() && line.sourceMarkers.isEmpty() && !line.hardBreak &&
        line.sourceRuns.singleOrNull()?.aliases?.isEmpty() == true

    /** 提交前按本次行盒的浮点累加顺序核对整片。后继必须确实放不下，旧页界不能强制换页。 */
    private fun verifiedEnd(lines: List<MeasuredLine>, start: Int, cut: TextPageCut): Int? {
        var source = offset
        var bottom = used
        val limit = height + fitPolicy.tolerance
        var end = start
        while (end < lines.lastIndex && source < cut.endOffset) {
            checkCancellation()
            val measured = lines[end++]
            if (!measured.plainText() || measured.line.firstOffset != source || measured.box.height <= 0f) return null
            bottom += measured.box.height
            if (!bottom.isFinite() || measured.box.overflows(bottom, limit)) return null
            source = measured.line.endOffset
        }
        if (end == start || end >= lines.lastIndex || source != cut.endOffset) return null
        if (lines[end - 1].line.sourceRuns.single().domEnd != cut.domEnd) return null
        val next = lines[end].box
        return end.takeIf { next.overflows(bottom + next.height, limit) }
    }

    /** 只合并当前段内已打开的背景带。沿用逐行构造，保留绘制次序、来源、命中与滚动高度。 */
    private fun appendMeasuredLines(lines: List<MeasuredLine>, start: Int, end: Int, left: Float) {
        val top = used
        for (i in start until end) {
            checkCancellation()
            val measured = lines[i]
            placeLine(measured, left, used, 0f)
            flowPosition += measured.box.height
            used += measured.box.height
        }
        paintBands(top, used)
        draft.bottomEdge = lines[end - 1].box.bottomEdge
    }

    fun paragraph(paragraph: PreparedParagraph, endings: List<PreparedBox>) {
        paragraph(paragraph, endings) {}
    }

    suspend fun paragraphCooperatively(paragraph: PreparedParagraph, checkpoint: suspend () -> Unit) {
        paragraph(paragraph, paragraph.endings) { checkpoint() }
    }

    private inline fun paragraph(
        paragraph: PreparedParagraph,
        endings: List<PreparedBox>,
        afterStablePage: () -> Unit,
    ) {
        checkCancellation()
        if (placeDeclaredParagraph(paragraph, endings)) return
        val height = paragraph.lines.sumOf { it.box.height.toDouble() }.toFloat()
        val top = flowTop(trimMargin = false)
        if (floats.hasBandIn(top, top + height + fitPolicy.tolerance)) {
            wrapParagraph(paragraph, endings)
        } else {
            placeParagraphLines(paragraph, endings, height, afterStablePage)
        }
    }

    /** 行内偏移相对于最近一次测量的起点，换宽时须转回原段坐标。 */
    private class WrappedLines(private val paragraph: PreparedParagraph) {
        private var lines = paragraph.lines
        private var width = paragraph.box.width
        private var base = 0
        private var index = 0
        val last get() = index == lines.lastIndex

        fun current(available: Float): MeasuredLine? {
            if (available != width) {
                if (index > 0) base += lines[index - 1].flowEnd
                width = available
                lines = paragraph.measureFrom(base, width)
                index = 0
            }
            return lines.getOrNull(index)
        }

        fun advance(): Boolean = ++index < lines.size
    }

    /** 等宽的连续行共用测量结果，按绕排后的实际行高检查碰撞和分页。 */
    private fun wrapParagraph(paragraph: PreparedParagraph, endings: List<PreparedBox>) {
        val box = paragraph.box
        val lines = WrappedLines(paragraph)
        var probe = 1f
        while (true) {
            checkCancellation()
            if (draft.hasContent && flowTop(false) >= height) writePage()
            val top = flowTop(false)
            val left = floats.leftWidthAt(top, top + probe, box.left)
            val right = floats.rightWidthAt(top, top + probe, box.left + box.width)
            val available = box.width - left - right
            val blocked = blockedParagraphBottom(paragraph, top, top + probe, available)
            if (blocked != null) {
                space(blocked - top)
                probe = 1f
                continue
            }
            val current = lines.current(available) ?: break
            val extent = current.box.height
            if (extent > probe && floats.hasTopBetween(top, top + extent)) {
                probe = extent
                continue
            }
            probe = 1f
            val obstacle = inlineCollisionBottom(current, box, top, available)
            if (obstacle != null) {
                space(obstacle - top)
                continue
            }
            val tail = if (lines.last) endings else emptyList()
            val emphasis = current.line.horizontalEmphasisBounds(current.box.ascent)
            if (lineWouldBreak(current.box, tail, emphasis)) {
                writePage()
                continue
            }
            line(current, box.left + left, tail, emphasis)
            if (!lines.advance()) break
        }
    }

    /** 原生换行允许单个图片或行内盒越出狭窄行框。保留作者尺寸，在最近的浮动底边重试。 */
    private fun inlineCollisionBottom(line: MeasuredLine, box: FlowBox, top: Float, available: Float): Float? {
        if (available >= box.width) return null
        val origin = line.line.layoutOrigin.x
        fun outside(rect: Rect) = origin + rect.left < -.01f || origin + rect.right > available + .01f
        if (line.images.none { outside(it.rect) } && line.boxes.none { outside(it.rect) }) return null
        return floats.firstCollisionBottom(top, top + line.box.height, box.left, box.left + box.width)
    }

    private fun blockedParagraphBottom(paragraph: PreparedParagraph, top: Float, bottom: Float, available: Float): Float? {
        val css = paragraph.css
        // 普通浮动保留三字宽；大首字与插图并排时，允许正文用剩余的两字宽绕排。
        val minimum = if (css.width == null && css.display != CssDisplay.InlineBlock) {
            val columns = if (available < css.fontSize * 3f && floats.hasLargeGlyphAt(top, bottom, css.fontSize)) 2 else 3
            minOf(paragraph.box.width, css.fontSize * columns)
        } else 0f
        if (available > .5f && available + .5f >= minimum) return null
        return floats.firstCollisionBottom(top, bottom, paragraph.box.left, paragraph.box.left + paragraph.box.width)
    }

    /** 纯换行按声明高整块占位；真实正文仅在当前页放得下声明盒时同页外溢。 */
    private fun placeDeclaredParagraph(paragraph: PreparedParagraph, endings: List<PreparedBox>): Boolean {
        val owner = paragraph.declaredHeightBox ?: return false
        if (!floats.isEmpty) return false
        val natural = paragraph.lines.sumOf { it.box.height.toDouble() }.toFloat()
        val declared = owner.resolveHeight(natural)
        if (!owner.atomicBreaks && !fitsHeightOverflow(paragraph, endings, natural, declared)) return false
        val (contentTop) = place(LineBox(0f, declared), endings)
        var lineTop = contentTop
        for (measured in paragraph.lines) {
            checkCancellation()
            placeLine(measured, paragraph.box.left, lineTop, 0f)
            lineTop += measured.box.height
        }
        // place 只推进声明高；endBlock 据此收尾，不再以自然文字高做负差回退。
        draft.bottomEdge = null
        publishStable()
        return true
    }

    private fun fitsHeightOverflow(
        paragraph: PreparedParagraph, endings: List<PreparedBox>, natural: Float, declared: Float,
    ): Boolean {
        if (declared >= natural) return false
        val top = flowTop(trimMargin = false)
        val limit = height + fitPolicy.tolerance
        val bottom = cloneBottom(endings)
        // 单页旧路径不变；超大首内缩仍交给原本的分页推进。
        val tail = tailExtent(natural, endings)
        if (top + natural + tail + bottom <= limit || top + declared + tailExtent(declared, endings) + bottom > limit ||
            (leading > 0f || cloneLeading > 0f) && top >= height
        ) return false
        val edge = paragraph.lines.last().box.bottomEdge
        if (edge != null && top + natural - edge.value + tail + bottom <= limit) return false
        return true
    }

    /** 裁边只能减少占高。完整行能放下时跳过原生复测，临界行保持原来的浮点运算顺序。 */
    private fun LineBox.overflows(bottom: Float, limit: Float, trailing: Float = 0f): Boolean =
        bottom + trailing > limit && (bottomEdge == null || bottom - bottomEdge.value + trailing > limit)

    private fun lineWouldBreak(box: LineBox, endings: List<PreparedBox>, emphasis: HorizontalEmphasisBounds?): Boolean {
        if (!draft.hasContent) return false
        val trailing = tailExtent(box.height, endings) + cloneBottom(endings)
        return lineOverflows(box, trailing, emphasis)
    }

    private fun lineOverflows(box: LineBox, trailing: Float, emphasis: HorizontalEmphasisBounds?): Boolean {
        val top = flowTop(trimMargin = false)
        return box.overflows(top + box.height, height + fitPolicy.tolerance, trailing) ||
            (emphasis != null && top + emphasis.bottom > height)
    }

    /** 首字与正文前 N 行一次占位；首字只追加一次来源，后续行走普通 [line]。 */
    fun dropCap(layout: DropCapLayout, box: FlowBox, endings: List<PreparedBox>) {
        checkCancellation()
        val bodyHeight = layout.firstLines.sumOf { it.box.height.toDouble() }.toFloat()
        val groupHeight = maxOf(bodyHeight, layout.cap.line.rect.height)
        if (groupHeight <= 0f) return
        val (top, topTrim) = place(LineBox(0f, groupHeight), endings)
        placeLine(layout.cap, box.left, top, 0f)
        var cursor = top
        for (measured in layout.firstLines) {
            checkCancellation()
            placeLine(measured, box.left, cursor, 0f)
            cursor += measured.box.height
        }
        draft.bottomEdge = layout.firstLines.lastOrNull()?.box?.bottomEdge
        publishStable()
    }

    private fun placeLine(measured: MeasuredLine, left: Float, top: Float, topTrim: Float,
        groupId: Int? = currentPaintGroupId()) {
        val line = measured.line
        val box = measured.box
        if (topTrim > 0f) draft.trimBaseline = box.paintBaseline
        val baseline = top + box.ascent - topTrim
        val delta = Offset(left, baseline - line.baseline)
        val origin = line.layoutOrigin + delta
        val rect = line.rect.copy(
            left = line.rect.left + left,
            top = top,
            right = line.rect.right + left,
            bottom = top + box.height - topTrim,
        )
        val order = draft.nextOrder()
        draft.lines += line.copy(
            rect = rect, baseline = baseline, layoutOrigin = origin,
            textTopTrim = topTrim,
            paintGroupId = groupId, paintOrder = order,
        )
        for (ruby in measured.rubies) {
            val point = ruby.origin + delta
            // 注音贴着基字定位。负上边距首片允许注音伸入页边，不移动基字或增加行高。
            val above = point.y < 0f && activeBands.any { !it.continued && it.box.marginTop < 0f }
            draft.rubies += ReaderRuby(
                ruby.layout, point, ruby.baseStart, ruby.baseEnd, draft.lines.lastIndex, ruby.style,
                marginEdges = if (above) CssBleed(top = true) else noBleed,
            )
        }
        val imageDelta = Offset(origin.x, delta.y)
        for (image in measured.images) placeInlineImage(image, imageDelta, groupId)
        placeInlineBoxes(measured.boxes, imageDelta, groupId)
        val margins = if (rect.left < 0f || rect.right > width)
            activeBands.lastOrNull()?.band?.margin?.marginEdges(rect, width)?.copy(top = false) ?: noBleed
        else noBleed
        addTextSlice(line.copy(paintGroupId = groupId, paintOrder = order), origin, delta.y, measured, margins)
        draft.appendSource(measured.sourceText)
        draft.recordAnchors(line.firstCfi, line.endCfi)
        offset = line.endOffset
    }

    private fun placeInlineBoxes(boxes: List<MeasuredInlineBox>, delta: Offset, groupId: Int?, clip: Rect? = null) {
        for (placed in boxes) {
            checkCancellation()
            val atomic = placed.box
            val bounds = placed.rect.translate(delta)
            if (clip != null && (bounds.right <= clip.left || bounds.left >= clip.right ||
                    bounds.bottom <= clip.top || bounds.top >= clip.bottom)
            ) continue
            val anchor = atomic.domPath?.let { cfi.pointAt(it) }
            // 祖先已由父组合成；这里只消费盒自身 opacity，避免重复累计 effectiveOpacity。
            val owner = atomicGroup(atomic.style, bounds, groupId)
            val boxGroup = owner.id
            draft.inlineBoxes += ReaderInlineBox(
                atomic.anchorOffset, atomic.domPath, anchor, bounds, atomic.content != null, boxGroup,
                contentCfi = atomic.content?.firstCfi, paintOrder = draft.paintOrder,
            )
            val margins = activeBands.lastOrNull()?.band?.margin?.marginEdges(bounds, width) ?: noBleed
            addGroupDecoration(atomic.style, owner, clip, marginEdges = margins)
            val content = atomic.content ?: continue
            val contentGroup = content.clip?.let { contentClip ->
                val id = nextPaintGroupId++
                draft.floatPaintGroups += ReaderPaintGroup(id, boxGroup, 1f, draft.nextOrder(),
                    contentClip = contentClip.translate(bounds.topLeft))
                id
            } ?: boxGroup
            content.flex?.let {
                placeInlineFlex(it, bounds.topLeft + Offset(content.left, content.top), contentGroup)
            }
            var top = bounds.top + content.top
            for (line in content.lines) {
                placeInlineContentLine(line, bounds.left + content.left, top, contentGroup)
                top += line.box.height
            }
        }
    }

    /** 格位已按弹性轴排好，宿主行负责推进来源，子项仅发布绘制与命中几何。 */
    private fun placeInlineFlex(table: MeasuredTable, start: Offset, groupId: Int) {
        for (cell in table.cells) {
            val origin = start + Offset(0f, table.inlineRowShift(cell))
            checkCancellation()
            val owner = atomicGroup(cell.style, cell.rect.translate(origin), groupId)
            addGroupDecoration(cell.style, owner)
            for (part in cell.lines) {
                checkCancellation()
                val line = part.line.translated(origin).copy(paintGroupId = owner.id, paintOrder = draft.nextOrder())
                draft.tableLines += line
                addInlineBackgrounds(line, Offset(line.layoutOrigin.x, line.baseline), part.inlineBackgrounds)
                addTableSlice(line, line.rect, hasInlineDecoration = part.inlineBackgrounds.isNotEmpty())
                placeInlineBoxes(part.boxes, origin, owner.id)
                for (image in part.images) placeInlineImage(image, origin, owner.id)
            }
        }
    }

    /** 内部行只发布独立几何和绘制带；来源及正文流位置已由宿主的原子标记一次消费。 */
    private fun placeInlineContentLine(measured: MeasuredLine, left: Float, top: Float, groupId: Int?) {
        checkCancellation()
        val line = measured.line
        val delta = Offset(left, top + measured.box.ascent - line.baseline)
        val origin = line.layoutOrigin + delta
        val order = draft.nextOrder()
        draft.tableLines += line.translated(delta).copy(
            rect = Rect(line.rect.left + left, top, line.rect.right + left, top + measured.box.height),
            paintGroupId = groupId, paintOrder = order,
        )
        addTextSlice(line.copy(paintGroupId = groupId, paintOrder = order), origin, delta.y, measured)
        for (ruby in measured.rubies) {
            val point = ruby.origin + delta
            draft.slices += ReaderTextSlice(ruby.layout, point, point.y, point.y + ruby.layout.size.height,
                groupId, draft.nextOrder())
        }
        val imageDelta = Offset(origin.x, delta.y)
        for (image in measured.images) placeInlineImage(image, imageDelta, groupId)
        placeInlineBoxes(measured.boxes, imageDelta, groupId)
    }

    /** 列共用一个纵向流片段；只有列带超宽或列长超高时才按本页余高重排。 */
    fun vertical(measured: MeasuredVerticalParagraph, box: FlowBox, specifiedHeight: Float?, endings: List<PreparedBox>) {
        checkCancellation()
        if (publicationSpecialAxis) {
            val length = measured.pageColumnLength
            if (length != null) {
                pageColumns(measured.publicationInitialColumns, box, length, endings)
                return
            }
            if (draft.verticalWidth > 0f) writePage()
            publicationVertical(measured, box, specifiedHeight, endings)
            return
        }
        advanceLeading()
        var layout = verticalLayout(measured, specifiedHeight, endings)
        if (layout.chunks.isEmpty()) return
        if (draft.hasContent && flowTop(false) + layout.extent + tailExtent(layout.extent, endings) +
            cloneBottom(endings) > height + fitPolicy.tolerance
        ) {
            writePage()
            if (!trimTextEdges) clearMargin()
            layout = verticalLayout(measured, specifiedHeight, endings)
        }
        // 冻结绘制按拆列片的流占高裁剪；带竖排注音的段落仍允许越出内容盒。
        val clip = layout.split && measured.initialColumns.none { it.line.verticalRubies.isNotEmpty() }
        for ((index, chunk) in layout.chunks.withIndex()) {
            checkCancellation()
            if (index > 0) writePage()
            placeVerticalChunk(chunk, box, layout, if (index == layout.chunks.lastIndex) endings else emptyList(), clip)
            publishStable()
        }
    }

    private fun verticalLayout(
        measured: MeasuredVerticalParagraph, specifiedHeight: Float?, endings: List<PreparedBox>,
    ): VerticalPageLayout {
        val tail = bottomInsets(endings)
        // 按本页实际余高重排，列长下限仍放不下时交给上层换页。
        val available = (height - flowTop(false) - tail).coerceAtLeast(0f)
        val initial = measured.initialColumns
        val initialHeight = maxOf(initial.maxOfOrNull { it.line.rect.height } ?: 0f, specifiedHeight ?: 0f)
        val usableWidth = if (measured.usesReaderStyle) measured.box.width else width.toFloat()
        val split = initialHeight > available + fitPolicy.tolerance ||
            initial.sumOf { it.line.rect.width.toDouble() } > usableWidth + fitPolicy.tolerance
        val columns = if (split) measured.measure(available) else initial
        if (columns.isEmpty()) return VerticalPageLayout(emptyList(), 0f, split)
        val longest = columns.maxOf { it.line.rect.height }
        // 非空页按真实列高试放，避免 3em 下限超过页底余高时文字被裁掉。
        val preserveColumnHeight = measured.usesReaderStyle && draft.hasContent ||
            activeBands.any { it.band.container?.clone == true }
        val extent = if (split) {
            if (preserveColumnHeight) longest else minOf(available, longest)
        } else maxOf(longest, specifiedHeight ?: 0f)
        return VerticalPageLayout(if (split) verticalChunks(columns, usableWidth) else listOf(columns), extent, split)
    }

    private fun verticalChunks(columns: List<MeasuredLine>, maxWidth: Float): List<List<MeasuredLine>> = buildList {
        var start = 0
        var usedWidth = 0f
        for ((index, measured) in columns.withIndex()) {
            checkCancellation()
            val columnWidth = measured.line.rect.width
            if (index > start && usedWidth + columnWidth > maxWidth) {
                add(columns.subList(start, index))
                start = index
                usedWidth = 0f
            }
            usedWidth += columnWidth
        }
        if (start < columns.size) add(columns.subList(start, columns.size))
    }

    private fun placeVerticalChunk(
        columns: List<MeasuredLine>, box: FlowBox, layout: VerticalPageLayout, endings: List<PreparedBox>, clip: Boolean,
    ) {
        val (top) = place(LineBox(0f, layout.extent, trimMargin = trimTextEdges), endings, omitLeading = layout.split)
        val bounds = if (clip) Rect(0f, top, width.toFloat(), top + layout.extent) else null
        appendVerticalColumns(columns, box, top, bounds)
    }

    private fun appendVerticalColumns(
        columns: List<MeasuredLine>, box: FlowBox, top: Float, clip: Rect?, recolumned: Boolean = false,
    ) {
        val fragment = clip?.let { ReaderVerticalFragment(columns.first().line.firstOffset, columns.last().line.endOffset, it, recolumned) }
        val bandWidth = columns.sumOf { it.line.rect.width.toDouble() }.toFloat()
        val slack = (box.width - bandWidth).coerceAtLeast(0f)
        val bandLeft = box.left + when {
            box.centerVerticalText -> slack / 2f
            columns.first().line.writingMode == CssWritingMode.VerticalRl -> slack
            else -> 0f
        }
        var cursor = 0f
        for (measured in columns) {
            checkCancellation()
            val line = measured.line
            val x = if (line.writingMode == CssWritingMode.VerticalRl)
                bandLeft + bandWidth - cursor - line.rect.width else bandLeft + cursor
            val dy = if (box.centerVerticalText) (box.height - line.rect.height).coerceAtLeast(0f) / 2f else 0f
            val delta = Offset(x, top + dy)
            val groupId = currentPaintGroupId()
            val order = draft.nextOrder()
            draft.lines += line.translated(delta).copy(paintGroupId = groupId, paintOrder = order).withVerticalFragment(fragment)
            for (image in measured.images) draft.images += image.withGeometry(
                rect = image.rect.translate(delta), paintGroupId = groupId, paintOrder = draft.nextOrder(),
            )
            draft.appendSource(measured.sourceText)
            draft.recordAnchors(line.firstCfi, line.endCfi)
            offset = line.endOffset
            cursor += line.rect.width
        }
        draft.bottomEdge = null
    }

    /** 整页正文共用一份页高，列从右往左消耗剩余宽度。换页只切在两列之间。 */
    private fun pageColumns(
        columns: List<MeasuredLine>, box: FlowBox, length: Float, endings: List<PreparedBox>,
    ) {
        if (draft.hasContent && draft.verticalWidth == 0f) writePage()
        leading = 0f
        clearMargin()
        val top = activeBands.sumOf { (it.box.marginTop + it.box.insetTop).toDouble() }.toFloat()
        // 每个竖排段落都占用完整横向内缩，包含从文档根继承下来的左右留白。
        val inset = width - box.width
        var start = 0
        while (start < columns.size) {
            checkCancellation()
            val available = box.width - draft.verticalWidth
            var band = 0f
            var end = start
            while (end < columns.size) {
                val next = band + columns[end].line.rect.width
                if (next > available + .01f && (end > start || draft.verticalWidth > 0f)) break
                band = next
                end++
            }
            if (end != start) {
                cloneLeading = 0f
                val left = box.left + (available - band).coerceAtLeast(0f)
                val rect = Rect(left, top, left + band, top + length)
                columnBands(box, rect, endings)
                val slice = columns.subList(start, end)
                val clip = rect.takeUnless { slice.any { it.line.verticalRubies.isNotEmpty() } }
                appendVerticalColumns(slice, box.copy(left = left, width = band), top, clip)
                draft.verticalWidth += band + inset
                flowPosition += height - used
                used = height.toFloat()
                acceptedEnds = endings.toSet()
                start = end
            }
            if (start < columns.size) writePage()
            publishStable()
        }
    }

    /** 逐层还原当前页的边框盒，父框只合并本页实际占用的列，不覆盖旁边的原文。 */
    private fun columnBands(box: FlowBox, rect: Rect, endings: List<PreparedBox>) {
        var top = 0f
        var bottom = height.toFloat()
        for (active in activeBands) {
            checkCancellation()
            val band = active.band
            val range = draft.bands[band]
            val previous = range?.columnBox
            top += active.box.marginTop
            bottom -= active.box.marginBottom
            val left = rect.left - (box.left - band.left)
            val right = rect.right + (band.left + band.width - box.left - box.width)
            val bounds = Rect(minOf(left, previous?.left ?: left), top,
                maxOf(right, previous?.right ?: right), maxOf(top, bottom))
            draft.bands[band] = BandRange(bounds.top, bounds.bottom, true, true,
                range?.order ?: draft.nextOrder(), publication = true, columnBox = bounds)
            active.pendingTop = false
            active.hasFlowContent = true
            if (active.box in endings) active.sliceEnded = true
            if (active.pendingPositioned.isNotEmpty()) releasePositioned(active)
            top += active.box.insetTop
            bottom -= active.box.insetBottom
        }
    }

    private fun publicationVertical(
        measured: MeasuredVerticalParagraph, box: FlowBox, specifiedHeight: Float?, endings: List<PreparedBox>,
    ) {
        if (measured.usesReaderStyle && draft.hasContent && height - used < measured.minimumColumnLength &&
            measured.initialColumns.any { it.line.rect.height > height - used }) writePage()
        val slices = publicationSlices(measured, specifiedHeight, endings)
        if (slices.isEmpty()) return
        if (draft.hasContent && used + slices.first().height > height + 2f) writePage()
        val starts = activeBands.filter { !it.hasFlowContent }.map { it.box }.toSet()
        // 已进入片的内缩只消费一次；实际值仍保存在PreparedBox和容器身份中供画框。
        activeBands.forEach { it.pendingTop = false; if (it.box in endings) it.sliceEnded = true }
        leading = 0f
        cloneLeading = 0f
        clearMargin()
        for ((index, slice) in slices.withIndex()) {
            checkCancellation()
            if (index > 0) writePage()
            val top = used
            publicationBands(top, slice.height, slice.leading, slice.trailing, endings, starts)
            // 保留侧注的整块允许越界。其余竖排片按本片占高裁剪，负段距向外扩展边界。
            val clip = if (slice.columns.any { it.line.verticalRubies.isNotEmpty() }) null else Rect(
                0f, top + minOf(0f, slice.leading), width.toFloat(), top + slice.height - minOf(0f, slice.trailing),
            )
            appendVerticalColumns(slice.columns, box, top + slice.leading, clip, recolumned = slice.recolumned)
            publishStable()
        }
        // 冻结循环只追加与封页；全部chunk完成后才累加一次，保留中间usedHeight=0的真实页。
        used += slices.last().height
        flowPosition += slices.last().height
        acceptedEnds = endings.toSet()
    }

    private fun publicationSlices(
        measured: MeasuredVerticalParagraph, specifiedHeight: Float?, endings: List<PreparedBox>,
    ): List<PreparedSlice> {
        val initial = measured.publicationInitialColumns
        if (initial.isEmpty()) return emptyList()
        val before = leading + pendingMargin + publicationPendingTop()
        val after = endings.sumOf { it.insetBottom.toDouble() }.toFloat()
        val available = (height - used).coerceAtLeast(0f)
        val content = maxOf(initial.maxOf { it.line.rect.height }, specifiedHeight ?: 0f)
        // 横排中的独立竖排框按净宽换页。克隆时仅首片消费前文段距，每片保留框内留白。
        val frame = activeBands.lastOrNull()?.box?.takeIf {
            it in endings && it.verticalEvents == 1 && !it.hasBlockChild && it.node.style.clonesDecoration()
        }
        val totalWidth = initial.sumOf { it.line.rect.width.toDouble() }
        if (frame != null && before + content + after <= height + 2f) {
            val usableWidth = minOf(width.toFloat(), measured.box.width)
            return verticalChunks(initial, usableWidth).mapIndexed { index, chunk ->
                val top = if (index == 0) before else frame.insetTop
                val bottom = if (chunk.last() === initial.last()) after else frame.insetBottom
                PreparedSlice(chunk, top + content + bottom, top, bottom, false)
            }
        }
        // 普通长章维持正式入口按整页重分列的约定。
        if (totalWidth <= width + 2f && content <= available + 2f) {
            return listOf(PreparedSlice(initial, before + content + after, before, after, false))
        }
        val length = measured.publicationColumnLength(available, before)
        val columns = measured.measurePublicationColumn(length)
        if (columns.isEmpty()) return emptyList()
        val extent = minOf(available, before + columns.maxOf { it.line.rect.height } + after)
        return verticalChunks(columns, width.toFloat()).map { PreparedSlice(it, extent, 0f, 0f, true) }
    }

    private fun publicationPendingTop(): Float = activeBands.sumOf {
        if (it.pendingTop) it.box.insetTop.toDouble() else 0.0
    }.toFloat()

    private fun consumePublicationTop() {
        if (!publicationSpecialAxis) return
        leading += publicationPendingTop()
        activeBands.forEach { it.pendingTop = false }
    }

    /** 冻结_containerFlowBounds；续片只有clone才封到页底，真实首末不由页高推断。 */
    private fun publicationBands(
        y: Float, extent: Float, sliceLeading: Float, sliceTrailing: Float, endings: List<PreparedBox>,
        starts: Set<PreparedBox> = activeBands.filter { !it.hasFlowContent }.map { it.box }.toSet(),
    ) {
        for (active in activeBands) {
            checkCancellation()
            val range = draft.bands[active.band]
            if (range?.ends == true) continue
            val first = active.box in starts
            val last = active.box in endings
            val top = if (first) y + sliceLeading - active.box.insetTop else y
            val bottom = y + extent - if (last) sliceTrailing - active.box.insetBottom else 0f
            draft.bands[active.band] = if (range == null) {
                BandRange(top, maxOf(top, bottom), first, last, draft.nextOrder(), publication = true)
            } else range.copy(bottom = maxOf(range.top, bottom), ends = last)
            if (active.pendingPositioned.isNotEmpty()) releasePositioned(active)
            active.hasFlowContent = true
        }
    }

    private fun placeImage(
        block: PreparedBox?, height: Float, endings: List<PreparedBox>, edges: CssBleed, first: Boolean,
    ): Float {
        val (placed) = place(LineBox(0f, height), endings, allowOverflow = pageFillingOverflowContainer())
        if (block == null) return placed
        if (first && edges.top) {
            // 章首图抵消祖先间距，仅保留图片自己的上边距。作者盒的自然高度仍由原始流计算。
            val top = block.band.paper.top + block.marginTop + block.insetTop
            if (!edges.bottom) {
                // 三边出血只移动头图，正文仍保留 body 的顶部内距。
                val inset = if (edges.left && edges.right)
                    activeBands.firstOrNull { it.box.node.tag == "body" }?.box?.insetTop ?: 0f
                else 0f
                used += top - placed + inset
            }
            return top
        }
        return if (edges.bottom) block.band.paper.bottom - height else placed
    }

    /** 章首通栏图下的纯色背景跟随图片延伸，正文和边框仍按原盒排版。 */
    private fun bleedBannerBackdrop(rect: Rect) {
        val active = activeBands.lastOrNull {
            it.band.color != null || it.band.backgroundImage != null || it.band.gradient != null
        } ?: return
        val band = active.band
        if (active.box.node.style.hasDeclaredBleed || !band.canExtendBehindBanner(rect, width)) return
        val range = draft.bands[band] ?: return
        draft.bands[band] = range.copy(bannerBleed = bannerEdges)
    }

    /** 页顶开始且恰好铺满页高、允许溢出可见的容器内，尾部图片在页底裁切而不另起一页。 */
    private fun pageFillingOverflowContainer(): Boolean = activeBands.any { active ->
        val box = active.box
        val style = box.node.style
        if (active.continued || box.node.tag == "html" || box.node.tag == "body" || style.height == null ||
            style.overflow.clipsY || active.start - box.insetTop > .5f
        ) false else abs(box.insetTop + box.resolveHeight(0f) + box.insetBottom - height) <= .5f
    }

    // 链接和图片本身可能都没有外边距，实际越界来自外层块。只放开越界的水平方向。
    private fun imageMarginEdges(rect: Rect): CssBleed {
        if (rect.left >= 0f && rect.right <= width) return noBleed
        val left = rect.left < 0f && activeBands.any { it.band.margin.left.resolve(width.toFloat()) < 0f }
        val right = rect.right > width && activeBands.any { it.band.margin.right.resolve(width.toFloat()) < 0f }
        return if (left || right) CssBleed(left = left, right = right) else noBleed
    }

    fun image(node: StyledElement, image: ResolvedImage, box: FlowBox, layoutWidth: Float, endings: List<PreparedBox>) {
        checkCancellation()
        if (image.size.width <= 0f || image.size.height <= 0f) return
        val previousDraft = draft
        val previousBottom = used
        val block = activeBands.lastOrNull()?.box
        val first = pages.isEmpty() && !draft.hasContent
        val edges = block?.band?.bleed?.inFlow(first) ?: noBleed
        val top = placeImage(block, image.size.height, endings, edges, first)
        draft.bottomEdge = null
        val free = box.width - image.size.width
        val rtl = node.style.direction == CssDirection.Rtl
        val x = box.left + when (node.style.textAlign) {
            CssTextAlign.Center -> free / 2f
            CssTextAlign.Right -> free
            CssTextAlign.End -> if (rtl) 0f else free
            CssTextAlign.Start, CssTextAlign.Justify -> if (rtl) free else 0f
            CssTextAlign.Left -> 0f
        }
        val path = node.sourcePath
        val anchor = path?.let { cfi.pointAt(it) }
        val contentRect = Rect(Offset(x, top), image.size)
        if (first && edges == bannerEdges) bleedBannerBackdrop(contentRect)
        val layoutRect = Rect(x, top, x + layoutWidth, top + image.size.height)
        val order = draft.nextOrder()
        val margins = imageMarginEdges(contentRect)
        if (block != null && (node.style.transforms.isEmpty() || edges.any || margins.any)) {
            val before = if (draft === previousDraft) previousBottom else 0f
            draft.blockImageClips[order] = ReaderBlockImageClip(
                maxOf(top - before, block.insetTop), block.insetTop, block.insetBottom,
                edges, block.band.paper,
                block.band.backgroundBox?.takeIf { block.node === node && it.radius != null },
                marginEdges = margins,
            )
        }
        val created = ReaderImage(
            offset, path, anchor, image.path, layoutRect, image.bitmap,
            currentPaintGroupId(), order,
            drawRect = contentRect.takeUnless { it == layoutRect },
        )
        created.imageFit = image.readerImageFit()
        draft.images += created
        draft.recordAnchors(anchor, anchor)
        publishStable()
    }

    /** 浮图不增加行高。先确定所在页，再消费混排图片的原文占位。 */
    fun floatImage(float: PreparedFloatImage) {
        val node = float.node
        val image = float.image
        // 纯图片段的浮图在正文侧至少留 8px，混排图片和组件内的头像沿用作者间距。
        val gap = if (layoutContract == ChapterLayoutContract.FrozenPublication &&
            activeBands.lastOrNull()?.box?.node?.tag == "p" && float.inlineAnchor == null) 8f else null
        val (owner, origin, band) = placeFloat(node.style, float.box, image.size, imageGap = gap)
        val path = node.sourcePath
        val anchor = path?.let { cfi.pointAt(it) }
        val anchorOffset = float.inlineAnchor ?: if (float.sourceText.startsWith(' ')) offset + 1 else offset
        val created = ReaderImage(
            anchorOffset, path, anchor, image.path, Rect(origin, image.size), image.bitmap, owner.id, draft.nextOrder(),
        )
        created.imageFit = image.readerImageFit()
        created.hasFloatMarker = float.inlineAnchor != null || float.sourceText.isNotEmpty()
        if (float.sourceText.isNotEmpty()) {
            draft.appendSource(float.sourceText)
            offset += float.sourceText.length
        }
        draft.images += created
        addGroupDecoration(node.style, owner)
        addFloat(band)
        draft.recordAnchors(anchor, anchor)
        publishStable()
    }

    // 同排各列共用起点，不能按较短的题签裁页首留白。末排还要预留框底内距和边框。
    fun beginFloatRow(columns: List<PreparedFloatBox>) {
        if (columns.isEmpty()) return
        val extent = columns.maxOf { column ->
            val style = column.node.style
            val width = column.containingBox.width
            val inset = BoxInsets(style, width)
            style.margin.top.resolve(width) + inset.top + column.contentSize.height + inset.bottom +
                style.margin.bottom.resolve(width).coerceAtLeast(0f)
        } + bottomInsets(columns.last().endings)
        val limit = height + fitPolicy.tolerance
        if (draft.hasContent && flowTop(false) + extent > limit && extent <= limit) breakPage()
        if (draft.hasContent) return
        val active = activeBands.last()
        val excess = flowTop(false) + extent - limit
        // 首块的上距可能已折叠到祖先，读原始边距并保留框内的上内距。
        val margin = active.box.node.style.margin.top.resolve(active.band.width)
        val trim = minOf(excess, active.startLeading, margin, leading)
        if (trim <= 0f) return
        leading -= trim
        activeBands[activeBands.lastIndex] = active.copy(start = active.start - trim, startLeading = active.startLeading - trim)
    }

    fun floatBox(float: PreparedFloatBox) {
        if (float.blockPages.size > 1) {
            placeFloatPart(FloatContinuation(float))
            publishStable()
            return
        }
        val style = float.node.style
        val (owner, origin, band) = placeFloat(style, float.containingBox, float.contentSize)
        decorateFloat(float, owner, band.left, band.right - band.left)
        placeFloatContent(float, origin, owner.id)
        val text = float.paragraph?.paragraph?.text?.text
        val glyphSize = if (style.width == null && float.node.tag == "span" && !text.isNullOrBlank() &&
            justifyGraphemeBoundaries(text, checkCancellation).size == 2) style.fontSize else 0f
        addFloat(band.copy(singleGlyphSize = glyphSize))
        publishStable()
    }

    private fun placeFloatPart(flow: FloatContinuation) {
        val float = flow.box
        val index = flow.next++
        val page = float.blockPages[index]
        val size = Size(float.contentSize.width, page.flowExtent)
        val (owner, origin, band) = placeFloat(float.node.style, float.containingBox, size, index > 0)
        val last = index == float.blockPages.lastIndex
        val before = draft.tableBorders.size
        decorateFloat(float, owner, band.left, band.right - band.left)
        if (draft.tableBorders.size > before) {
            val borders = draft.tableBorders
            borders[borders.lastIndex] = borders.last().copy(starts = index == 0, ends = last,
                clone = float.node.style.clonesDecoration())
        }
        val following = offset
        placeSubPage(page, origin, owner.id, reserveSubPage(page))
        offset = maxOf(following, float.blockPages.last().endOffset)
        if (last) draft.appendSource(flow.deferred) else draft.continuations += flow
        addFloat(if (last) band else band.copy(bottom = height.toFloat()))
    }

    private fun finishFloatPages(side: CssFloat? = null) {
        while (draft.continuations.any { side == null || it.box.node.style.float == side }) writePage()
    }

    private data class PlacedFloat(val owner: ReaderPaintGroup, val origin: Offset, val band: FloatBand)

    /** 绕排使用外边距盒，装饰使用边框盒，内容原点只叠加一次边距。 */
    private fun placeFloat(style: CssStyle, box: FlowBox, size: Size, continued: Boolean = false, imageGap: Float? = null): PlacedFloat {
        checkCancellation()
        val margin = style.margin
        val marginLeft = margin.left.resolve(box.width)
        val marginTop = margin.top.resolve(box.width)
        val marginBottom = margin.bottom.resolve(box.width)
        val left = style.padding.left.resolve(box.width) + style.border.left.effectiveWidth
        val top = style.padding.top.resolve(box.width) + style.border.top.effectiveWidth
        val borderWidth = left + size.width + style.padding.right.resolve(box.width) + style.border.right.effectiveWidth
        val borderHeight = top + size.height + style.padding.bottom.resolve(box.width) + style.border.bottom.effectiveWidth
        val side = if (style.float == CssFloat.Right) FloatSide.Right else FloatSide.Left
        val marginRight = margin.right.resolve(box.width)
        val leftSpace = if (imageGap != null && side == FloatSide.Right) maxOf(marginLeft, imageGap) else marginLeft
        val rightSpace = if (imageGap != null && side == FloatSide.Left) maxOf(marginRight, imageGap) else marginRight
        val outerWidth = leftSpace + borderWidth + rightSpace
        val outerHeight = marginTop + borderHeight + marginBottom
        val painted = outerHeight - minOf(0f, marginBottom)
        fun locate(): FloatPlacement {
            val requested = if (continued) cloneLeading else flowTop(trimMargin = false)
            // 空页首部折叠的正外边距只使用浮动框放下后剩余的空间。
            val start = if (draft.hasContent) requested else minOf(requested, maxOf(cloneLeading, height - painted))
            return floats.place(start, outerWidth, outerHeight, side, box.left, box.left + box.width)
        }
        var placement = locate()
        // 碰撞可能把图片推到页底。负下边距只缩短绕排范围，分页仍需容纳完整边框。
        // 对侧可能连续占满多页，直到两框能并排或前框已排完才落位。
        while (!continued && placement.top + painted > height + fitPolicy.tolerance && draft.hasContent) {
            writePage()
            placement = locate()
        }
        val corner = Offset(placement.left + leftSpace, placement.top + marginTop)
        val owner = floatPaintGroup(style, Rect(corner, Size(borderWidth, borderHeight)))
        val band = FloatBand(placement.left, placement.top, placement.left + outerWidth, placement.top + outerHeight, side)
        return PlacedFloat(owner, corner + Offset(left, top), band)
    }

    private fun decorateFloat(float: PreparedFloatBox, owner: ReaderPaintGroup, left: Float, outerWidth: Float) {
        val style = float.node.style
        val box = float.containingBox
        val bleed = if (style.bleed.left || style.bleed.right) {
            CssBleed(left = style.bleed.left, right = style.bleed.right)
                .atSides(left - box.bodyMarginLeft, left + outerWidth + box.bodyMarginRight, width)
        } else noBleed
        val rect = owner.borderBox
        val clip = if (!bleed.any && style.transforms.isEmpty()) Rect(
            minOf(0f, rect.left), rect.top, maxOf(width.toFloat(), rect.right), rect.bottom,
        ) else null
        addGroupDecoration(style, owner, clip, bleed, style.margin.marginEdges(rect, width))
    }

    private fun placeFloatContent(float: PreparedFloatBox, origin: Offset, groupId: Int) {
        val style = float.node.style
        var lineTop = origin.y
        // 单行色标的行盒高于声明内容时，均分可用的上下内边距，避免白字落到色块外。
        val line = float.paragraph?.lines?.singleOrNull()
        if (line != null && style.backgroundColor != null && line.box.height > float.contentSize.height) {
            val shift = (line.box.height - float.contentSize.height) / 2f
            val available = float.containingBox.width
            if (shift <= minOf(style.padding.top.resolve(available), style.padding.bottom.resolve(available))) {
                lineTop -= shift
            }
        }
        for (measured in float.paragraph?.lines.orEmpty()) {
            checkCancellation()
            placeLine(measured, origin.x, lineTop, 0f, groupId)
            lineTop += measured.box.height
        }
        float.blockPages.singleOrNull()?.let { page ->
            placeSubPage(page, origin, groupId, reserveSubPage(page))
        }
    }

    private fun addFloat(float: FloatBand) {
        draft.hasFloats = true
        floats.add(float)
        val owner = activeBands.lastOrNull { it.band.overflow == CssOverflow.ScrollContainer } ?: return
        if (owner.box.node.style.height == null) owner.floatBottom = maxOf(owner.floatBottom, float.bottom)
    }

    fun registerFixed(event: PreparedPositioned) {
        fixed += event
    }

    /** 父框首片尚未落页时暂存标签，避免在页尾先提交位置、再把父框移到下一页。 */
    fun positioned(event: PreparedPositioned) {
        checkCancellation()
        val owner = event.owner?.let { box -> activeBands.lastOrNull { it.box === box } }
        if (owner != null && owner.band !in draft.bands) {
            owner.pendingPositioned = owner.pendingPositioned + event
            return
        }
        reservePositioned(event, flowTop(false))
    }

    private fun releasePositioned(active: ActiveBand) {
        if (active.pendingPositioned.isEmpty()) return
        val top = draft.bands[active.band]?.top?.plus(active.box.insetTop) ?: flowTop(false)
        for (event in active.pendingPositioned) reservePositioned(event, top)
        active.pendingPositioned = emptyList()
    }

    private fun reservePositioned(event: PreparedPositioned, top: Float) {
        draft.positioned += PositionedPlacement(event, top, reserveSubPage(event.page))
    }

    /** 位置不影响流高和页边决策。封页时祖先片段高度已确定，再解算百分比与 bottom。 */
    private fun placePositioned() {
        for (event in fixed) {
            if (draft.positioned.none { it.event === event }) {
                draft.positioned += PositionedPlacement(event, 0f, reserveSubPage(event.page, repeat = true))
            }
        }
        if (draft.positioned.isEmpty()) return
        for (placed in draft.positioned) {
            checkCancellation()
            val event = placed.event
            val band = event.owner?.band
            val range = band?.let(draft.bands::get)
            val bounds = when {
                band == null -> event.viewport
                range == null -> band.paddingBounds(placed.staticTop, placed.staticTop)
                else -> band.paddingBounds(range.top, range.bottom)
            }
            val group = if (range == null) null else band?.ownerGroupId
            placeSubPage(event.page, event.origin(bounds, placed.staticTop), group, placed.order,
                fixedToPaper = event.style.position == CssPosition.Fixed)
        }
        draft.restoreLineOrder()
    }

    private fun reserveSubPage(page: ReaderPage, repeat: Boolean = false): Int {
        val lastOrder = (page.lines.map { it.paintOrder } + page.tableLines.map { it.paintOrder } +
            page.textSlices.map { it.paintOrder } + page.images.map { it.paintOrder } +
            page.backgrounds.map { it.paintOrder } + page.borders.map { it.paintOrder } +
            page.inlineBoxes.map { it.paintOrder } + page.galleries.map { it.paintOrder } +
            page.paintGroups.map { it.order } + page.tableFlowLines.map { it.order }).maxOrNull() ?: 0
        val firstOrder = draft.nextOrder()
        // 注音使用宿主行 order + 1；保留原整数间隔，不能把已用 order 压缩排序。
        draft.paintOrder += lastOrder + 1
        // 固定层多页复绘只重用几何与来源，不反复消费原文、页首锚点或章节偏移。
        if (repeat) return firstOrder
        draft.appendSource(page.sourceText)
        draft.recordAnchors(page.firstCfi, page.endCfi)
        offset = page.endOffset
        return firstOrder
    }

    /** 单页子块复用正式分页产物；只平移几何和绘制身份，不重建文字或来源。 */
    private fun placeSubPage(
        page: ReaderPage, origin: Offset, parentGroup: Int?, firstOrder: Int, fixedToPaper: Boolean = false,
    ) {
        val groupIds = page.paintGroups.associate { it.id to nextPaintGroupId++ }
        val groupFor: (Int?) -> Int? = { id -> id?.let(groupIds::getValue) ?: parentGroup }
        val orderFor: (Int) -> Int = { firstOrder + it }
        for (group in page.paintGroups) {
            checkCancellation()
            draft.floatPaintGroups += group.copy(
                id = groupIds.getValue(group.id), parentId = groupFor(group.parentId), order = orderFor(group.order),
                borderBox = group.borderBox.translate(origin), contentClip = group.contentClip?.translate(origin),
                scrollRect = group.scrollRect?.translate(origin),
                fixedToPaper = fixedToPaper || group.fixedToPaper,
            )
        }
        placeFloatPageText(page, origin, groupFor, orderFor)
        placeFloatPageDecoration(page, origin, groupFor, orderFor)
        draft.galleries += page.galleries.map {
            it.copy(rect = it.rect.translate(origin), paintGroupId = groupFor(it.paintGroupId), paintOrder = orderFor(it.paintOrder))
        }
    }

    private fun placeFloatPageText(page: ReaderPage, origin: Offset,
        groupFor: (Int?) -> Int?, orderFor: (Int) -> Int) {
        fun ReaderLine.placed(): ReaderLine = translated(origin).copy(
            paintGroupId = groupFor(paintGroupId), paintOrder = orderFor(paintOrder),
        )
        val lineBase = draft.lines.size
        draft.lines += page.lines.map { it.placed() }
        draft.tableLines += page.tableLines.map { it.placed() }
        for (flow in page.tableFlowLines) {
            if (flow.cells.isEmpty()) continue
            draft.tableFlowLines += flow.copy(
                bottom = flow.bottom + origin.y, order = orderFor(flow.order), paintGroupId = groupFor(flow.paintGroupId),
                cells = flow.cells.map { it.copy(rect = it.rect.translate(origin), order = orderFor(it.order)) },
            )
        }
        draft.slices += page.textSlices.map { slice ->
            slice.copy(origin = slice.origin + origin, top = slice.top + origin.y, bottom = slice.bottom + origin.y,
                paintGroupId = groupFor(slice.paintGroupId), paintOrder = orderFor(slice.paintOrder),
                tableSources = slice.tableSources.map { it.placed() })
        }
        draft.rubies += page.rubies.map { it.copy(origin = it.origin + origin, lineIndex = it.lineIndex + lineBase) }
        draft.inlineBoxes += page.inlineBoxes.map {
            it.copy(rect = it.rect.translate(origin), paintGroupId = groupFor(it.paintGroupId), paintOrder = orderFor(it.paintOrder))
        }
    }

    private fun placeFloatPageDecoration(page: ReaderPage, origin: Offset,
        groupFor: (Int?) -> Int?, orderFor: (Int) -> Int) {
        for ((order, clip) in page.blockImageClips) draft.blockImageClips[orderFor(order)] = clip
        draft.images += page.images.map {
            it.withGeometry(rect = it.rect.translate(origin), drawRect = it.drawRect?.translate(origin),
                paintGroupId = groupFor(it.paintGroupId), paintOrder = orderFor(it.paintOrder))
        }
        draft.tableBackgrounds += page.backgrounds.map {
            it.copy(rect = it.rect.translate(origin), scrollRect = it.scrollRect?.translate(origin),
                decorationClip = it.decorationClip?.translate(origin), inlineOrder = it.inlineOrder?.let(orderFor),
                paintGroupId = groupFor(it.paintGroupId), paintOrder = orderFor(it.paintOrder))
        }
        draft.tableBorders += page.borders.map {
            it.copy(rect = it.rect.translate(origin), scrollRect = it.scrollRect?.translate(origin),
                clipBottom = it.clipBottom?.plus(origin.y), decorationClip = it.decorationClip?.translate(origin),
                inlineOrder = it.inlineOrder?.let(orderFor),
                paintGroupId = groupFor(it.paintGroupId), paintOrder = orderFor(it.paintOrder))
        }
    }

    private fun floatPaintGroup(style: CssStyle, rect: Rect): ReaderPaintGroup {
        for (active in activeBands) {
            val band = active.band
            val id = band.effectGroupId ?: continue
            if (draft.floatPaintGroups.none { it.id == id }) draft.floatPaintGroups += ReaderPaintGroup(
                id, band.parentGroupId, band.opacity, draft.nextOrder(), band.clipPath,
                band.filters, band.transforms, band.transformOriginX, band.transformOriginY,
                band.borderBox.copy(top = rect.top, bottom = rect.bottom), band.border, band.padding, band.margin,
                band.backdropFilters, zIndex = band.zIndex, overflow = band.overflow,
                roundedBox = band.backgroundBox?.takeIf { it.radius != null },
            )
        }
        return atomicGroup(style, rect, currentPaintGroupId())
    }

    private fun atomicGroup(style: CssStyle, rect: Rect, parentId: Int?): ReaderPaintGroup =
        ReaderPaintGroup(
            nextPaintGroupId++, parentId, style.opacity, draft.nextOrder(), style.clipPath,
            style.filters, style.transforms, style.transformOriginX, style.transformOriginY, rect,
            style.border, style.padding, style.margin, style.backdropFilters,
            zIndex = style.zIndex, overflow = style.overflow,
            roundedBox = style.takeIf { it.hasBorderRadius }?.readerBackgroundBox(),
        ).also { draft.floatPaintGroups += it }

    private fun addGroupDecoration(
        style: CssStyle,
        owner: ReaderPaintGroup,
        clip: Rect? = null,
        bleed: CssBleed = noBleed,
        marginEdges: CssBleed = noBleed,
    ) {
        style.readerBackground(owner.borderBox)?.let {
            draft.tableBackgrounds += it.copy(
                paintGroupId = owner.id, paintOrder = owner.order, decorationClip = clip,
                bleed = bleed, marginEdges = marginEdges,
            )
        }
        style.readerBorder(owner.borderBox)?.let {
            draft.tableBorders += it.copy(
                paintGroupId = owner.id, paintOrder = owner.order, decorationClip = clip,
                bleed = bleed, marginEdges = marginEdges,
            )
        }
    }

    fun clearFloat(clear: CssClear) {
        if (clear == CssClear.None) return
        checkCancellation()
        val wantLeft = clear == CssClear.Left || clear == CssClear.Both
        val wantRight = clear == CssClear.Right || clear == CssClear.Both
        finishFloatPages(when (clear) {
            CssClear.Left -> CssFloat.Left
            CssClear.Right -> CssFloat.Right
            else -> null
        })
        val top = flowTop(trimMargin = false)
        val target = maxOf(
            top,
            if (wantLeft) floats.maxBottom(FloatSide.Left) else top,
            if (wantRight) floats.maxBottom(FloatSide.Right) else top,
        )
        if (target > top + 0.01f) space(target - top)
        val after = flowTop(trimMargin = false)
        if (wantLeft) floats.removeSatisfiedBelow(after, FloatSide.Left)
        if (wantRight) floats.removeSatisfiedBelow(after, FloatSide.Right)
    }

    /**
     * 多栏容器按页内剩余高度填充：先求剩余内容的最小均衡列高，容纳得下时一次收束；
     * 否则按页高填满所有列，换页后从上一页游标继续，原文顺序与 CFI 不变。
     */
    fun multicol(measured: MeasuredMulticol, box: FlowBox, endings: List<PreparedBox>) {
        checkCancellation()
        if (measured.items.isEmpty()) return
        // 多栏已按整盒宽度确定列宽，不能与前一浮动重叠或临时缩窄某一行。
        if (!floats.isEmpty) {
            val top = flowTop(false)
            val bottom = floats.firstCollisionBottom(top, height.toFloat(), box.left, box.left + box.width)
            if (bottom != null) clearFloat(CssClear.Both)
        }
        advanceLeading()
        val columns = MulticolPageFlow(measured, checkCancellation)
        var cursor = MulticolCursor()
        while (true) {
            checkCancellation()
            val top = flowTop(trimMargin = false)
            if (draft.hasContent && top >= height - 1f) {
                writePage()
                if (!trimTextEdges) clearMargin()
                continue
            }
            val room = (height - top).coerceAtLeast(1f)
            val fitsAtRoom = columns.fill(cursor, room, forceProgress = false).done
            if (fitsAtRoom) {
                val balanced = columns.balancedHeight(cursor, room)
                val tail = tailExtent(balanced, endings) + cloneBottom(endings)
                var finishLimit = balanced
                if (draft.hasContent && top + balanced + tail > height + fitPolicy.tolerance) {
                    writePage()
                    if (!trimTextEdges) clearMargin()
                    continue
                }
                if (top + balanced + tail > height + fitPolicy.tolerance) {
                    // 新页也放不下尾部装饰：保留尾部空间，剩余内容顺延到下一页。
                    finishLimit = (height - top - tail).coerceAtLeast(1f)
                }
                val fill = columns.fill(
                    cursor, finishLimit + 0.01f, forceProgress = !draft.hasContent,
                )
                if (fill.pieces.isEmpty()) break
                val (bandTop) = place(LineBox(0f, fill.height), if (fill.done) endings else emptyList())
                draft.bottomEdge = null
                placeMulticolBand(measured, fill, bandTop, box)
                cursor = fill.cursor
                if (fill.done) break
                writePage()
                publishStable()
                continue
            }
            // 不可拆的嵌套栏片比页尾剩余空间高时，不能把整片压入余高再绘制到页外。
            val fill = columns.fill(cursor, room, forceProgress = !draft.hasContent)
            if (fill.pieces.isEmpty()) {
                writePage()
                if (!trimTextEdges) clearMargin()
                continue
            }
            if (fill.done) {
                val tail = tailExtent(fill.height, endings) + cloneBottom(endings)
                if (draft.hasContent && top + fill.height + tail > height + fitPolicy.tolerance) {
                    writePage()
                    if (!trimTextEdges) clearMargin()
                    continue
                }
            }
            val (bandTop) = place(LineBox(0f, fill.height), if (fill.done) endings else emptyList())
            draft.bottomEdge = null
            placeMulticolBand(measured, fill, bandTop, box)
            publishStable()
            cursor = fill.cursor
            if (fill.done) break
            writePage()
            publishStable()
        }
        publishStable()
    }

    private fun placeMulticolBand(
        measured: MeasuredMulticol,
        fill: MulticolFill,
        top: Float,
        box: FlowBox,
    ) {
        val geometry = measured.geometry
        for (piece in fill.pieces) {
            checkCancellation()
            val item = measured.items[piece.item]
            val left = box.left + geometry.leftOf(piece.column)
            var y = top + piece.top + piece.leading
            val nested = item.nested
            if (nested != null) {
                placeSubPage(nested, Offset(left, y), currentPaintGroupId(), reserveSubPage(nested))
                continue
            }
            for (index in piece.start until piece.end) {
                val line = item.lines[index]
                placeLine(line, left + item.insetLeft, y, 0f)
                y += line.box.height
            }
            val style = item.style
            val contentTop = top + piece.top + piece.leading
            val contentBottom = contentTop + item.lines.subList(piece.start, piece.end)
                .sumOf { it.box.height.toDouble() }.toFloat()
            val rect = Rect(
                left, contentTop - if (piece.start == 0) item.insetTop else 0f,
                left + geometry.columnWidth,
                contentBottom + if (piece.end == item.lines.size) item.insetBottom else 0f,
            )
            if (style.visibility == CssVisibility.Visible) {
                addBackground(style.readerBackground(rect))
                if (rect.height > 0f && (style.borderImage == null || style !== measured.element.style)) {
                    addBorder(style.readerBorder(
                        rect, starts = piece.start == 0, ends = piece.end == item.lines.size,
                    ))
                }
            }
        }
        val rule = measured.element.style.columnRule
        if (rule.style != CssBorderStyle.None && rule.style != CssBorderStyle.Hidden && rule.effectiveWidth > 0f) {
            for (column in 1 until geometry.count) {
                val center = box.left + geometry.leftOf(column) - geometry.gap / 2f
                val x = center - rule.effectiveWidth / 2f
                addBorder(ReaderBorder(
                    CssBorders(left = rule),
                    Rect(x, top, x + rule.effectiveWidth, top + fill.height),
                    starts = true,
                    ends = true,
                ))
            }
        }
        draft.bottomEdge = null
    }

    fun table(table: MeasuredTable, box: FlowBox, endings: List<PreparedBox>) {
        checkCancellation()
        if (table.rowHeights.isEmpty() || table.width <= 0f || table.height <= 0f) return
        if (draft.continuations.isNotEmpty()) clearFloat(CssClear.Both)
        advanceLeading()
        val flow = TablePageFlow(table, height.toFloat(), checkCancellation)
        while (!flow.done) {
            checkCancellation()
            val available = height + fitPolicy.tolerance - flowTop(trimMargin = false)
            // 与 place 的续框预算一致，避免选满行后整片被推到下一页。末片只补实际尾部差额。
            val reserve = cloneBottom(emptyList())
            val piece = flow.take(available - reserve, !draft.hasContent) {
                tailExtent(it, endings) + cloneBottom(endings) - reserve
            }
            if (piece == null) {
                writePage()
                continue
            }
            val (top) = place(LineBox(0f, piece.height), if (flow.done) endings else emptyList())
            addTablePiece(piece, box.left, top)
            if (!flow.done) writePage()
        }
        publishStable()
    }

    private fun addTablePiece(piece: TablePiece, left: Float, top: Float, repeated: Boolean = false) {
        val table = piece.table
        val rect = Rect(left, top, left + table.width, top + piece.height)
        val caption = table.caption
        table.flexBackdrop?.let { addBackground(it.readerBackground(rect)) }
        val bodyTop = top + piece.topCaption
        val body = rect.copy(top = bodyTop + piece.headerOffset, bottom = rect.bottom - piece.bottomCaption)
        if (caption != null && !caption.bottom) {
            addTableCaption(caption, rect.topLeft, rect, piece.source == null, repeated)
        }
        val flowOrder = draft.nextOrder()
        val cells = mutableListOf<ReaderTableCell>()
        val edges = if (table.element.style.display == CssDisplay.Table &&
            table.element.style.borderCollapse == CssBorderCollapse.Collapse) CollapsedCellEdges() else null
        if (piece.headerOffset > 0f) {
            val header = rect.copy(top = bodyTop, bottom = body.top)
            addCellArea(TableArea(piece, header, rect.bottom, header = true), cells, edges)
        }
        addCellArea(TableArea(piece, body, rect.bottom, header = false, repeated = repeated), cells, edges)
        draft.tableFlowLines += ReaderTableFlowLine(body.bottom, flowOrder, cells, currentPaintGroupId())
        if (caption != null && caption.bottom) {
            addTableCaption(caption, Offset(left, body.bottom), rect, piece.source == null, repeated)
        }
        if (!repeated) piece.source?.let {
            draft.appendSource(it)
            offset += it.length
        }
        draft.bottomEdge = null
    }

    private fun addTableCaption(
        caption: MeasuredTableCaption, origin: Offset, clip: Rect, collectSource: Boolean, repeated: Boolean,
    ) {
        val contentOrigin = origin + Offset(0f, caption.marginTop)
        val rect = caption.rect.translate(contentOrigin)
        val visible = rect.intersect(clip)
        if (visible.width <= 0f || visible.height <= 0f) return
        if (caption.style.visibility == CssVisibility.Visible) {
            addBackground(caption.style.readerBackground(visible))
            addBorder(caption.style.readerBorder(visible))
        }
        for (line in caption.lines) {
            checkCancellation()
            val pageLine = ownedTableLine(line.line.translated(contentOrigin))
            if (pageLine.rect.bottom <= clip.top || pageLine.rect.top >= clip.bottom) continue
            line.images.forEach { addTableImage(it, contentOrigin, clip) }
            addTableSlice(pageLine, clip)
            if (repeated) continue
            draft.tableLines += pageLine
            draft.recordAnchors(pageLine.firstCfi, pageLine.endCfi)
            if (!collectSource) continue
            draft.appendSource(line.sourceText)
            // 底置 caption 的原文顺序在表体之前；更新流偏移时不得倒退。
            offset = maxOf(offset, pageLine.endOffset)
        }
    }

    private val MeasuredTableCell.hidesDecoration: Boolean
        get() = empty && style.emptyCells == CssEmptyCells.Hide && style.borderCollapse == CssBorderCollapse.Separate

    private fun Rect.adjoins(next: Rect): Boolean =
        right == next.left && top == next.top && bottom == next.bottom

    /** 跨行格始终取起始行定位背景；只涂可见格，合并相邻同高区域以免重复采样。 */
    private fun addRowBackgrounds(table: MeasuredTable, origin: Offset, clip: Rect, rows: IntRange) {
        if (table.element.style.display != CssDisplay.Table) return
        var rowIndex = -1
        var background: ReaderBackground? = null
        var pending: ReaderBackground? = null
        for (cell in table.cells) {
            checkCancellation()
            if (cell.row > rows.last) break
            if (cell.row + cell.rowspan <= rows.first || cell.hidesDecoration) continue
            if (cell.row != rowIndex) {
                addBackground(pending)
                pending = null
                rowIndex = cell.row
                val row = table.rows[rowIndex]
                val top = origin.y + row.top
                val rect = Rect(origin.x + row.insetX, top, origin.x + table.width - row.insetX, top + row.height)
                // 折叠表格的行底色在共用边界处连续，外层面板与单元格仍使用各自的裁剪。
                val collapsed = table.element.style.borderCollapse == CssBorderCollapse.Collapse
                background = row.style.readerBackground(rect, flattenRadius = collapsed)
            }
            if (background == null) continue
            val visible = cell.rect.translate(origin).intersect(clip)
            if (visible.isEmpty) continue
            val last = pending?.decorationClip
            val area = if (last != null && last.adjoins(visible)) {
                last.copy(right = visible.right)
            } else {
                addBackground(pending)
                visible
            }
            pending = background.copy(tableRow = true, decorationClip = area)
        }
        addBackground(pending)
    }

    private class TableArea(
        val piece: TablePiece, val clip: Rect, val bottom: Float, header: Boolean, val repeated: Boolean = header,
    ) {
        val atTop = (header || piece.headerOffset == 0f) && piece.topCaption == 0f
        val atBottom = !header && piece.bottomCaption == 0f
        // 重复表头中的内表仍绘制全部数据行，但不再消费章节原文和定位。
        val rows = if (header) 0 until piece.table.headerRowCount else piece.startRow until piece.endRow
        val top = piece.table.rowYs[rows.first]
        val origin = Offset(clip.left, clip.top - top)
        fun starts(cell: MeasuredTableCell) = repeated || cell.row >= rows.first && cell.rect.top >= top
        fun ends(cell: MeasuredTableCell) = repeated || cell.row + cell.rowspan <= piece.endRow &&
            cell.rect.bottom <= piece.table.rowYs[piece.endRow] + .01f
    }

    private fun addCellArea(area: TableArea, cells: MutableList<ReaderTableCell>, edges: CollapsedCellEdges?) {
        val table = area.piece.table
        addRowBackgrounds(table, area.origin, area.clip, area.rows)
        val visibleCells = mutableListOf<Triple<Int, MeasuredTableCell, Rect>>()
        for ((index, cell) in table.cells.withIndex()) {
            checkCancellation()
            if (cell.row > area.rows.last) break
            if (cell.row + cell.rowspan <= area.rows.first) continue
            val visible = cell.rect.translate(area.origin).intersect(area.clip)
            if (visible.isEmpty) continue
            visibleCells += Triple(index, cell, visible)
        }
        val sharedEdges = edges?.resolve(visibleCells, area.rows).orEmpty()
        for ((index, cell, visible) in visibleCells) {
            cell.sourcePath?.let { cells += ReaderTableCell(it, visible, draft.paintOrder) }
            if (!cell.hidesDecoration) addTableCellDecoration(area, cell, visible, sharedEdges[index], edges)
            addTableCellLines(area, cell, visible)
        }
    }

    private fun addTableCellDecoration(
        area: TableArea, cell: MeasuredTableCell, visible: Rect, shared: Pair<Boolean, Boolean>?, edges: CollapsedCellEdges?,
    ) {
        val table = area.piece.table
        val style = cell.style
        // 列宽累加可能落在整点前后一个浮点间距。只校正表格装饰，保留命中与来源的原始矩形。
        fun align(x: Float): Float {
            val magnitude = abs(x)
            val spacing = Float.fromBits(magnitude.toBits() + 1) - magnitude
            return round(x).takeIf { abs(it - x) <= spacing } ?: x
        }
        val tableCell = table.element.style.display == CssDisplay.Table
        val decoration = if (tableCell) visible.copy(left = align(visible.left), right = align(visible.right)) else visible
        addBackground(style.readerBackground(decoration)?.copy(tableCell = tableCell))
        val starts = area.starts(cell) && !table.rows[cell.row].continuation
        val ends = area.ends(cell) && !cell.continues
        val border = style.readerBorder(decoration, starts, ends) ?: return
        val clone = if (tableCell) style.clonesDecoration(table.element.style)
            else table.rows[cell.row].flexSource != null && style.clonesDecoration()
        val merged = edges?.merge(border, shared) ?: border
        addBorder(merged.mergeTableFrame(area, cell).copy(
            clone = clone,
            tableCell = tableCell,
            clipBottom = area.bottom.takeIf { table.element.style.transforms.isEmpty() },
        ))
    }

    /** 折叠表格最外一圈的格线与表框共用位置，避免边线叠加宽度。 */
    private fun ReaderBorder.mergeTableFrame(area: TableArea, cell: MeasuredTableCell): ReaderBorder {
        val table = area.piece.table
        val style = table.element.style
        val frame = style.border
        if (style.display != CssDisplay.Table || style.borderCollapse != CssBorderCollapse.Collapse ||
            frame.horizontal + frame.vertical == 0f || style.borderImage != null || borderImage != null ||
            style.visibility != CssVisibility.Visible) return this
        val padding = style.padding
        fun shared(edge: Boolean, outer: CssBorderSide, inner: CssBorderSide): Float =
            if (edge && (outer.style == CssBorderStyle.Solid || outer.style == CssBorderStyle.Outset) &&
                (inner.style == CssBorderStyle.Solid || inner.style == CssBorderStyle.Inset) &&
                outer.color?.shr(24) == 255u && inner.color?.shr(24) == 255u) outer.effectiveWidth else 0f
        val left = shared(cell.rect.left == 0f && padding.left.resolve(table.width) == 0f, frame.left, sides.left)
        val right = shared(abs(cell.rect.right - table.width) < .01f && padding.right.resolve(table.width) == 0f,
            frame.right, sides.right)
        val clone = style.clonesDecoration() && !publicationSpecialAxis
        val top = shared(area.atTop && abs(rect.top - area.clip.top) < .01f && (clone || starts && cell.row == 0) &&
            padding.top.resolve(table.width) == 0f, frame.top, sides.top)
        val bottom = shared(area.atBottom && abs(rect.bottom - area.clip.bottom) < .01f &&
            (clone || ends && cell.row + cell.rowspan == table.rows.size) &&
            padding.bottom.resolve(table.width) == 0f, frame.bottom, sides.bottom)
        if (left + right + top + bottom == 0f) return this
        fun CssBorderSide.winner(width: Float) = if (width > effectiveWidth) CssBorderSide() else this
        return copy(
            rect = Rect(rect.left - left, rect.top - top, rect.right + right, rect.bottom + bottom),
            sides = CssBorders(sides.top.winner(top), sides.right.winner(right),
                sides.bottom.winner(bottom), sides.left.winner(left)),
        )
    }

    private fun addTableCellLines(area: TableArea, cell: MeasuredTableCell, visible: Rect) {
        val origin = area.origin
        val clip = area.clip
        val collectSource = !area.repeated && area.piece.source == null
        cell.nestedFlex?.let {
            val order = reserveSubPage(it.page, repeat = !collectSource)
            if (!collectSource && !area.repeated) draft.recordAnchors(it.page.firstCfi, it.page.endCfi)
            placeSubPage(it.page, origin + it.origin, currentPaintGroupId(), order)
            return
        }
        for (line in cell.parts) {
            checkCancellation()
            if (line is NestedTablePart) {
                val rect = line.rect.translate(origin)
                val style = line.piece.table.element.style
                addBackground(style.readerBackground(rect))
                addBorder(style.readerBorder(rect, line.starts, line.ends)?.copy(
                    clone = style.display == CssDisplay.Table && style.clonesDecoration(),
                ))
                addTablePiece(line.piece, rect.left, rect.top, area.repeated)
                continue
            }
            line as TableCellLine
            // 冻结横表（含 flex 复用）只计断词尾宽，不补尾字形；caption 仍走普通绘制。
            val pageLine = ownedTableLine(line.line.translated(origin)).copy(
                paintHyphenTail = line.line.writingMode != CssWritingMode.HorizontalTb,
            )
            if (pageLine.rect.bottom <= clip.top || pageLine.rect.top >= clip.bottom) continue
            addInlineBackgrounds(pageLine, Offset(pageLine.layoutOrigin.x, pageLine.baseline), line.inlineBackgrounds, visible)
            line.images.forEach { addTableImage(it, origin, visible) }
            placeInlineBoxes(line.boxes, origin, pageLine.paintGroupId, visible)
            // 竖排字形按列逐字绘制，不能再叠加测量用的横排文字。
            if (pageLine.verticalGlyphs.isEmpty() || area.repeated) {
                addTableSlice(pageLine, clip, hasInlineDecoration = line.inlineBackgrounds.isNotEmpty())
            }
            if (area.repeated || !area.starts(cell) && (collectSource || line.line.rect.top < area.top)) continue
            draft.tableLines += pageLine
            draft.recordAnchors(pageLine.firstCfi, pageLine.endCfi)
            if (collectSource) {
                draft.appendSource(line.sourceText)
                offset = pageLine.endOffset
            }
        }
    }

    private fun placeInlineImage(image: ReaderImage, origin: Offset, group: Int?) {
        val rect = image.rect.translate(origin)
        image.imageFit?.frame?.let { placeImageFrame(it, rect, group) }
        draft.images += image.withGeometry(rect = rect, drawRect = image.drawRect?.translate(origin),
            paintGroupId = group, paintOrder = draft.nextOrder())
    }

    private fun placeImageFrame(frame: InlineImageFrame, content: Rect, group: Int?, clip: Rect? = null) {
        val rect = frame.box.outerForImage(content)
        if (clip != null && !rect.overlaps(clip)) return
        addBackground(frame.style.readerBackground(rect)?.copy(
            paintGroupId = group, backgroundBox = frame.box, decorationClip = clip,
        ))
        addBorder(frame.style.readerBorder(rect)?.copy(paintGroupId = group, decorationClip = clip))
    }

    private fun addTableImage(image: ReaderImage, origin: Offset, clip: Rect) {
        val rect = image.rect.translate(origin)
        image.imageFit?.frame?.let { placeImageFrame(it, rect, currentPaintGroupId(), clip) }
        val visible = rect.intersect(clip)
        if (visible.isEmpty) return
        val owned = ownedImage(image.withGeometry(rect = visible, drawRect = image.drawRect?.translate(origin)))
        draft.images += if (visible == rect) owned else {
            // 裁剪保留原始像素坐标；剩余框只供布局与命中，不能重新缩放整图。
            val groupId = nextPaintGroupId++
            draft.floatPaintGroups += ReaderPaintGroup(
                groupId, owned.paintGroupId, 1f, owned.paintOrder, contentClip = clip,
            )
            owned.withGeometry(paintGroupId = groupId, drawRect = image.contentRect.translate(origin))
        }
    }

    private fun addTableSlice(line: ReaderLine, clip: Rect, hasInlineDecoration: Boolean = false) {
        val top = maxOf(line.rect.top, clip.top)
        val bottom = minOf(line.rect.bottom, clip.bottom)
        if (bottom <= top) return
        // 单元格和表题已将合成上沿写入行基线，绘制时与正文共用行高修正。
        val ascent = (line.baseline - line.rect.top).takeIf { line.textLayout.layoutInput.placeholders.isEmpty() }
        val shift = textPaintShift(line, ascent)
        val last = draft.slices.lastOrNull()
        if (!hasInlineDecoration && last?.layout === line.textLayout && last.origin == line.layoutOrigin &&
            last.paintGroupId == line.paintGroupId &&
            abs(last.paintShiftY - shift) < 0.01f &&
            abs(last.bottom - top) < 0.01f
        ) {
            draft.slices[draft.slices.lastIndex] = last.copy(bottom = bottom, tableSources = last.tableSources + line)
        } else {
            draft.slices += ReaderTextSlice(
                line.textLayout, line.layoutOrigin, top, bottom, line.paintGroupId, line.paintOrder,
                tableSources = listOf(line), paintShiftY = shift,
            )
        }
    }

    fun breakPage(forced: Boolean = false) {
        checkCancellation()
        if (draft.hasContent || draft.positioned.isNotEmpty()) writePage()
        draft.forcedStart = forced
        clearMargin()
        publishStable()
    }

    fun finish(): List<ReaderPage> {
        checkCancellation()
        finishFloatPages()
        // 章尾的折叠外边距已没有后继段落。普通换页仍由下一段消费待定间距。
        limitPageEndMargin()
        if (draft.hasContent || draft.positioned.isNotEmpty() || pages.isEmpty()) writePage()
        checkCancellation()
        publishStable(complete = true)
        return pages
    }

    /** 封页仍可能被任一外层 avoid 试排回退；只交付所有回退水位之前的前缀。 */
    private fun publishStable(complete: Boolean = false) {
        val observer = onStablePages ?: return
        val limit = rollbackFloors.minOrNull()?.coerceAtMost(pages.size) ?: pages.size
        if (limit > publishedCount || complete) {
            checkCancellation()
            val added = when (limit - publishedCount) {
                0 -> emptyList()
                1 -> listOf(pages[publishedCount])
                else -> pages.subList(publishedCount, limit).toList()
            }
            observer(added, complete)
            publishedCount = limit
        }
    }

    private fun place(
        box: LineBox, endings: List<PreparedBox>, omitLeading: Boolean = false, allowOverflow: Boolean = false,
        emphasis: HorizontalEmphasisBounds? = null,
    ): Pair<Float, Float> {
        consumePublicationTop()
        var trailing = tailExtent(box.height, endings) + cloneBottom(endings)
        if (!allowOverflow && draft.hasContent && lineOverflows(box, trailing, emphasis)) {
            writePage()
            if (!preservePageStartMargin) clearMargin()
            trailing = tailExtent(box.height, endings) + cloneBottom(endings)
        }
        advanceLeading()
        val first = !draft.hasContent
        val besideFloat = draft.hasFloats && used == 0f && floats.hasBandIn(0f, 1f)
        var trim = if (first || besideFloat) box.trimTop else 0f
        val naturalExtent = box.height - trim
        var top = flowTop(trimMargin = first && box.trimMargin && !draft.keepOpeningMargin)
        if (first && top > leading + cloneLeading) {
            val available = height + fitPolicy.tolerance - naturalExtent
            if (top > available - trailing) {
                val room = available + (box.bottomEdge?.value ?: 0f) - trailing
                top = top.coerceAtMost(maxOf(leading + cloneLeading, room.coerceAtLeast(0f)))
            }
        }
        if (first && emphasis != null) {
            // 先恢复裁掉的行缘，仍会越出页首时只补标记所缺的空间。
            val missing = (emphasis.trimOffset(trim) - top - emphasis.top).coerceAtLeast(0f)
            val restored = minOf(missing, emphasis.trimOffset(trim))
            trim -= restored
            top += missing - restored
        }
        val extent = box.height - trim
        // 固定引擎拆列片省略正文首内缩；流占高、背景和续框仍按完整 top 推进。
        val contentTop = if (omitLeading) used else top
        flowPosition += top - used + extent - cloneLeading
        used = top + extent
        paintBands(top, used, endings)
        leading = 0f
        cloneLeading = 0f
        acceptedEnds = endings.toSet()
        clearMargin()
        return contentTop to trim
    }

    private fun flowTop(trimMargin: Boolean): Float {
        // 首屏允许折叠后的负外边距进入纸面上缘，续页仍从版心开始。
        val floor = if (pages.isEmpty() && used == 0f) activeBands.lastOrNull()?.band?.paper?.top ?: 0f else 0f
        return (used + leading + cloneLeading + if (trimMargin) negativeMargin else pendingMargin).coerceAtLeast(floor)
    }

    /** 用同一作者流坐标预测真实末尾和指定高度补白；续框占位不进入该坐标。 */
    private fun tailExtent(extent: Float, endings: List<PreparedBox>): Float {
        var after = position + extent
        val before = after
        for (box in endings) {
            val active = activeBands.firstOrNull { it.box === box } ?: continue
            if (publicationSpecialAxis && active.sliceEnded) continue
            val measured = (after - active.start).toFloat().coerceAtLeast(0f)
            after += blockTail(box, box.resolveHeight(measured) - measured, (after - position).toFloat(), prospective = true)
        }
        return (after - before).toFloat()
    }

    /** 末行已为祖先的下内边距和边框留位，折叠后的正外边距只能用剩余空间。 */
    private fun limitPageEndMargin() {
        if (pendingMargin <= 0f) return
        val room = height - used - leading - cloneLeading - bottomInsets(acceptedEnds)
        positiveMargin = minOf(positiveMargin, room.coerceAtLeast(0f) - negativeMargin)
    }

    private fun bottomInsets(endings: Collection<PreparedBox>): Float =
        endings.sumOf { it.insetBottom.toDouble() }.toFloat() + cloneBottom(endings)

    private fun cloneBottom(endings: Collection<PreparedBox>): Float = activeBands.sumOf { active ->
        if (active.box !in endings) active.band.container?.takeIf { it.clone }?.bottom?.toDouble() ?: 0.0 else 0.0
    }.toFloat()

    private fun paintBands(top: Float, bottom: Float, endings: List<PreparedBox> = emptyList()) {
        if (publicationSpecialAxis) {
            publicationBands(top, bottom - top, 0f, 0f, endings)
            return
        }
        if (bottom <= top && leading <= 0f && cloneLeading <= 0f) return
        var outerTop = 0f
        for (active in activeBands) {
            checkCancellation()
            val band = active.band
            val range = draft.bands[band]
            val start = if (active.continued) outerTop else
                (top - leading - pendingMargin + active.startLeading).coerceAtLeast(minOf(0f, active.box.marginTop, active.startLeading))
            if (range != null) draft.bands[band] = range.copy(bottom = maxOf(range.bottom, bottom))
            else if (bottom > start) draft.bands[band] = BandRange(start, bottom, !active.continued, order = draft.nextOrder())
            if (active.pendingPositioned.isNotEmpty() && band in draft.bands) releasePositioned(active)
            if (active.continued) outerTop += band.container?.takeIf { it.clone }?.top ?: 0f
        }
    }

    /** 作者与续框上内缩分别分片；续框不推进作者高度，空白页不再次生成同一份续首。 */
    private fun advanceLeading() {
        while ((leading > 0f || cloneLeading > 0f) && flowTop(trimMargin = false) >= height) {
            checkCancellation()
            val top = flowTop(trimMargin = false)
            paintBands(top, height.toFloat())
            val consumed = (height - used - cloneLeading).coerceAtLeast(0f)
            val remainingClone = (cloneLeading - (height - used).coerceAtLeast(0f)).coerceAtLeast(0f)
            for (active in activeBands) {
                if (active.band !in draft.bands) active.startLeading -= consumed
            }
            flowPosition += consumed
            leading = (top - height - remainingClone).coerceAtLeast(0f)
            cloneLeading = 0f
            clearMargin()
            draft.bottomEdge = null
            writePage(repeatDecoration = false)
            cloneLeading = remainingClone
        }
    }

    private fun checkpoint() = ComposerCheckpoint(
        draft.copy(), used, flowPosition, leading, cloneLeading, acceptedEnds, positiveMargin, negativeMargin, offset,
        activeBands.map { it.copy() }, floats.snapshot(),
    )

    private fun restore(state: ComposerCheckpoint) {
        draft = state.draft.copy()
        used = state.used
        flowPosition = state.flowPosition
        leading = state.leading
        cloneLeading = state.cloneLeading
        acceptedEnds = state.acceptedEnds
        positiveMargin = state.positiveMargin
        negativeMargin = state.negativeMargin
        offset = state.offset
        activeBands.clear()
        activeBands.addAll(state.bands.map { it.copy() })
        floats.restore(state.floats)
    }

    private fun currentPaintGroupId(): Int? =
        activeBands.lastOrNull { it.band.ownerGroupId != null }?.band?.ownerGroupId

    /** 复杂布局的片段背景复用章节图片资源；失败时继续绘制作者底色与渐变。 */
    private fun CssStyle.readerBackground(rect: Rect, flattenRadius: Boolean = false): ReaderBackground? {
        if (visibility != CssVisibility.Visible) return null
        val image = backgroundImageFor(this)
        val gradient = readerBackgroundGradient()
        val box = readerBackgroundBox()
        if (backgroundColor == null && gradient == null && image == null && box?.decoration == null) return null
        return ReaderBackground(
            backgroundColor?.let { Color(it.toInt()) }, rect, gradient, image, mixBlendMode = mixBlendMode,
            backgroundBox = if (flattenRadius && box?.radius != null) box.copy(radius = null) else box,
        )
    }

    /** 保留片段首末身份；边图缺失仍保留规格，由既有九宫格路径抑制普通边框回退。 */
    private fun CssStyle.readerBorder(rect: Rect, starts: Boolean = true, ends: Boolean = true): ReaderBorder? {
        if (visibility != CssVisibility.Visible) return null
        val image = borderImageFor(this)
        val hasSides = border.horizontal + border.vertical > 0f
        if (!hasSides && image == null) return null
        return ReaderBorder(border, rect, starts, ends, borderImage = image, roundedBox = readerBackgroundBox()?.takeIf { it.radius != null })
    }

    private fun addBackground(background: ReaderBackground?) {
        if (background != null) draft.tableBackgrounds += background.copy(
            paintGroupId = background.paintGroupId ?: currentPaintGroupId(),
            paintOrder = if (background.paintOrder != 0) background.paintOrder else draft.nextOrder(),
        )
    }

    private fun addBorder(border: ReaderBorder?) {
        if (border != null) draft.tableBorders += border.copy(
            paintGroupId = border.paintGroupId ?: currentPaintGroupId(),
            paintOrder = if (border.paintOrder != 0) border.paintOrder else draft.nextOrder(),
        )
    }

    private fun ownedTableLine(line: ReaderLine): ReaderLine =
        line.copy(paintGroupId = currentPaintGroupId(), paintOrder = draft.nextOrder())

    private fun ownedImage(image: ReaderImage): ReaderImage =
        image.withGeometry(paintGroupId = currentPaintGroupId(), paintOrder = draft.nextOrder())

    /** 纯占位行没有文字度量。RTL 硬换行后的首个码元可能仅是组合字形的一部分。 */
    private fun ReaderLine.paintCursorOffset(): Int? {
        val input = textLayout.layoutInput
        if (layoutStart >= layoutEnd || (layoutStart until layoutEnd).all { input.text[it] == '\uFFFC' }) return null
        if (input.style.textDirection != TextDirection.Rtl || input.text.getOrNull(layoutStart - 1) != '\n') {
            return layoutStart
        }
        return when {
            hardBreak -> (layoutEnd - 1).takeIf { it > layoutStart }
            layoutEnd == input.text.length -> layoutEnd
            else -> null
        }
    }

    /** 原生行度量按整数行高报告基线，字形却按未取整的上沿单独对齐。 */
    private fun textPaintShift(measured: MeasuredLine): Float =
        textPaintShift(measured.line, measured.box.ascent.takeIf { measured.images.isEmpty() && measured.boxes.isEmpty() },
            measured.box.contentAscent, measured.box.mixedMetrics)

    private fun textPaintShift(
        line: ReaderLine, ascent: Float?, contentAscent: Float = 0f, mixedMetrics: Boolean = false,
    ): Float {
        if (layoutContract != ChapterLayoutContract.FrozenPublication ||
            line.writingMode != CssWritingMode.HorizontalTb
        ) return 0f
        val cursor = line.textLayout.getCursorRect(line.paintCursorOffset() ?: return 0f)
        val baseline = line.baseline - line.layoutOrigin.y
        val nativeAscent = baseline - cursor.top
        // 混排已在设备坐标合成上下沿，不能再次按整数 CSS 像素取整。
        val adjustment = if (mixedMetrics || ascent == null) 0f else ascent.roundToInt() - ascent
        // 单行大字超出行高时，原生段落为字形保留自然上沿。光标顶端还含这段距离，不能当作行高舍入误差。
        if (ascent != null && line.textLayout.lineCount == 1 && cursor.top > .5f && contentAscent > nativeAscent) {
            return baseline - contentAscent.roundToInt() + adjustment
        }
        // 图片和原子盒可能独立抬高基线，只还原文字行高。
        if (ascent == null) return cursor.height.roundToInt() - cursor.height
        return cursor.glyphBaselineShift(nativeAscent, adjustment)
    }

    private fun addInlineBackgrounds(
        line: ReaderLine, baseline: Offset, runs: List<InlineBackgroundRun>, clip: Rect? = null,
        paintBaseline: LinePaintBaseline? = null,
    ) {
        for (run in runs) {
            val rect = run.bounds(line, baseline, width.toFloat()) ?: continue
            addBackground(run.style.readerBackground(rect)?.copy(
                paintGroupId = line.paintGroupId, decorationClip = clip, tableCell = clip != null,
                inlineMetrics = run.metrics(paintBaseline, draft.trimBaseline), inlineOrder = line.paintOrder,
            ))
            if (run.style.hasInlineBottomBorder()) {
                addBorder(run.style.readerBorder(rect)?.copy(
                    paintGroupId = line.paintGroupId, decorationClip = clip, tableCell = clip != null,
                    inlineOrder = line.paintOrder,
                ))
            }
        }
    }

    private fun addTextSlice(
        line: ReaderLine, origin: Offset, dy: Float, measured: MeasuredLine,
        marginEdges: CssBleed = noBleed,
    ) {
        val baseline = measured.box.paintBaseline.takeIf { layoutContract == ChapterLayoutContract.FrozenPublication }
        val shift = textPaintShift(measured)
        if (measured.inlineBackgrounds.isNotEmpty()) {
            addInlineBackgrounds(line, Offset(origin.x, line.baseline + dy), measured.inlineBackgrounds, paintBaseline = baseline)
        }
        // 只有独绘的混排行才能扩展裁剪带，共用整段布局时必须隔开相邻行。
        val box = measured.box
        val isolated = measured.isolatedPaint != null || line.textLayout.lineCount == 1
        val expand = isolated && box.mixedMetrics
        val y = line.baseline + dy
        val top = if (expand) minOf(line.rect.top + dy, y - box.ascent, y + shift - box.contentAscent)
            else line.rect.top + dy
        val bottom = if (expand) maxOf(line.rect.bottom + dy, y - box.ascent + box.height, y + shift + box.contentDescent)
            else line.rect.bottom + dy
        measured.isolatedPaint?.let { local ->
            val point = origin + Offset(line.rect.left - line.layoutOrigin.x, line.baseline - local.firstBaseline)
            // 独绘布局只有本行文字，可保留超出原生行带的完整字形。
            val natural = local.layoutInput.style.lineHeight != line.textLayout.layoutInput.style.lineHeight
            val clipTop = if (natural) minOf(top, point.y + local.getLineTop(0)) else top
            val clipBottom = if (natural) maxOf(bottom, point.y + local.getLineBottom(0)) else bottom
            draft.slices += ReaderTextSlice(local, point, clipTop, clipBottom, line.paintGroupId, line.paintOrder,
                paintShiftY = shift, sourceLayout = line.textLayout, paintBaseline = baseline,
                trimBaseline = draft.trimBaseline, marginEdges = marginEdges)
            return
        }
        val last = draft.slices.lastOrNull()
        // 合并会沿用前一行的绘制序。本行有背景或底边时，文字必须排在这些装饰之后。
        if (measured.inlineBackgrounds.isEmpty() && last?.layout === line.textLayout &&
            last.marginEdges == marginEdges &&
            last.paintGroupId == line.paintGroupId && last.origin.x == origin.x && last.paintBaseline == baseline &&
            abs(last.paintShiftY - shift) < 0.01f &&
            abs(last.origin.y - origin.y) < 0.01f && abs(last.bottom - top) < 0.01f
        ) {
            draft.slices[draft.slices.lastIndex] = last.copy(bottom = bottom)
        } else {
            draft.slices += ReaderTextSlice(
                line.textLayout, origin, top, bottom, line.paintGroupId, line.paintOrder, paintShiftY = shift,
                paintBaseline = baseline, trimBaseline = draft.trimBaseline, marginEdges = marginEdges,
            )
        }
    }

    private fun clearMargin() {
        positiveMargin = 0f
        negativeMargin = 0f
    }

    /** 封页才消费真实续尾；自然片不含后继待消费段距，也不改变原分页填满视口的画框。 */
    private fun scrollDecorationRects(repeatDecoration: Boolean): Pair<Float, Map<PageBand, Rect>> {
        if (layoutContract != ChapterLayoutContract.FrozenPublication) return flowTop(false) to emptyMap()
        val continuing = activeBands.filter { active ->
            draft.bands[active.band]?.let { !it.publication && !it.ends } == true
        }
        if (continuing.isEmpty()) return flowTop(false) to emptyMap()
        val tails = continuing.map { active ->
            if (repeatDecoration) active.band.container?.takeIf { it.clone }?.bottom ?: 0f else 0f
        }
        // 超页续首／留白片只消费已画出的范围；剩余leading必须交给下一片。
        val bottom = if (repeatDecoration) used else maxOf(used, continuing.maxOf { draft.bands.getValue(it.band).bottom })
        val extent = bottom + tails.sum()
        var outerTail = 0f
        val rects = continuing.mapIndexed { index, active ->
            val band = active.band
            val range = draft.bands.getValue(band)
            val rect = band.rect(range.copy(bottom = maxOf(range.top, extent - outerTail)))
            outerTail += tails[index]
            band to rect
        }.toMap()
        return extent to rects
    }

    // 仅在祖先和当前装饰都越界的方向放开版心。绘制组仍负责 overflow 和圆角裁剪。
    private fun PageBand.decorationMargins(rect: Rect): CssBleed {
        val viewport = this@PageComposer.width
        if (rect.left >= 0f && rect.right <= viewport && rect.top >= 0f) return noBleed
        var edges = margin.marginEdges(rect, viewport)
        var ancestor = parentBand
        while (ancestor != null) {
            val range = draft.bands[ancestor]
            if (range != null) {
                val outer = ancestor.margin.marginEdges(ancestor.rect(range), viewport)
                if (outer.any) edges = edges.withMargins(CssBleed(
                    left = outer.left && rect.left < 0f,
                    right = outer.right && rect.right > viewport,
                    top = outer.top && range.starts && rect.top < 0f,
                ))
            }
            ancestor = ancestor.parentBand
        }
        return edges
    }

    /** 四边定位的空框在父框分片确定后测量，负层级保留在独立绘制组中。 */
    private fun placeStretchDecorations(scrollRects: Map<PageBand, Rect>) {
        for ((band, range) in draft.bands) {
            for (style in band.stretchDecorations) {
                val clone = band.container?.clone == true
                fun inset(rect: Rect) = band.stretchDecorationRect(style, rect, range.starts || clone, range.ends || clone)
                val rect = inset(band.rect(range))
                val scrollRect = scrollRects[band]?.let(::inset)
                val group = if (style.zIndex < 0) {
                    val id = nextPaintGroupId++
                    draft.floatPaintGroups += ReaderPaintGroup(
                        id, band.ownerGroupId, 1f, range.order, borderBox = rect, scrollRect = scrollRect, zIndex = style.zIndex,
                    )
                    id
                } else band.ownerGroupId
                val box = style.readerBackgroundBox(band.width - (band.border?.horizontal ?: 0f))
                if (style.backgroundColor != null || style.backgroundLayers.isNotEmpty()) {
                    draft.tableBackgrounds += ReaderBackground(
                        style.backgroundColor?.let { Color(it.toInt()) }, rect, style.readerBackgroundGradient(),
                        paintGroupId = group, paintOrder = range.order, scrollRect = scrollRect,
                        backgroundBox = box?.slice(range.starts || clone, range.ends || clone),
                    )
                }
                if (style.border.horizontal + style.border.vertical > 0f) {
                    draft.tableBorders += ReaderBorder(
                        style.border, rect, range.starts, range.ends, clone,
                        paintGroupId = group, paintOrder = range.order, scrollRect = scrollRect, roundedBox = box,
                    )
                }
            }
        }
    }

    private fun writePage(repeatDecoration: Boolean = true) {
        checkCancellation()
        val (flowExtent, scrollRects) = scrollDecorationRects(repeatDecoration)
        val tailTextTrim = if (floats.isEmpty) draft.bottomEdge?.value ?: 0f else 0f
        if (tailTextTrim > 0f) {
            val index = draft.bottomTrimLineIndex
            val line = draft.lines[index]
            draft.lines[index] = line.copy(
                rect = line.rect.copy(bottom = line.rect.bottom - tailTextTrim), textBottomTrim = tailTextTrim,
            )
        }
        var outerBottom = 0f
        for (active in activeBands) {
            checkCancellation()
            active.floatBottom = 0f
            draft.bands[active.band]?.let { range ->
                if (!range.publication) {
                    // 整行提前换页时，表框贴住本片末行，不能把页内余白围成一个空格。
                    val table = active.box.node.style.display == CssDisplay.Table && active.band.container?.clone == true
                    val bottom = if (table) range.bottom + active.box.insetBottom else height - outerBottom
                    draft.bands[active.band] = range.copy(bottom = maxOf(range.top, bottom))
                }
                active.continued = true
                outerBottom += active.band.container?.takeIf { it.clone }?.bottom ?: 0f
            }
        }
        placePositioned()
        placeStretchDecorations(scrollRects)
        val relative = RelativeGroupOffsets(draft.bands, draft.floatPaintGroups)
        val backgrounds = draft.bands.mapNotNull { (band, range) ->
            if (band.color == null && band.gradient == null && band.backgroundImage == null &&
                (band.border == null || band.backgroundBox?.decoration == null)) null
            else {
                val base = band.rect(range)
                val shift = relative.of(band.ownerGroupId)
                val clone = band.container?.clone == true
                val standalone = band.pageBackgroundCandidate && range.starts && range.ends &&
                    fixed.isEmpty() && draft.positioned.isEmpty() && band.fillsViewport(base.translate(shift), width, height)
                val bleed = range.bannerBleed?.takeIf { range.starts && range.ends } ?: band.decorationBleed(base, width)
                ReaderBackground(
                    band.color, base.translate(shift),
                    band.gradient, band.backgroundImage,
                    band.ownerGroupId, range.order, band.mixBlendMode,
                    scrollRects[band]?.translate(shift),
                    backgroundBox = band.backgroundBox?.slice(range.starts || clone, range.ends || clone),
                    standalone = standalone,
                    bleed = when {
                        standalone -> allEdges
                        range.starts && band === draft.headingBackdrop -> bleed.copy(top = true)
                        else -> bleed
                    },
                    marginEdges = band.decorationMargins(base),
                )
            }
        } + draft.tableBackgrounds.map { it.shifted(relative.of(it.paintGroupId)) }
        val borders = draft.bands.mapNotNull { (band, range) ->
            val sides = band.border
            val hasSides = sides != null && sides.horizontal + sides.vertical > 0f
            if (!hasSides && band.borderImage == null) return@mapNotNull null
            val base = band.rect(range)
            val shift = relative.of(band.ownerGroupId)
            ReaderBorder(
                sides ?: CssBorders(), base.translate(shift), range.starts, range.ends,
                band.container?.clone == true, band.borderImage, band.ownerGroupId, range.order,
                scrollRects[band]?.translate(shift),
                roundedBox = band.backgroundBox?.takeIf { it.radius != null },
                bleed = band.decorationBleed(base, width),
                marginEdges = band.decorationMargins(base),
            )
        } + draft.tableBorders.map { it.shifted(relative.of(it.paintGroupId)) }
        val paintGroups = (draft.bands.mapNotNull { (band, range) ->
            val id = band.effectGroupId ?: return@mapNotNull null
            val shift = relative.of(band.ownerGroupId)
            ReaderPaintGroup(
                id, band.parentGroupId, band.opacity, range.order, band.clipPath,
                band.filters, band.transforms, band.transformOriginX, band.transformOriginY,
                (range.columnBox ?: band.borderBox.copy(top = range.top, bottom = range.bottom)).translate(shift),
                band.border, band.padding, band.margin,
                band.backdropFilters,
                scrollRect = scrollRects[band]?.let { band.borderBox.copy(top = it.top, bottom = it.bottom).translate(shift) },
                zIndex = band.zIndex, overflow = band.overflow,
                stickyTop = band.stickyTop.takeIf { range.starts && range.ends && band.container?.clone != true },
                roundedBox = band.backgroundBox?.takeIf { it.radius != null }
                    ?.let { box ->
                        val clone = band.container?.clone == true
                        box.slice(range.starts || clone, range.ends || clone)
                    },
            )
        } + draft.floatPaintGroups.map { group ->
            val shift = relative.of(group.id)
            if (shift == Offset.Zero) group else group.copy(
                borderBox = group.borderBox.translate(shift),
                scrollRect = group.scrollRect?.translate(shift),
                contentClip = group.contentClip?.translate(shift),
            )
        }).distinctBy { it.id }
        val lines = draft.lines.map { line ->
            val shift = relative.of(line.paintGroupId)
            if (shift == Offset.Zero) line else line.translated(shift)
        }
        val rubies = draft.rubies.map { ruby ->
            val shift = draft.lines.getOrNull(ruby.lineIndex)?.let { relative.of(it.paintGroupId) } ?: Offset.Zero
            if (shift == Offset.Zero) ruby else ruby.copy(origin = ruby.origin + shift)
        }
        val slices = draft.slices.map { slice ->
            val shift = relative.of(slice.paintGroupId)
            if (shift == Offset.Zero) slice else slice.copy(
                origin = slice.origin + shift, top = slice.top + shift.y, bottom = slice.bottom + shift.y,
                tableSources = slice.tableSources.map { it.translated(shift) },
            )
        }
        val images = draft.images.map { image ->
            // 浮动子页合入后，按最终流坐标同时放开纸面与块图的上沿裁剪。
            if (image.contentRect.top < 0f) {
                val clip = draft.blockImageClips[image.paintOrder]
                if (clip != null && !clip.bleed.top) {
                    draft.blockImageClips[image.paintOrder] = clip.copy(marginEdges = clip.marginEdges.copy(top = true))
                }
            }
            val shift = relative.of(image.paintGroupId)
            if (shift == Offset.Zero) image else image.withGeometry(
                rect = image.rect.translate(shift), drawRect = image.drawRect?.translate(shift),
            )
        }
        val inlineBoxes = draft.inlineBoxes.map { box ->
            val shift = relative.of(box.paintGroupId)
            if (shift == Offset.Zero) box else box.copy(rect = box.rect.translate(shift))
        }
        val galleries = draft.galleries.map { gallery ->
            val shift = relative.of(gallery.paintGroupId)
            if (shift == Offset.Zero) gallery else gallery.copy(rect = gallery.rect.translate(shift))
        }
        val tableFlowLines = draft.tableFlowLines.map { flow ->
            val shift = relative.of(flow.paintGroupId)
            if (shift == Offset.Zero) flow else flow.copy(
                bottom = flow.bottom + shift.y, cells = flow.cells.map { it.copy(rect = it.rect.translate(shift)) },
            )
        }
        val continuations = draft.continuations
        val end = continuations.firstOrNull()?.nextOffset ?: offset
        pages += ReaderPage(
            chapter.spineIndex, chapter.path, width, height, draft.firstOffset, end,
            draft.sourceText.toString(), draft.firstCfi, draft.endCfi, lines, images, backgrounds, slices, borders,
            authorPageBackground, authorPageGradient, authorPageBackgroundImage,
            rubies,
            draft.tableLines.map { line ->
                val shift = relative.of(line.paintGroupId)
                if (shift == Offset.Zero) line else line.translated(shift)
            },
            paintGroups,
            authorPageOpacity,
            galleries,
            blockImageClips = draft.blockImageClips,
            verticalFlow = draft.verticalWidth > 0f,
            flowExtent = flowExtent,
            tailTextTrim = tailTextTrim,
            // 正式构流已回退普通路径；真实固定单图由 ChapterLayout 独立返回。
            preserveScrollViewport = preserveScrollViewport && layoutContract == ChapterLayoutContract.RawViewport,
        ).withPointerExclusions(excludedPointerPaths).withInlineBoxes(inlineBoxes).withTableFlowLines(tableFlowLines)
        draft = PageDraft(end)
        floats.clear()
        used = 0f
        acceptedEnds = emptySet()
        cloneLeading = if (repeatDecoration) activeBands.sumOf {
            if (it.continued) it.band.container?.takeIf { container -> container.clone }?.top?.toDouble() ?: 0.0 else 0.0
        }.toFloat() else 0f
        for (flow in continuations) placeFloatPart(flow)
    }
}

/** 后文可与浮动框同时显示，章节原文要等浮动框结束才能按文档顺序交付。 */
private class FloatContinuation(
    val box: PreparedFloatBox,
    var next: Int = 0,
    val deferred: StringBuilder = StringBuilder(),
) {
    val nextOffset get() = box.blockPages[next].firstOffset

    fun snapshot() = FloatContinuation(box, next, StringBuilder(deferred))
}

private class PageDraft(val firstOffset: Int) {
    var verticalWidth = 0f
    var continuations: List<FloatContinuation> = emptyList()

    /** 各浮动框暂存其后的文字。先结束的框把原文交给前一个未完的框，保持文档顺序。 */
    fun appendSource(text: CharSequence) {
        (continuations.lastOrNull()?.deferred ?: sourceText).append(text)
    }

    var forcedStart = false
    var headingBackdrop: PageBand? = null
    var keepOpeningMargin = false
    var trimBaseline: LinePaintBaseline? = null
    val sourceText = StringBuilder()
    var paintOrder = 0
    var bottomEdge: Lazy<Float>? = null
        set(value) {
            field = value
            // 后续定位内容可能追加其他行，记住正文行的原下标。
            bottomTrimLineIndex = lines.lastIndex
        }
    var bottomTrimLineIndex = -1
        private set
    var firstCfi: String? = null
        private set
    var endCfi: String? = null
        private set
    val lines = mutableListOf<ReaderLine>()
    val images = mutableListOf<ReaderImage>()
    val blockImageClips = mutableMapOf<Int, ReaderBlockImageClip>()
    val inlineBoxes = mutableListOf<ReaderInlineBox>()
    val slices = mutableListOf<ReaderTextSlice>()
    val rubies = mutableListOf<ReaderRuby>()
    val tableLines = mutableListOf<ReaderLine>()
    val tableFlowLines = mutableListOf<ReaderTableFlowLine>()
    val galleries = mutableListOf<ReaderGallery>()
    val bands = linkedMapOf<PageBand, BandRange>()
    val positioned = mutableListOf<PositionedPlacement>()
    val tableBackgrounds = mutableListOf<ReaderBackground>()
    val tableBorders = mutableListOf<ReaderBorder>()
    val floatPaintGroups = mutableListOf<ReaderPaintGroup>()
    var hasFloats = false
    val hasContent get() = lines.isNotEmpty() || images.isNotEmpty() || slices.isNotEmpty() ||
        rubies.isNotEmpty() || tableLines.isNotEmpty() || tableFlowLines.isNotEmpty() || bands.isNotEmpty() ||
        tableBackgrounds.isNotEmpty() || tableBorders.isNotEmpty() || galleries.isNotEmpty() || hasFloats

    fun nextOrder(): Int = paintOrder++

    fun recordAnchors(first: String?, end: String?) {
        firstCfi = firstCfi ?: first
        endCfi = end ?: endCfi
    }

    /** 延后定位的子页按绘制序号恢复来源顺序，注音同步重映射到原宿主行。 */
    fun restoreLineOrder() {
        val order = lines.indices.sortedBy { lines[it].paintOrder }
        if (order.indices.all { order[it] == it }) return
        val original = lines.toList()
        val index = IntArray(lines.size)
        order.forEachIndexed { new, old ->
            lines[new] = original[old]
            index[old] = new
        }
        for (i in rubies.indices) rubies[i] = rubies[i].copy(lineIndex = index[rubies[i].lineIndex])
    }

    fun copy() = PageDraft(firstOffset).also { result ->
        result.continuations = continuations.map { it.snapshot() }
        result.forcedStart = forcedStart
        result.headingBackdrop = headingBackdrop
        result.keepOpeningMargin = keepOpeningMargin
        result.verticalWidth = verticalWidth
        result.positioned.addAll(positioned)
        result.sourceText.append(sourceText)
        result.paintOrder = paintOrder
        result.firstCfi = firstCfi
        result.endCfi = endCfi
        result.lines.addAll(lines)
        result.bottomEdge = bottomEdge
        result.bottomTrimLineIndex = bottomTrimLineIndex
        result.images.addAll(images)
        result.blockImageClips.putAll(blockImageClips)
        result.inlineBoxes.addAll(inlineBoxes)
        result.slices.addAll(slices)
        result.rubies.addAll(rubies)
        result.tableLines.addAll(tableLines)
        result.tableFlowLines.addAll(tableFlowLines)
        result.galleries.addAll(galleries)
        result.bands.putAll(bands)
        result.tableBackgrounds.addAll(tableBackgrounds)
        result.tableBorders.addAll(tableBorders)
        result.floatPaintGroups.addAll(floatPaintGroups)
        result.hasFloats = hasFloats
    }
}

private fun PageBand.rect(range: BandRange) = range.columnBox ?: Rect(left, range.top, left + width, range.bottom)

/** 相对定位的组偏移沿组父子链累加；子组同时继承祖先的相对偏移。 */
private class RelativeGroupOffsets(
    bands: Map<PageBand, BandRange>, floatGroups: List<ReaderPaintGroup>,
) {
    private val parents = mutableMapOf<Int, Int?>()
    private val own = mutableMapOf<Int, Offset>()
    private val cache = mutableMapOf<Int, Offset>()

    init {
        for ((band, _) in bands) {
            val id = band.effectGroupId ?: continue
            parents[id] = band.parentGroupId
            if (band.relativeOffset != Offset.Zero) own[id] = band.relativeOffset
        }
        for (group in floatGroups) if (group.id !in parents) parents[group.id] = group.parentId
    }

    fun of(groupId: Int?): Offset {
        if (groupId == null) return Offset.Zero
        return cache.getOrPut(groupId) { (own[groupId] ?: Offset.Zero) + of(parents[groupId]) }
    }
}

private fun ReaderBackground.shifted(offset: Offset): ReaderBackground =
    if (offset == Offset.Zero) this else copy(
        rect = rect.translate(offset), scrollRect = scrollRect?.translate(offset),
        decorationClip = decorationClip?.translate(offset),
    )

private fun ReaderBorder.shifted(offset: Offset): ReaderBorder =
    if (offset == Offset.Zero) this else copy(
        rect = rect.translate(offset), scrollRect = scrollRect?.translate(offset),
        clipBottom = clipBottom?.plus(offset.y), decorationClip = decorationClip?.translate(offset),
    )

private data class ComposerCheckpoint(
    val draft: PageDraft,
    val used: Float,
    val flowPosition: Double,
    val leading: Float,
    val cloneLeading: Float,
    val acceptedEnds: Set<PreparedBox>,
    val positiveMargin: Float,
    val negativeMargin: Float,
    val offset: Int,
    val bands: List<ActiveBand>,
    val floats: List<FloatBand>,
)
