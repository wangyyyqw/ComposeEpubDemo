package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssBackgroundClip
import dev.composeepub.demo.css.CssBleed
import dev.composeepub.demo.css.CssOverflow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.css.CssBorders
import dev.composeepub.demo.css.CssClipPath
import dev.composeepub.demo.css.CssFilter
import dev.composeepub.demo.css.CssFilterKind
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.CssMixBlendMode
import dev.composeepub.demo.css.CssObjectFit
import dev.composeepub.demo.css.CssObjectPosition
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTransform
import dev.composeepub.demo.css.CssTextDecorationLine
import dev.composeepub.demo.css.CssWritingMode
import kotlin.math.floor

/** 章内坐标是可见原文的 UTF-16 半开区间。所有几何都是页内 CSS 像素。 */
class ReaderPage internal constructor(
    val spineIndex: Int,
    val chapterPath: String,
    val viewportWidth: Int,
    val viewportHeight: Int,
    val firstOffset: Int,
    val endOffset: Int,
    /** 当前页面的章锚点片段，长度等于 [endOffset] 减 [firstOffset]。 */
    val sourceText: String,
    val firstCfi: String?,
    val endCfi: String?,
    val lines: List<ReaderLine>,
    val images: List<ReaderImage>,
    internal val backgrounds: List<ReaderBackground>,
    internal val textSlices: List<ReaderTextSlice>,
    internal val borders: List<ReaderBorder> = emptyList(),
    /** 仅来自书籍真实 html 或 body 的非透明背景，用户主题或用户背景不设置此值。 */
    internal val authorPageBackground: Color? = null,
    /** 仅来自书籍真实 html 或 body 的渐变背景。 */
    internal val authorPageGradient: ReaderBackgroundGradient? = null,
    /** 仅来自书籍真实 html 或 body 的背景图。 */
    internal val authorPageBackgroundImage: ReaderBackgroundImage? = null,
    internal val rubies: List<ReaderRuby> = emptyList(),
    /** 表格格内正文；只参与定位和命中，绘制由已裁切的 textSlices 完成。 */
    val tableLines: List<ReaderLine> = emptyList(),
    /** 本页按元素分组的合成层；组按 [ReaderPaintGroup.order] 参与前景绘制。 */
    internal val paintGroups: List<ReaderPaintGroup> = emptyList(),
    /** 真实 html 或 body 的组不透明度；仅作者整页背景使用，正文由 body 的 PageBand 组处理。 */
    internal val authorPageOpacity: Float = 1f,
    /** 多帧画廊以单个原子占位参与本页绘制；帧正文仍保留独立普通页载荷。 */
    internal val galleries: List<ReaderGallery> = emptyList(),
    /** 分页器在本页真实流中消费的高度；未提供时由滚动布局从绘制几何回退推导。 */
    internal val flowExtent: Float = Float.NaN,
    /** writePage 实际裁掉的页尾普通文字行高留白。 */
    internal val tailTextTrim: Float = 0f,
    /** 固定版面与显式固定页分支在滚动布局中保留分页视口。 */
    internal val preserveScrollViewport: Boolean = false,
    internal val blockImageClips: Map<Int, ReaderBlockImageClip> = emptyMap(),
    internal val verticalFlow: Boolean = false,
) {
    /** 仅包含可由连续滚动宿主动态定位的 CSS sticky 组。 */
    val stickyGroups: List<ReaderStickyGroup> = paintGroups.mapNotNull { group ->
        group.stickyTop?.let { ReaderStickyGroup(group.id, group.borderBox, it) }
    }
    /** 同一页的组合和图层可能分别持有租约，计量标识不反向持有页面。 */
    internal val presentationKey = Any()
    private fun extendsTo(edge: (CssBleed) -> Boolean) =
        backgrounds.any { edge(it.bleed) } || borders.any { edge(it.bleed) } ||
            blockImageClips.values.any { edge(it.bleed) }

    internal val hasBleed = extendsTo { it.any }
    internal val hasImageMarginOverflow = blockImageClips.values.any { it.marginEdges.any }
    internal val hasMarginOverflow = hasImageMarginOverflow ||
        textSlices.any { it.marginEdges.any } ||
        backgrounds.any { it.marginEdges.any } || borders.any { it.marginEdges.any } ||
        rubies.any { it.marginEdges.any } || galleries.any { it.hasOuterShadow } || paintGroups.any { it.fixedToPaper }
    private val hasFixedBlockBackground = backgrounds.any { it.hasFixedAttachment }
    internal val hasFixedBackground = hasFixedBlockBackground ||
        authorPageBackgroundImage.hasFixedAttachment() || authorPageGradient.hasFixedAttachment()
    internal val paintPlan by lazy(LazyThreadSafetyMode.PUBLICATION) { ReaderPaintPlan(this) }
    val fullPageArtwork = images.any { it.fullPagePaint != null }
    /** 独立单图和悬浮封面共用整张纸，普通页及显式窗口适配保留阅读器边距。 */
    val isStandaloneImage: Boolean get() = images.singleOrNull()?.fullPagePaint?.standaloneSize != null
    /** 单个背景盒铺满纸面时沿用正文布局，隐藏阅读器角标。 */
    val isStandaloneBackground = backgrounds.any { it.standalone }
    /** 多看全屏窄图也占满纸面，隐藏角标无需改变图片的布局模式。 */
    val hidesReaderStatus: Boolean get() = isStandaloneBackground || isStandaloneImage ||
        images.singleOrNull()?.fullPagePaint?.duokanSlim == true
    val isCssFullPageImage: Boolean get() = isStandaloneImage && images.single().fullPagePaint?.floating != true

    internal var excludedPointerPaths: Set<List<Int>> = emptySet()
        private set

    internal fun withPointerExclusions(paths: Set<List<Int>>): ReaderPage = apply { excludedPointerPaths = paths }

    internal var isScrollSlice: Boolean = false
        private set

    internal fun withScrollSlice(value: Boolean = true): ReaderPage = apply { isScrollSlice = value }

    internal fun fixedBackgroundViewport(bounds: Rect?): Rect? = bounds.takeIf { hasFixedBlockBackground && !isScrollSlice }

    private var boxGeometry: List<ReaderInlineBox> = emptyList()
    val inlineBoxes: List<ReaderInlineBox> get() = boxGeometry
    private var tableFlow: List<ReaderTableFlowLine> = emptyList()
    internal val tableFlowLines: List<ReaderTableFlowLine> get() = tableFlow

    /** 仅在封页／复制发布前附加几何，保留原有页面构造入口。 */
    internal fun withInlineBoxes(boxes: List<ReaderInlineBox>): ReaderPage = apply { boxGeometry = boxes }

    internal fun withTableFlowLines(lines: List<ReaderTableFlowLine>): ReaderPage = apply { tableFlow = lines }
}

/** 表格外层的空显示行保留流终点、顺序和当前页格框，不生成额外文字或绘制步骤。 */
internal data class ReaderTableFlowLine(
    val bottom: Float, val order: Int, val cells: List<ReaderTableCell> = emptyList(),
    val paintGroupId: Int? = null,
)

/** 当前页可见的真实单元格。跨页及重复表头仍指向原元素，不占用正文偏移。 */
internal data class ReaderTableCell(val sourcePath: List<Int>, val rect: Rect, val order: Int)

/** 封页后绑定正文像素；定位、几何及全部装饰载荷继续共享，不改已发布页面。 */
internal fun ReaderPage.withImages(images: List<ReaderImage>, galleries: List<ReaderGallery> = this.galleries): ReaderPage = ReaderPage(
    spineIndex = spineIndex, chapterPath = chapterPath,
    viewportWidth = viewportWidth, viewportHeight = viewportHeight,
    firstOffset = firstOffset, endOffset = endOffset, sourceText = sourceText,
    firstCfi = firstCfi, endCfi = endCfi, lines = lines, images = images,
    backgrounds = backgrounds, textSlices = textSlices, borders = borders,
    authorPageBackground = authorPageBackground, authorPageGradient = authorPageGradient,
    authorPageBackgroundImage = authorPageBackgroundImage, rubies = rubies, tableLines = tableLines,
    paintGroups = paintGroups, authorPageOpacity = authorPageOpacity, galleries = galleries,
    flowExtent = flowExtent,
    tailTextTrim = tailTextTrim,
    preserveScrollViewport = preserveScrollViewport,
    blockImageClips = blockImageClips, verticalFlow = verticalFlow,
).withPointerExclusions(excludedPointerPaths).withInlineBoxes(inlineBoxes).withTableFlowLines(tableFlowLines)
    .withScrollSlice(isScrollSlice)

/** 画廊帧完整保留普通分页产物；页顶偏移将拆页内容拼成一张自然高的帧。 */
internal data class ReaderGalleryFrame(
    val sourcePath: List<Int>,
    val pages: List<ReaderPage>,
    val pageTops: List<Float>,
    val usedHeight: Float,
    val imageResourcePath: String?,
)

/** 画廊是一个正文流原子块；选择状态不进入分页结果，默认绘制帧零。 */
internal data class ReaderGallery(
    val sourcePath: List<Int>,
    val firstCfi: String?,
    val endCfi: String?,
    val sourceText: String,
    val startOffset: Int,
    val endOffset: Int,
    val rect: Rect,
    val scale: Float,
    val indicatorExtent: Float,
    val frames: List<ReaderGalleryFrame>,
    val selectedFrameIndex: Int = 0,
    val paintGroupId: Int? = null,
    val paintOrder: Int = 0,
) {
    val visibleFrame: ReaderGalleryFrame? get() = frames.getOrNull(selectedFrameIndex)
    val hasOuterShadow = visibleFrame?.pages?.any { page -> page.backgrounds.any { it.hasGalleryShadow } } == true
    val contentHeight: Float get() = (rect.height - indicatorExtent).coerceAtLeast(0f)
    val contentClip: Rect get() = rect.copy(bottom = rect.top + contentHeight)
    val frameLeft: Float get() = rect.left + rect.width * (1f - scale) / 2f

    /** CFI 先解析成真实 DOM 路径，再用路径段比较归属帧，不猜测字符串前缀。 */
    fun frameIndexForSourcePath(path: List<Int>): Int? = frames.indexOfFirst { frame ->
        path.size >= frame.sourcePath.size && frame.sourcePath.indices.all { path[it] == frame.sourcePath[it] }
    }.takeIf { it >= 0 }
}

// 保持裁剪路径坐标有限，取 Float 可连续表达整数的边界。
private const val OPEN_CLIP_EDGE = 16_777_216f

/** 同页同元素片段的合成组；子组嵌套在父组 saveLayer 内。 */
internal data class ReaderPaintGroup(
    val id: Int,
    val parentId: Int?,
    val opacity: Float,
    val order: Int,
    val clipPath: CssClipPath? = null,
    val filters: List<CssFilter> = emptyList(),
    val transforms: List<CssTransform> = emptyList(),
    val transformOriginX: CssLength = CssLength(50f, CssLengthUnit.Percent),
    val transformOriginY: CssLength = CssLength(50f, CssLengthUnit.Percent),
    val borderBox: Rect = Rect.Zero,
    val borders: CssBorders? = null,
    val padding: CssInsets = CssInsets(),
    val margin: CssInsets = CssInsets(),
    val backdropFilters: List<CssFilter> = emptyList(),
    /** 固定高度的行内原子内容裁剪；与命中和选区共享实际内容盒。 */
    val contentClip: Rect? = null,
    /** 正式滚动的自然效果参考盒；分页合成仍使用 [borderBox]。 */
    val scrollRect: Rect? = null,
    val zIndex: Int = 0,
    val overflow: CssOverflow = CssOverflow.Visible,
    /** 固定定位的子树按纸面测量，绘制时也使用纸面裁剪，仍服从祖先的局部裁剪。 */
    val fixedToPaper: Boolean = false,
    /** 背景滤镜使用本片外圆角，双轴溢出裁剪使用内圆角。 */
    val roundedBox: ReaderBackgroundBox? = null,
    val stickyTop: Float? = null,
) {
    val clipOverflow get() = overflow != CssOverflow.Visible
    val descendantClip: Rect? = if (clipOverflow) {
        // 未裁剪轴延伸到局部坐标边界，最终仍由纸面及祖先限制。
        val box = paddingBounds()
        val padding = when (overflow) {
            CssOverflow.ClipX -> box.copy(top = -OPEN_CLIP_EDGE, bottom = OPEN_CLIP_EDGE)
            CssOverflow.ClipY -> box.copy(left = -OPEN_CLIP_EDGE, right = OPEN_CLIP_EDGE)
            else -> box
        }
        contentClip?.intersect(padding) ?: padding
    } else contentClip
}

/** 单个切片内 sticky 元素的原始位置；组 ID 仅用于该 ReaderPage 的绘制 API。 */
class ReaderStickyGroup internal constructor(
    val id: Int,
    val bounds: Rect,
    val topInset: Float,
)

/** [layoutStart] 和 [layoutEnd] 是 [textLayout] 内的 UTF-16 位置。 */
data class ReaderLine internal constructor(
    val firstOffset: Int,
    val endOffset: Int,
    val rect: Rect,
    val baseline: Float,
    val sourceRuns: List<ReaderSourceRun>,
    val sourceMarkers: List<ReaderSourceMarker>,
    val hardBreak: Boolean,
    val firstCfi: String?,
    val endCfi: String?,
    val layoutStart: Int,
    val layoutEnd: Int,
    val textLayout: TextLayoutResult,
    val layoutOrigin: Offset,
    val writingMode: CssWritingMode = CssWritingMode.HorizontalTb,
    val verticalGlyphs: List<ReaderVerticalGlyph> = emptyList(),
    val verticalRubies: List<ReaderVerticalRuby> = emptyList(),
    internal val emphasisRuns: List<androidx.compose.ui.text.AnnotatedString.Range<ReaderTextEmphasis>> = emptyList(),
    internal val paintGroupId: Int? = null,
    internal val paintOrder: Int = 0,
    /** 行基础计算 CSS 的有序字族列表；null 表示未观测，不据此推断实际字形字体。 */
    val baseFontFamilies: List<String>? = null,
    /** 当前文字样式没有阴影、背景或装饰等超出字体度量的绘制效果。 */
    internal val continuationSafe: Boolean = false,
    /** 分页器实际应用到本页首部的文字 trim；仅本页首行可能非零。 */
    internal val textTopTrim: Float = 0f,
    /** 分页器实际应用到页尾文字的裁边量。其他行保留零值。 */
    internal val textBottomTrim: Float = 0f,
    internal val listMarker: ReaderListMarker? = null,
    /** 仅绘制载荷；尾字形没有新增原文、CFI 或可选择码元。 */
    internal val hyphenTail: ReaderLineTail? = null,
    internal val paintHyphenTail: Boolean = true,
    /** 软点测量行的真实原显示片段，保留字体投影与绘制注解；不含附加尾字形。 */
    internal val originalDisplayText: AnnotatedString? = null,
    /** 原显示片段在准备输入中的起点；只供还原后的逐行对齐使用。 */
    internal val originalDisplayStart: Int = 0,
    /** 本行测量、绘制与命中共享的标点及字距调整。 */
    internal val spacing: LineSpacing? = null,
) {
    /** 封页前绑定所属竖排片；列框和来源保留，裁剪只约束该片的绘制。 */
    internal var verticalFragment: ReaderVerticalFragment? = null
        private set

    internal fun withVerticalFragment(fragment: ReaderVerticalFragment?): ReaderLine = apply {
        verticalFragment = fragment
    }
}

internal data class ReaderLineTail(val layout: TextLayoutResult, val advance: Float, val offsetX: Float = 0f)

/** 同一竖排片共享不可变的来源范围和流占位裁剪框，不按相邻列坐标猜测归属。 */
internal data class ReaderVerticalFragment(
    val firstOffset: Int, val endOffset: Int, val clip: Rect,
    /** 正式分页按剩余高度重新分列，区别于普通的整块裁剪。 */
    val recolumned: Boolean,
)

/** 竖排手绘装饰保留原CSS三条线、作者色及块级主题覆盖来源。 */
internal data class ReaderVerticalDecoration(
    val lines: Set<CssTextDecorationLine>,
    val color: UInt?,
    val rootPaint: ReaderPaintStyle,
    val runColor: UInt,
)

/** [rect] 是 advance 占位格；先平移 [origin]，再绕零点旋转、缩放后绘制 [layout]。 */
data class ReaderVerticalGlyph internal constructor(
    val layoutStart: Int,
    val layoutEnd: Int,
    val rect: Rect,
    val layout: TextLayoutResult,
    val origin: Offset,
    val rotationDegrees: Float,
    val scale: Float = 1f,
    val combined: Boolean = false,
    /** 保留既有Compose装饰投影供页面观测；竖排绘制只消费decorationSource。 */
    val decoration: TextDecoration? = null,
    internal val emphasis: ReaderTextEmphasis? = null,
    /** 纵向装饰取原CSS字号；无装饰的注音和尾字不消费此值。 */
    internal val decorationFontSize: Float = 0f,
    internal val decorationSource: ReaderVerticalDecoration? = null,
)

/** 注音范围属于宿主段落；[glyphs] 的 UTF-16 位置只属于注音串，不构造正文来源。 */
data class ReaderVerticalRuby internal constructor(
    val baseStart: Int,
    val baseEnd: Int,
    val glyphs: List<ReaderVerticalGlyph>,
    internal val style: CssStyle? = null,
)

/** 翻页和试排只复制几何，真实 TLR 及来源保持共享。 */
internal fun ReaderLine.translated(delta: Offset): ReaderLine = copy(
    rect = rect.translate(delta), baseline = baseline + delta.y, layoutOrigin = layoutOrigin + delta,
    verticalGlyphs = verticalGlyphs.map { it.translated(delta) },
    verticalRubies = verticalRubies.map { ruby -> ruby.copy(glyphs = ruby.glyphs.map { it.translated(delta) }) },
).withVerticalFragment(verticalFragment?.let { it.copy(clip = it.clip.translate(delta)) })

private fun ReaderVerticalGlyph.translated(delta: Offset) = copy(rect = rect.translate(delta), origin = origin + delta)

/** [domPath] 以 EPUB 根元素为起点，使用原始子节点的零基下标。折叠空格可覆盖多个原始码元。 */
data class ReaderSourceRun internal constructor(
    val layoutStart: Int,
    val layoutEnd: Int,
    val firstOffset: Int,
    val endOffset: Int,
    val domPath: List<Int>,
    val domStart: Int,
    val domEnd: Int,
    /** 同一显示空格的其他原文片段，不增加显示或章内字符。 */
    val aliases: List<ReaderSourceAlias> = emptyList(),
    /** 实际测量码元到本段真实来源的映射；恒等段不分配。 */
    internal val textMap: Utf16TextMap? = null,
)

internal fun ReaderSourceRun.sourceBoundary(layout: Int, ceiling: Boolean = false): Int =
    textMap?.sourceAt(layout - layoutStart, ceiling) ?: (layout - layoutStart).coerceIn(0, endOffset - firstOffset)

/** 覆盖映射保留跨行 tab 的同一 DOM 码元；章内消费边界另按单调 sourceBoundary 推进。 */
internal fun ReaderSourceRun.intersectLayout(start: Int, end: Int, rebase: Int = 0): ReaderSourceRun? {
    val from = maxOf(layoutStart, start)
    val until = minOf(layoutEnd, end)
    if (from >= until) return null
    if (from == layoutStart && until == layoutEnd && rebase == 0) return this
    val sourceStart = sourceBoundary(from)
    val sourceEnd = sourceBoundary(until, ceiling = true)
    if (sourceStart >= sourceEnd) return null
    return copy(
        layoutStart = from - rebase, layoutEnd = until - rebase,
        firstOffset = firstOffset + sourceStart, endOffset = firstOffset + sourceEnd,
        domStart = domStart + sourceStart,
        domEnd = if (sourceEnd == endOffset - firstOffset) domEnd else domStart + sourceEnd,
        aliases = aliases.filter { it.layoutOffset in from until until }
            .map { it.copy(layoutOffset = it.layoutOffset - rebase) },
        textMap = textMap?.window(from - layoutStart, until - layoutStart),
    )
}

/** [layoutOffset] 指向所属段落内的一个折叠空格；原文区间仍按各节点独立保存。 */
data class ReaderSourceAlias internal constructor(
    val layoutOffset: Int,
    val domPath: List<Int>,
    val domStart: Int,
    val domEnd: Int,
)

enum class ReaderSourceMarkerKind { Image, HardBreak, InlineBox }

/** 图片占位和硬换行的章内范围。单独成块的图片及段首的 br 可以是零长度锚点。 */
data class ReaderSourceMarker internal constructor(
    val kind: ReaderSourceMarkerKind,
    val layoutOffset: Int,
    val firstOffset: Int,
    val endOffset: Int,
    val domPath: List<Int>?,
    val domStart: Int? = null,
    val domEnd: Int? = null,
)

/** 图片锚定在占位符之前或当前原文插入点。 */
data class ReaderImage internal constructor(
    val anchorOffset: Int,
    val domPath: List<Int>?,
    val cfi: String?,
    val resourcePath: String?,
    val rect: Rect,
    internal val bitmap: ImageBitmap?,
    internal val paintGroupId: Int? = null,
    internal val paintOrder: Int = 0,
    /** 内容视口内的实际绘制框；整页出血绘制另由 [fullPagePaint] 解析，不改变此几何。 */
    internal val drawRect: Rect? = null,
    /** 无配色的独立页面预览是否显示缺图占位色。正式纸面保留底色。 */
    val drawMissingPlaceholder: Boolean = true,
    /** 仅正式整页分支提供；普通块图与行内图始终使用内容视口裁剪。 */
    internal val fullPagePaint: ReaderFullPageImagePaint? = null,
    internal val isInline: Boolean = false,
) {
    val contentRect: Rect get() = drawRect ?: rect
    internal val cover: FloatingCover? = if (fullPagePaint?.floating == true) FloatingCover() else null

    /** 图片缩放和偏移不进入主构造，保持已发布的数据类 ABI 与 copy 签名。 */
    internal var imageFit: ReaderImageFit? = null
    internal var hasFloatMarker = false

    private fun preserveSource(image: ReaderImage): ReaderImage = image.also {
        it.imageFit = imageFit
        it.hasFloatMarker = hasFloatMarker
    }

    internal fun withSource(anchorOffset: Int = this.anchorOffset, bitmap: ImageBitmap? = this.bitmap): ReaderImage =
        preserveSource(copy(anchorOffset = anchorOffset, bitmap = bitmap))

    /** 仅替换几何与绘制归属，保留图片缩放和偏移。 */
    internal fun withGeometry(
        rect: Rect = this.rect,
        drawRect: Rect? = this.drawRect,
        paintGroupId: Int? = this.paintGroupId,
        paintOrder: Int = this.paintOrder,
    ): ReaderImage = preserveSource(copy(
        rect = rect, drawRect = drawRect, paintGroupId = paintGroupId, paintOrder = paintOrder,
    ))
}

internal data class ReaderImageFit(
    val objectFit: CssObjectFit,
    val objectPosition: CssObjectPosition,
    val intrinsicSize: Size?,
    val icon: SvgPathIcon?,
    val roundedBox: ReaderBackgroundBox?,
    val frame: InlineImageFrame? = null,
)

internal fun ResolvedImage.readerImageFit(frame: InlineImageFrame? = null): ReaderImageFit? {
    // 拉伸后两轴的剩余空间均为零，纯百分比定位仍可沿用直接绘制。
    if (frame == null && icon == null && roundedBox == null && objectFit == CssObjectFit.Fill &&
        objectPosition.x.resolve(0f) == 0f && objectPosition.y.resolve(0f) == 0f) return null
    return ReaderImageFit(objectFit, objectPosition, intrinsicSize, icon, roundedBox, frame)
}

/** 负外边距只影响绘制和命中边界，不参与多看出血判定。 */
internal data class ReaderBlockImageClip(
    val leading: Float, val insetTop: Float, val insetBottom: Float,
    val bleed: CssBleed = noBleed, val paper: Rect = Rect.Zero,
    val roundedBox: ReaderBackgroundBox? = null,
    val marginEdges: CssBleed = noBleed,
) {
    val clipEdges = bleed.withMargins(marginEdges)
}

internal data class ReaderFullPageImagePaint(
    val contain: Boolean,
    val horizontalAlignment: FullPageImageAlignment,
    val fill: Boolean = false,
    val floating: Boolean = false,
    /** 单图铺页保留原图尺寸，避免采样取整改变宽高比。 */
    val standaloneSize: IntSize? = null,
    val duokanSlim: Boolean = false,
)

internal data class ReaderBackground(
    val color: Color?,
    val rect: Rect,
    val gradient: ReaderBackgroundGradient? = null,
    val image: ReaderBackgroundImage? = null,
    val paintGroupId: Int? = null,
    val paintOrder: Int = 0,
    val mixBlendMode: CssMixBlendMode = CssMixBlendMode.Normal,
    /** 正式滚动的自然背景片；背景图尺寸和位置继续按该矩形解析。 */
    val scrollRect: Rect? = null,
    /** 浮动盒自身装饰的切片范围，背景色另按自身绘制盒裁剪。 */
    val decorationClip: Rect? = null,
    val tableCell: Boolean = false,
    val backgroundBox: ReaderBackgroundBox? = null,
    val bleed: CssBleed = noBleed,
    val tableRow: Boolean = false,
    val marginEdges: CssBleed = noBleed,
    val inlineMetrics: InlineBackgroundMetrics? = null,
    /** 行内背景所属文字行的绘制序；前景阶段按它插在本行文字之前。 */
    val inlineOrder: Int? = null,
    val standalone: Boolean = false,
)

internal fun CssMixBlendMode.toPaintBlendMode(): BlendMode = when (this) {
    CssMixBlendMode.Normal -> BlendMode.SrcOver
    CssMixBlendMode.Multiply -> BlendMode.Multiply
    CssMixBlendMode.Screen -> BlendMode.Screen
    CssMixBlendMode.Overlay -> BlendMode.Overlay
    CssMixBlendMode.Darken -> BlendMode.Darken
    CssMixBlendMode.Lighten -> BlendMode.Lighten
}

internal data class ReaderTextSlice(
    val layout: TextLayoutResult,
    val origin: Offset,
    val top: Float,
    val bottom: Float,
    val paintGroupId: Int? = null,
    val paintOrder: Int = 0,
    /** 表格生成该绘制带时的真实源行；续绘保留引用，坐标以各源行的 layoutOrigin 为基准。 */
    val tableSources: List<ReaderLine> = emptyList(),
    /** 仅校正栅格绘制，保持来源、裁剪、选区和分页的逻辑原点。 */
    val paintShiftY: Float = 0f,
    /** 独立塑形的文字行保留原段落，来源区间与实际字形使用同一主题。 */
    val sourceLayout: TextLayoutResult? = null,
    val paintBaseline: LinePaintBaseline? = null,
    val trimBaseline: LinePaintBaseline? = null,
    val marginEdges: CssBleed = noBleed,
) {
    val repeatedColumn get() = tableSources.singleOrNull()?.takeIf { it.verticalGlyphs.isNotEmpty() }

    fun paintShiftYAt(density: Float): Float =
        if (paintBaseline == null) paintShiftY else paintShiftY + paintBaseline.shiftPx(density, trimBaseline) / density
}

/** 基文范围属于该页 [lineIndex] 行的最终 TLR；注音没有独立的原文/选区位置。 */
internal data class ReaderRuby(
    val layout: TextLayoutResult,
    val origin: Offset,
    val baseStart: Int,
    val baseEnd: Int,
    val lineIndex: Int,
    val style: CssStyle?,
    val marginEdges: CssBleed = noBleed,
)

/** 在已经转换为 CSS 像素的 Canvas 中绘制页面。 */
fun DrawScope.drawReaderPage(page: ReaderPage) = drawReaderPage(page, null)

fun DrawScope.drawReaderPage(
    page: ReaderPage,
    paint: ReaderPagePaint?,
    paintAuthorBackground: Boolean = true,
    fullPageBounds: Rect? = null,
) {
    val paper = fullPageBounds?.takeIf { (page.hasBleed || page.hasMarginOverflow) && paint != null }
    val fixedViewport = paint?.fixedBackgroundViewport ?: page.fixedBackgroundViewport(fullPageBounds)
    val drawPaint = when {
        paper != null || fixedViewport != null -> paint?.onPaper(paper, fixedViewport)
        paint?.fixedBackgroundViewport != null -> paint.onPaper(paint.bleedBounds, null)
        else -> paint
    }
    val bounds = paper ?: page.contentBounds
    clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom) {
        if (paintAuthorBackground) {
            drawAuthorPageBackground(page, fixedViewport = fixedViewport)
        }
        // 仅整纸入口已铺满不透明底色。保持目标 alpha，避免彩色字形在快速混合时逐通道截断。
        val opaquePaper = fullPageBounds != null && paint?.palette?.background?.alpha == 1f
        if (paper == null && fullPageBounds != null && paint != null && page.canLayerWhiteInk(paint)) {
            // 保留纸面原点到正文的设备坐标，图层只分配到视口右下角。
            val bounds = fullPageBounds.copy(right = page.viewportWidth.toFloat(), bottom = page.viewportHeight.toFloat())
            val plainText = if (paint.underlines.isEmpty() && page.images.isEmpty()) page.sourceText else null
            if (drawWhiteLinkLayer(bounds, plainText) {
                    val pass = if (paint.underlines.isEmpty()) imagesFirstPass else normalPass
                    drawReaderGroupContent(page, drawPaint, null, pass = pass)
                }) return@clipRect
        }
        drawReaderGroupContent(page, drawPaint, null, if (opaquePaper) BlendMode.SrcAtop else BlendMode.SrcOver)
    }
    // 整页图保留原布局及来源，只在纸面入口提供 bounds 时按整纸重新解析 fit 和对齐。
    for (image in page.images) {
        if (image.fullPagePaint == null) continue
        if (fullPageBounds != null || image.cover != null) {
            val bounds = fullPageBounds ?: Rect(0f, 0f, page.viewportWidth.toFloat(), page.viewportHeight.toFloat())
            drawReaderFullPageImage(image, bounds, paint)
        } else {
            clipRect(right = page.viewportWidth.toFloat(), bottom = page.viewportHeight.toFloat()) {
                drawReaderImage(image, paint)
            }
        }
    }
}

/** 在宿主提供的视口坐标中重绘一个 sticky 组。 */
fun DrawScope.drawReaderStickyGroup(page: ReaderPage, groupId: Int, paint: ReaderPagePaint) {
    page.paintPlan.group(groupId)?.let { drawReaderPaintGroup(page, it, paint, normalPass) }
}

// 透明预览、作者背景及依赖底图的混合仍直接画到原画布。
private fun ReaderPage.canLayerWhiteInk(paint: ReaderPagePaint): Boolean {
    if (paint.palette.background != Color.White || authorPageBackground != null || authorPageGradient != null ||
        authorPageBackgroundImage != null || paintGroups.isNotEmpty()) return false
    if (paint.underlines.isNotEmpty()) return backgrounds.all { it.mixBlendMode == CssMixBlendMode.Normal }
    return backgrounds.isEmpty() && borders.isEmpty() && galleries.isEmpty() &&
        (images.isEmpty() || images.any { it.bitmap != null } && images.all { it.isInline })
}

internal sealed class ReaderPaintStep {
    abstract val order: Int

    internal class Background(val item: ReaderBackground) : ReaderPaintStep() {
        override val order get() = item.paintOrder
    }

    internal class Outline(val item: ReaderBackground) : ReaderPaintStep() {
        override val order get() = item.paintOrder
    }

    internal class Border(val item: ReaderBorder) : ReaderPaintStep() {
        override val order get() = item.paintOrder
    }

    enum class TextClip { Viewport, Band, None }

    class Text(val slice: ReaderTextSlice, val clip: TextClip, val opaqueBase: Boolean) : ReaderPaintStep() {
        override val order get() = slice.paintOrder
    }

    class Line(val line: ReaderLine, val clipVertical: Boolean) : ReaderPaintStep() {
        override val order get() = line.paintOrder
    }

    data class Ruby(val ruby: ReaderRuby, override val order: Int) : ReaderPaintStep()

    data class Image(val image: ReaderImage) : ReaderPaintStep() {
        override val order get() = image.paintOrder
    }

    data class Gallery(val gallery: ReaderGallery) : ReaderPaintStep() {
        override val order get() = gallery.paintOrder
    }

    class Group(val group: ReaderPaintGroup) : ReaderPaintStep() {
        override val order get() = group.order
        val matrix = readerTransformMatrix(group.transforms, group.borderBox, group.transformOriginX, group.transformOriginY)
        val clipBox = group.clipPath?.let {
            clipReferenceBox(it, group.borderBox, group.borders ?: CssBorders(), group.padding)
        } ?: group.borderBox
        val shape = group.clipPath?.let { clipPathFor(it, clipBox) }
        val backdropShape = if (group.backdropFilters.isEmpty()) null else group.roundedBox?.outline(group.borderBox)
        val overflowCorners = group.overflowCorners()
        val overflowPath = overflowCorners?.let { Path().apply { addRoundRect(it) } }
    }
}

private val ReaderBackground.hasFixedAttachment get() = image.hasFixedAttachment() || gradient.hasFixedAttachment()

internal fun DrawScope.drawReaderBackground(background: ReaderBackground, prepared: Boolean = true, fixedViewport: Rect? = null) {
    val rect = background.paintRect(density, prepared)
    if (background.inlineMetrics != null && background.backgroundBox == null && background.color != null &&
        background.decorationClip == null && background.gradient == null && background.image == null
    ) {
        drawRect(background.color, rect.topLeft, rect.size, blendMode = background.mixBlendMode.toPaintBlendMode())
        return
    }
    val content: DrawScope.() -> Unit = { drawBackgroundContent(background, rect, fixedViewport) }
    val clip = background.decorationClip.takeUnless { background.tableRow }
    val outline = background.backgroundBox?.outline(rect)
    val box = background.backgroundBox?.takeIf { !it.decoration?.shadows.isNullOrEmpty() }
    val draw: DrawScope.() -> Unit = {
        if (box != null) {
            val opaque = background.color?.alpha == 1f && box.colorClip == CssBackgroundClip.BorderBox &&
                background.mixBlendMode == CssMixBlendMode.Normal && !background.tableRow
            drawBoxShadows(box, rect, inset = false, opaque = opaque)
        }
        if (outline == null) content() else clipPath(outline, block = content)
        if (box != null) drawBoxShadows(box, rect, inset = true)
    }
    if (clip == null) draw() else clipRect(clip.left, clip.top, clip.right, clip.bottom, block = draw)
}

private fun DrawScope.drawBackgroundContent(background: ReaderBackground, rect: Rect, fixedViewport: Rect?) {
    val rowClip = background.decorationClip.takeIf { background.tableRow }
    val blend = background.mixBlendMode.toPaintBlendMode()
    if (background.image == null && background.gradient == null) {
        drawBackgroundFill(background, rect, rowClip, blend)
        return
    }
    val area = BackgroundArea(rect, background.backgroundBox.takeIf { rowClip == null }, rowClip, fixedViewport)
    if (blend == BlendMode.SrcOver) {
        drawBackgroundFill(background, rect, rowClip, blend)
        drawBackgroundLayers(area, background.image, background.gradient)
        return
    }
    // 先在透明层内叠加底色与所有背景图，再将结果与背板混合一次。
    val canvas = drawContext.canvas
    canvas.saveLayer(rowClip ?: rect, Paint().apply { blendMode = blend })
    try {
        drawBackgroundFill(background, rect, rowClip, BlendMode.SrcOver)
        drawBackgroundLayers(area, background.image, background.gradient)
    } finally {
        canvas.restore()
    }
}

private fun DrawScope.drawBackgroundFill(background: ReaderBackground, rect: Rect, rowClip: Rect?, blend: BlendMode) {
    background.color?.let { fill ->
        if (rowClip != null) {
            // 相邻表格行共用小数边界，硬边填充避免同一像素被两行分别混合。
            drawContext.canvas.drawRect(rowClip, Paint().apply {
                isAntiAlias = false
                color = fill
                blendMode = blend
            })
        } else {
            val box = background.backgroundBox
            val area = box?.clip(rect) ?: rect
            if (area.isEmpty) return
            val clip = box?.innerClip(rect, area)
            val draw: DrawScope.() -> Unit = {
                if (!drawReaderSolidRect(area, fill, blend)) drawRect(fill, area.topLeft, area.size, blendMode = blend)
            }
            if (clip == null) clipRect(area.left, area.top, area.right, area.bottom, block = draw)
            else clipPath(clip, block = draw)
        }
    }
}

/** 组自身的底和框先于负层级子组。普通块按文档序逐盒画底和框，文字、替换图及定位组在前景叠放。 */
private enum class PaintPhase { OwnBox, Negative, Decoration, Foreground, Outline, Positive }

private fun ReaderPaintStep.phase(owner: Int?): PaintPhase = when (this) {
    is ReaderPaintStep.Outline -> PaintPhase.Outline
    is ReaderPaintStep.Background -> when {
        order == owner -> PaintPhase.OwnBox
        item.inlineOrder != null -> PaintPhase.Foreground
        else -> PaintPhase.Decoration
    }
    is ReaderPaintStep.Border -> when {
        order == owner -> PaintPhase.OwnBox
        item.inlineOrder != null -> PaintPhase.Foreground
        else -> PaintPhase.Decoration
    }
    is ReaderPaintStep.Group -> when {
        group.zIndex < 0 -> PaintPhase.Negative
        group.zIndex > 0 -> PaintPhase.Positive
        else -> PaintPhase.Foreground
    }
    else -> PaintPhase.Foreground
}

/** 行内背景和底边排在所属行文字之前、上一行文字之后；其余前景保持原绘制序。 */
private fun ReaderPaintStep.foregroundOrder(): Float = when (this) {
    is ReaderPaintStep.Background -> item.inlineOrder?.let { it - 0.5f } ?: order.toFloat()
    is ReaderPaintStep.Border -> item.inlineOrder?.let { it - 0.5f } ?: order.toFloat()
    else -> order.toFloat()
}

/** 页面发布后绘制顺序不变。一次归组，避免每画一个嵌套组都遍历整页。 */
internal class ReaderPaintPlan(page: ReaderPage) {
    private val groups = page.paintGroups.associateBy({ it.id }, ReaderPaintStep::Group)
    private val steps = mutableMapOf<Int?, MutableList<ReaderPaintStep>>()

    init {
        for (item in page.backgrounds) {
            add(item.paintGroupId, ReaderPaintStep.Background(item))
            if ((item.backgroundBox?.decoration?.outline?.effectiveWidth ?: 0f) > 0f) {
                add(item.paintGroupId, ReaderPaintStep.Outline(item))
            }
        }
        for (item in page.borders) add(item.paintGroupId, ReaderPaintStep.Border(item))
        for (slice in page.textSlices) {
            // 重复表头没有第二份原文行，直接复用绘制片中的竖排字格。
            val column = slice.repeatedColumn
            if (column == null) add(slice.paintGroupId, textStep(page, slice))
            else add(slice.paintGroupId, ReaderPaintStep.Line(column, groups[slice.paintGroupId]?.matrix == null))
        }
        for (line in page.lines + page.tableLines) {
            if (line.emphasisRuns.isNotEmpty() || line.verticalGlyphs.isNotEmpty() || line.verticalRubies.isNotEmpty() ||
                line.listMarker != null || line.hyphenTail != null && line.paintHyphenTail
            ) add(line.paintGroupId, ReaderPaintStep.Line(line, groups[line.paintGroupId]?.matrix == null))
        }
        for (ruby in page.rubies) {
            val line = page.lines.getOrNull(ruby.lineIndex) ?: continue
            add(line.paintGroupId, ReaderPaintStep.Ruby(ruby, line.paintOrder + 1))
        }
        for (image in page.images) {
            if (image.fullPagePaint == null) add(image.paintGroupId, ReaderPaintStep.Image(image))
        }
        for (gallery in page.galleries) add(gallery.paintGroupId, ReaderPaintStep.Gallery(gallery))
        for (step in groups.values) add(step.group.parentId, step)
        for ((id, list) in steps) {
            val owner = groups[id]?.order
            // 稳定排序保留同一盒的背景、边框次序和同层兄弟的文档序。
            list.sortWith(compareBy({ it.phase(owner) }, { (it as? ReaderPaintStep.Group)?.group?.zIndex ?: 0 }, { it.foregroundOrder() }))
        }
    }

    // 祖先变换、多原点和浮动底色只取决于封页几何，翻页动画每帧直接复用。
    private fun textStep(page: ReaderPage, slice: ReaderTextSlice): ReaderPaintStep.Text {
        val group = groups[slice.paintGroupId]
        val direct = group?.matrix != null
        var ancestor = group
        while (ancestor != null && ancestor.matrix == null) ancestor = groups[ancestor.group.parentId]
        // 即使本页只有一个切片，变换也可能把同一布局中属于邻页的行移回视口。
        val layout = slice.layout
        val bandOnly = ancestor != null && layout.lineCount > 1 && (
            slice.top > slice.origin.y + layout.getLineTop(0) + .01f ||
                slice.bottom < slice.origin.y + layout.getLineBottom(layout.lineCount - 1) - .01f
            )
        val clip = when {
            bandOnly -> ReaderPaintStep.TextClip.Band
            direct -> ReaderPaintStep.TextClip.None
            else -> ReaderPaintStep.TextClip.Viewport
        }
        return ReaderPaintStep.Text(slice, clip, !direct && page.hasOpaqueFloatBase(slice))
    }

    private fun add(id: Int?, step: ReaderPaintStep) {
        steps.getOrPut(id?.takeIf(groups::containsKey)) { mutableListOf() }.add(step)
    }

    fun hasTransform(groupId: Int?): Boolean {
        var group = groups[groupId]?.group
        while (group != null) {
            if (group.transforms.isNotEmpty()) return true
            group = groups[group.parentId]?.group
        }
        return false
    }

    /** 只比较共同祖先下的直接分支，子组的高层级不能越过父组。普通前景在零层。 */
    fun drawsAbove(id: Int?, order: Int, otherId: Int?, otherOrder: Int): Boolean {
        var left = groups[id]?.group
        var right = groups[otherId]?.group
        var first: ReaderPaintGroup? = null
        var second: ReaderPaintGroup? = null
        var difference = depth(left) - depth(right)
        while (left !== right) {
            val advanceLeft = difference >= 0
            val advanceRight = difference <= 0
            if (advanceLeft) {
                first = left
                left = groups[left?.parentId]?.group
                difference--
            }
            if (advanceRight) {
                second = right
                right = groups[right?.parentId]?.group
                difference++
            }
        }
        val level = (first?.zIndex ?: 0).compareTo(second?.zIndex ?: 0)
        return if (level != 0) level > 0 else (first?.order ?: order) > (second?.order ?: otherOrder)
    }

    private fun depth(start: ReaderPaintGroup?): Int {
        var depth = 0
        var group = start
        while (group != null) {
            depth++
            group = groups[group.parentId]?.group
        }
        return depth
    }

    fun group(id: Int): ReaderPaintStep.Group? = groups[id]

    fun stepsFor(id: Int?): List<ReaderPaintStep> = steps[id].orEmpty()
}

private fun ReaderPaintGroup.paddingBounds(): Rect {
    val sides = borders ?: return borderBox
    return Rect(borderBox.left + sides.left.effectiveWidth, borderBox.top + sides.top.effectiveWidth,
        borderBox.right - sides.right.effectiveWidth, borderBox.bottom - sides.bottom.effectiveWidth)
}

private fun ReaderPaintGroup.overflowCorners(): RoundRect? {
    val box = roundedBox ?: return null
    if (!overflow.clipsX || !overflow.clipsY) return null
    val bounds = paddingBounds()
    if (bounds.isEmpty) return null
    val inner = box.innerShape(borderBox, bounds)
    return inner.radius?.insetRoundRect(bounds, bounds, inner.starts, inner.ends)
}

private class PageDrawPass(val stop: ReaderPaintStep.Group? = null, val imagesFirst: Boolean = false)

private val normalPass = PageDrawPass()
private val imagesFirstPass = PageDrawPass(imagesFirst = true)

/** 裁剪仅作用于后代，外框自身的背景、边框和轮廓保持完整。 */
private inline fun DrawScope.clipDescendant(
    owner: ReaderPaintStep.Group?, step: ReaderPaintStep, draw: DrawScope.() -> Unit,
) {
    val group = owner?.group ?: return draw()
    val clip = group.descendantClip ?: return draw()
    if (!group.clipOverflow || step.phase(group.order) == PaintPhase.OwnBox ||
        step is ReaderPaintStep.Outline && step.order == group.order
    ) return draw()
    val path = owner.overflowPath
    if (path != null && group.contentClip == null) return clipPath(path, block = draw)
    clipRect(clip.left, clip.top, clip.right, clip.bottom) {
        if (path == null) draw() else clipPath(path, block = draw)
    }
}

private fun DrawScope.drawReaderGroupContent(
    page: ReaderPage, paint: ReaderPagePaint?, owner: ReaderPaintStep.Group?, inkBlend: BlendMode = BlendMode.SrcOver,
    pass: PageDrawPass = normalPass,
) {
    val plan = page.paintPlan
    val group = owner?.group
    // 白纸行内图先于字形采样，仅在没有装饰和合成组时启用。
    val imagesFirst = pass.imagesFirst
    if (imagesFirst) for (image in page.images) drawReaderImage(image, paint)
    for (step in plan.stepsFor(group?.id)) {
        if (step === pass.stop) break
        if (imagesFirst && step is ReaderPaintStep.Image) continue
        val edges = when (step) {
            is ReaderPaintStep.Background -> step.item.bleed.withMargins(step.item.marginEdges)
            is ReaderPaintStep.Outline -> step.item.bleed.withMargins(step.item.marginEdges)
            is ReaderPaintStep.Border -> step.item.bleed.withMargins(step.item.marginEdges)
            is ReaderPaintStep.Text -> step.slice.marginEdges
            is ReaderPaintStep.Ruby -> step.ruby.marginEdges
            is ReaderPaintStep.Group -> allEdges
            is ReaderPaintStep.Gallery -> if (step.gallery.hasOuterShadow) allEdges else noBleed
            is ReaderPaintStep.Image -> page.blockImageClips[step.order]?.clipEdges
            else -> null
        }
        page.clipContent(this, paint?.bleedBounds, if (group?.fixedToPaper == true) allEdges else edges ?: noBleed) {
            clipDescendant(owner, step) { drawReaderStep(page, step, paint, inkBlend, pass) }
        }
    }
}

private fun ReaderBackground.onPaper(paper: Rect?): ReaderBackground =
    if (paper == null || !bleed.any) this else copy(rect = rect.expandedTo(paper, bleed))

private fun DrawScope.drawReaderStep(
    page: ReaderPage, step: ReaderPaintStep, paint: ReaderPagePaint?, inkBlend: BlendMode, pass: PageDrawPass,
) {
    val paper = paint?.bleedBounds
    when (step) {
        is ReaderPaintStep.Background -> {
            val item = step.item.onPaper(paper)
            if (paint?.decorations?.background?.invoke(this, item) != true) {
                // 非根变换会让 fixed 跟随盒。连续滚动切片没有宿主视口原点，也沿用盒定位。
                val viewport = if (item.hasFixedAttachment &&
                    (!page.isScrollSlice || paint?.fixedBackgroundViewport != null) &&
                    !page.paintPlan.hasTransform(item.paintGroupId)
                ) {
                    paint?.fixedBackgroundViewport ?: page.contentBounds
                } else null
                drawReaderBackground(item, paint != null, viewport)
            }
        }
        is ReaderPaintStep.Outline -> {
            val item = step.item.onPaper(paper)
            if (paint?.decorations?.outline?.invoke(this, item) != true) drawBoxOutline(item, paint != null)
        }
        is ReaderPaintStep.Border -> {
            val border = step.item
            val item = if (paper == null || !border.bleed.any) border else
                border.copy(rect = border.rect.expandedTo(paper, border.bleed))
            if (paint?.decorations?.border?.invoke(this, item) != true) drawReaderBorder(item, inkBlend)
        }
        is ReaderPaintStep.Text -> drawReaderTextSlice(step, page.viewportWidth, paint, inkBlend)
        is ReaderPaintStep.Line -> {
            step.line.listMarker?.let { drawReaderListMarker(step.line, it, paint?.palette, page.authorPageBackground != null) }
            drawReaderLineDecorations(step.line, paint, inkBlend, step.clipVertical,
                page.authorPageBackground != null || page.authorPageGradient != null || page.authorPageBackgroundImage != null)
        }
        is ReaderPaintStep.Ruby -> withTextStyleCache { drawText(paint?.layoutFor(step.ruby.layout) ?: step.ruby.layout, topLeft = step.ruby.origin) }
        is ReaderPaintStep.Image -> drawReaderImage(step.image, paint, page.blockImageClips[step.order])
        is ReaderPaintStep.Gallery -> drawReaderGallery(step.gallery, paint, page.contentBounds)
        is ReaderPaintStep.Group -> if (step.group.id !in paint?.suppressedGroupIds.orEmpty()) {
            drawReaderPaintGroup(page, step, paint, pass)
        }
    }
}

private val ReaderBackground.hasGalleryShadow: Boolean
    get() = paintGroupId == null && decorationClip == null &&
        backgroundBox?.decoration?.shadows?.any { !it.inset } == true

private fun DrawScope.drawReaderGallery(gallery: ReaderGallery, paint: ReaderPagePaint?, viewport: Rect) {
    val frame = gallery.visibleFrame ?: return
    if (gallery.scale <= 0f || gallery.contentHeight <= 0f) return
    val clip = if (gallery.paintGroupId == null) gallery.contentClip.intersect(viewport) else gallery.contentClip
    if (clip.isEmpty) return
    for ((index, page) in frame.pages.withIndex()) {
        val top = frame.pageTops[index]
        val origin = Offset(gallery.frameLeft, gallery.rect.top)
        val offset = Offset(-gallery.rect.left, top)
        val visible = Rect((clip.topLeft - origin) / gallery.scale - offset,
            (clip.bottomRight - origin) / gallery.scale - offset).intersect(page.contentBounds)
        if (visible.isEmpty) continue
        withTransform({
            translate(origin.x, origin.y)
            scale(gallery.scale, gallery.scale, pivot = Offset.Zero)
            translate(offset.x, offset.y)
        }) {
            // 只补绘完整可见框在裁剪区外的阴影。正文和图片仍受画廊与页面双重裁剪。
            if (gallery.hasOuterShadow) clipRect(visible.left, visible.top, visible.right, visible.bottom, ClipOp.Difference) {
                for (background in page.backgrounds) {
                    if (!background.hasGalleryShadow) continue
                    val rect = background.paintRect(density, paint != null)
                    if (rect.intersect(visible) == rect) drawBoxShadows(background.backgroundBox ?: continue, rect, inset = false)
                }
            }
            clipRect(visible.left, visible.top, visible.right, visible.bottom) {
                drawReaderPage(page, paint, paintAuthorBackground = false)
            }
        }
    }
}

// 不透明底色已在组内铺好时，保持目标 alpha，避免快速混合截断字形边缘的颜色。
// 装饰裁剪不约束文字。溢出行及半透明底色仍需在透明图层上正常叠加。
private fun ReaderPage.hasOpaqueFloatBase(slice: ReaderTextSlice): Boolean {
    val group = slice.paintGroupId ?: return false
    return backgrounds.any { background ->
        val clip = background.decorationClip ?: return@any false
        if (background.paintGroupId != group || background.color?.alpha != 1f) return@any false
        val area = background.rect.intersect(clip)
        slice.top > area.top && slice.bottom < area.bottom &&
            slice.origin.x > area.left && slice.origin.x + slice.layout.size.width < area.right
    }
}

private fun ReaderTextSlice.hasIndependentDecorations(paint: ReaderPagePaint?): Boolean =
    layout.lineCount == 1 && tableSources.isEmpty() && paint?.underlines?.get(layout)?.any { it.cssLine != null } == true

private fun DrawScope.drawReaderTextSlice(
    step: ReaderPaintStep.Text, viewportWidth: Int, paint: ReaderPagePaint?, inkBlend: BlendMode,
) {
    val slice = step.slice
    val clipped = step.clip != ReaderPaintStep.TextClip.None
    if (clipped) {
        val clipBandOnly = step.clip == ReaderPaintStep.TextClip.Band
        // 单独塑形的一行不含邻页文字。装饰线可伸出行带，外层仍按作者裁剪与纸面边界限制。
        val extend = slice.hasIndependentDecorations(paint)
        // 旋转超大裁剪矩形会丢失行带精度。横向覆盖布局和视口，并为移回页内的墨迹留出余量。
        clipRect(
            left = if (clipBandOnly || slice.marginEdges.left) minOf(0f, slice.origin.x) - viewportWidth else 0f,
            top = if (extend) minOf(0f, slice.top) else slice.top,
            right = if (clipBandOnly || slice.marginEdges.right) maxOf(viewportWidth.toFloat(), slice.origin.x + slice.layout.size.width) + viewportWidth
                else viewportWidth.toFloat(),
            bottom = if (extend) maxOf(size.height, slice.bottom) else slice.bottom,
        ) {
            drawReaderTextInk(slice, paint, inkBlend, clipped, step.opaqueBase)
        }
    } else {
        drawReaderTextInk(slice, paint, inkBlend, clipped, step.opaqueBase)
    }
}

// 格内图片另行绘制。保留来源行供命中和定位，避免高占位行平移整段时重画邻行文字。
private fun ReaderTextSlice.isTableObjectOnly(): Boolean {
    if (tableSources.isEmpty() || layout.layoutInput.placeholders.isEmpty()) return false
    val text = layout.layoutInput.text.text
    return tableSources.all { line ->
        (line.layoutStart until line.layoutEnd).all { text[it] == '\uFFFC' || text[it].isWhitespace() }
    }
}

/** 在调用方完成裁剪与坐标变换后，绘制同一文字带的字形、阴影和装饰线。 */
internal fun DrawScope.drawReaderTextInk(
    slice: ReaderTextSlice, paint: ReaderPagePaint?, inkBlend: BlendMode, clipped: Boolean, opaqueBase: Boolean = false,
) {
    if (slice.isTableObjectOnly()) return
    val layout = paint?.layoutFor(slice.layout) ?: slice.layout
    // 未准备配色的旧绘制入口使用原生布局坐标，保留与直接 drawText 相同的行带。
    val shift = if (paint == null) slice.paintShiftY else slice.paintShiftYAt(density)
    val origin = slice.origin + Offset(0f, shift)
    val blend = if (opaqueBase) BlendMode.SrcAtop else inkBlend
    val shadows = if (paint == null) layout.textShadowPaint() else paint.shadows[slice.layout]
    val strokes = paint?.underlines?.get(slice.layout)
    val extend = clipped && slice.hasIndependentDecorations(paint)
    fun drawStrokes(behind: Boolean) {
        strokes?.forEach {
            if (it.behindText != behind) return@forEach
            val rect = it.paintRect(origin, density)
            if (!clipped || extend || (rect.top < slice.bottom && rect.bottom > slice.top)) {
                drawCssDecoration(rect, it, inkBlend)
            }
        }
    }
    // 仅放开装饰线，阴影和字形仍按原来的行带绘制。
    var foreground = layout
    if (shadows != null) clipGlyphs(slice, extend) { foreground = shadows.drawShadows(this, origin, blend) }
    drawStrokes(true)
    clipGlyphs(slice, extend) { withTextStyleCache { drawText(foreground, topLeft = origin, blendMode = blend) } }
    drawStrokes(false)
}

private inline fun DrawScope.clipGlyphs(slice: ReaderTextSlice, extend: Boolean, draw: DrawScope.() -> Unit) {
    if (!extend) return draw()
    clipRect(minOf(0f, slice.origin.x) - size.width, slice.top,
        maxOf(size.width, slice.origin.x + slice.layout.size.width) + size.width, slice.bottom, block = draw)
}

private fun DrawScope.drawReaderLineDecorations(
    line: ReaderLine, paint: ReaderPagePaint?, inkBlend: BlendMode, clipVertical: Boolean, preserveExplicit: Boolean,
) {
    val clip = line.verticalFragment?.clip.takeIf { clipVertical }
    val content: DrawScope.() -> Unit = {
        drawReaderTextEmphasis(listOf(line), paint)
        if (line.writingMode == CssWritingMode.HorizontalTb && line.paintHyphenTail) line.hyphenTail?.let { tail ->
            withTextStyleCache { drawText(paint?.layoutFor(tail.layout) ?: tail.layout,
                topLeft = Offset(line.rect.left + tail.offsetX, line.rect.top)) }
        }
        for (glyph in line.verticalGlyphs) drawReaderVerticalGlyph(glyph, paint, preserveExplicit)
        for (ruby in line.verticalRubies) for (glyph in ruby.glyphs) drawReaderVerticalGlyph(glyph, paint, preserveExplicit, inkBlend)
    }
    if (clip == null) content() else clipRect(clip.left, clip.top, clip.right, clip.bottom) { content() }
}

private fun DrawScope.drawReaderPaintGroup(
    page: ReaderPage, step: ReaderPaintStep.Group, paint: ReaderPagePaint?, pass: PageDrawPass,
) {
    val group = step.group
    if (group.opacity <= 0f) return
    val bounds = paint?.bleedBounds ?: page.contentBounds
    if (group.opacity >= 1f) {
        drawReaderTransformedGroup(page, step, paint, pass)
        return
    }
    drawIntoCanvas { canvas -> canvas.saveLayer(bounds, Paint().apply { alpha = group.opacity }) }
    try {
        drawReaderTransformedGroup(page, step, paint, pass)
    } finally {
        drawIntoCanvas { it.restore() }
    }
}

private fun DrawScope.drawReaderTransformedGroup(
    page: ReaderPage, step: ReaderPaintStep.Group, paint: ReaderPagePaint?, pass: PageDrawPass,
) {
    val matrix = step.matrix
    if (matrix != null) {
        withTransform({ transform(matrix) }) { drawReaderClippedGroup(page, step, paint, pass) }
    } else {
        drawReaderClippedGroup(page, step, paint, pass)
    }
}

private fun DrawScope.drawReaderClippedGroup(
    page: ReaderPage, step: ReaderPaintStep.Group, paint: ReaderPagePaint?, pass: PageDrawPass,
) {
    val group = step.group
    fun drawContent() {
        if (group.clipPath == null) drawReaderFilterGroup(page, step, paint, pass)
        else step.shape?.let { path -> clipPath(path) { drawReaderFilterGroup(page, step, paint, pass) } }
    }
    val bounds = group.contentClip
    if (bounds != null) {
        clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom) { drawContent() }
    } else drawContent()
}

private fun DrawScope.drawReaderFilterGroup(
    page: ReaderPage, step: ReaderPaintStep.Group, paint: ReaderPagePaint?, pass: PageDrawPass,
) {
    val group = step.group
    val filters = group.filters
    if (filters.isEmpty()) {
        drawReaderPaintGroupBody(page, step, paint, pass)
        return
    }
    val bounds = Rect(
        -128f, -128f,
        page.viewportWidth.toFloat() + 128f, page.viewportHeight.toFloat() + 128f,
    )
    val drawBody: DrawScope.() -> Unit = { drawReaderPaintGroupBody(page, step, paint, pass) }
    for (filter in filters) {
        if (filter.kind == CssFilterKind.DropShadow) drawReaderDropShadow(filter, bounds) { drawBody(this) }
    }
    drawReaderFilterChain(filters, bounds) { drawBody(this) }
}

/** 按声明顺序从内到外包装滤镜；drop-shadow 由调用方单独垫在内容下方。 */
private fun DrawScope.drawReaderFilterChain(
    filters: List<CssFilter>,
    bounds: Rect,
    body: DrawScope.() -> Unit,
) {
    fun render(scope: DrawScope, index: Int) {
        if (index < 0) {
            body(scope)
            return
        }
        val filter = filters[index]
        when (filter.kind) {
            CssFilterKind.DropShadow -> render(scope, index - 1)
            CssFilterKind.Blur -> {
                if (filter.amount > 0f) {
                    drawBlurFilterLayer(scope, bounds, filter.amount) { render(this, index - 1) }
                } else {
                    render(scope, index - 1)
                }
            }
            else -> {
                val layerPaint = readerFilterLayerPaint(filter) ?: return
                scope.drawIntoCanvas { it.saveLayer(bounds, layerPaint) }
                try {
                    render(scope, index - 1)
                } finally {
                    scope.drawIntoCanvas { it.restore() }
                }
            }
        }
    }
    render(this, filters.lastIndex)
}

private fun readerFilterLayerPaint(filter: CssFilter): Paint? = when (filter.kind) {
    CssFilterKind.Blur, CssFilterKind.DropShadow -> null
    else -> Paint().apply {
        colorFilter = ColorFilter.colorMatrix(ColorMatrix(cssFilterColorMatrix(filter)))
    }
}

private fun DrawScope.drawReaderDropShadow(
    filter: CssFilter,
    bounds: Rect,
    body: DrawScope.() -> Unit,
) {
    val shadow = filter.shadow ?: return
    var layers = 0
    drawIntoCanvas { it.saveLayer(bounds, Paint()) }
    layers++
    drawIntoCanvas {
        it.saveLayer(bounds, Paint().apply {
            colorFilter = ColorFilter.tint(Color(shadow.color.toInt()), BlendMode.SrcIn)
        })
    }
    layers++
    val sigma = (shadow.blur / 2f).coerceAtLeast(0f)
    try {
        val drawOffset = { withTransform({ translate(shadow.offsetX, shadow.offsetY) }) { body() } }
        if (sigma > 0f) drawBlurFilterLayer(this, bounds, sigma) { drawOffset() } else drawOffset()
    } finally {
        repeat(layers) { drawIntoCanvas { it.restore() } }
    }
}

private fun DrawScope.drawReaderPaintGroupBody(
    page: ReaderPage, step: ReaderPaintStep.Group, paint: ReaderPagePaint?, pass: PageDrawPass,
) {
    // 重放早先的组时保留前景和常规滤镜，不再递归采样更早的背板。
    if (pass.stop == null) drawReaderBackdropFilter(page, step, paint)
    drawReaderGroupContent(page, paint, step, pass = pass)
}

/** 从当前组退回父坐标，按实际绘制次序重放到本组之前，不让后续内容进入背板。 */
private fun DrawScope.drawBackdropPrefix(
    page: ReaderPage, step: ReaderPaintStep.Group, paint: ReaderPagePaint?,
) {
    fun drawParent(scope: DrawScope) {
        val parent = step.group.parentId?.let(page.paintPlan::group)
        val owner = parent?.group
        if (parent == null) {
            val rect = Rect(0f, 0f, page.viewportWidth.toFloat(), page.viewportHeight.toFloat())
            paint?.let { scope.drawRect(it.palette.background, rect.topLeft, rect.size) }
            scope.drawAuthorPageBackground(page, rect, paint?.fixedBackgroundViewport)
        } else if (owner != null && owner.opacity >= 1f && owner.filters.isEmpty() &&
            owner.backdropFilters.isEmpty() && owner.clipPath == null
        ) {
            scope.drawBackdropPrefix(page, parent, paint)
        }
        scope.drawReaderGroupContent(page, paint, parent, pass = PageDrawPass(stop = step))
    }
    val matrix = step.matrix
    if (matrix == null) drawParent(this) else {
        val inverse = Matrix(matrix.values.copyOf()).apply { invert() }
        withTransform({ transform(inverse) }) { drawParent(this) }
    }
}

private fun DrawScope.drawReaderBackdropFilter(
    page: ReaderPage, step: ReaderPaintStep.Group, paint: ReaderPagePaint?,
) {
    val group = step.group
    if (group.backdropFilters.isEmpty()) return
    val bounds = group.borderBox
    if (bounds.width <= 0f || bounds.height <= 0f) return
    clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom) {
        val drawFiltered: DrawScope.() -> Unit = { drawReaderFilterChain(group.backdropFilters, bounds) {
            drawBackdropPrefix(page, step, paint)
        } }
        val shape = step.backdropShape
        if (shape == null) drawFiltered() else {
            // 先滤镜后裁角，避免模糊从被圆角提前清空的透明像素取样。
            drawIntoCanvas { it.saveLayer(bounds, Paint()) }
            try {
                drawFiltered()
                clipPath(shape, ClipOp.Difference) {
                    drawRect(Color.Transparent, bounds.topLeft, bounds.size, blendMode = BlendMode.Clear)
                }
            } finally {
                drawIntoCanvas { it.restore() }
            }
        }
    }
}

private fun DrawScope.drawReaderVerticalGlyph(
    glyph: ReaderVerticalGlyph, paint: ReaderPagePaint?, preserveExplicit: Boolean, inkBlend: BlendMode = BlendMode.SrcOver,
) {
    val layout = paint?.layoutFor(glyph.layout) ?: glyph.layout
    drawReaderVerticalDecoration(glyph, paint?.palette, preserveExplicit)
    withTransform({
        translate(glyph.origin.x, glyph.origin.y)
        rotate(glyph.rotationDegrees, pivot = Offset.Zero)
        scale(glyph.scale, glyph.scale, pivot = Offset.Zero)
    }) { withTextStyleCache { drawText(layout, topLeft = Offset.Zero, blendMode = inkBlend) } }
    if (glyph.emphasis != null) drawReaderVerticalEmphasis(glyph, paint)
}

private fun DrawScope.drawReaderVerticalDecoration(
    glyph: ReaderVerticalGlyph, palette: ReaderPaintPalette?, preserveExplicit: Boolean,
) {
    val source = glyph.decorationSource ?: return
    val lines = source.lines
    val rect = glyph.rect
    if (rect.height <= 0f) return
    val color = source.color?.let { Color(it.toInt()) }
        ?: palette?.textColorOverride(source.rootPaint, preserveExplicit) ?: Color(source.runColor.toInt())
    val stroke = maxOf(1f, floor(glyph.decorationFontSize / 10f))
    if (CssTextDecorationLine.Underline in lines) {
        val x = rect.left + rect.width * .13f
        drawLine(color, Offset(x, rect.top), Offset(x, rect.bottom), strokeWidth = stroke)
    }
    if (CssTextDecorationLine.LineThrough in lines) {
        drawLine(color, Offset(rect.center.x, rect.top), Offset(rect.center.x, rect.bottom), strokeWidth = stroke)
    }
    if (CssTextDecorationLine.Overline in lines) {
        val x = rect.left + rect.width * .87f
        drawLine(color, Offset(x, rect.top), Offset(x, rect.bottom), strokeWidth = stroke)
    }
}

// 保留双精度直到四条纸面边界分别落到画布，避免先舍入宽度再平分余量。
private fun ReaderFullPageImagePaint.destination(bitmap: ImageBitmap, bounds: Rect): Rect {
    if (fill) return bounds
    val imageWidth = standaloneSize?.width ?: bitmap.width
    val imageHeight = standaloneSize?.height ?: bitmap.height
    val sx = bounds.width.toDouble() / imageWidth
    val sy = bounds.height.toDouble() / imageHeight
    val scale = when {
        floating -> minOf(sx, sy) * FLOATING_COVER_SCALE
        contain -> minOf(sx, sy)
        else -> maxOf(sx, sy)
    }
    val width = imageWidth * scale
    val height = imageHeight * scale
    val left = when (horizontalAlignment) {
        FullPageImageAlignment.Left -> bounds.left.toDouble()
        FullPageImageAlignment.Center -> bounds.left + (bounds.width - width) / 2
        FullPageImageAlignment.Right -> bounds.right - width
    }
    val top = bounds.top + (bounds.height - height) / 2
    return Rect(left.toFloat(), top.toFloat(), (left + width).toFloat(), (top + height).toFloat())
}

/** 预览与整纸绘制共用同一目标矩形，裁剪仍由各自的画布负责。 */
internal fun ReaderImage.bitmapDestination(bitmap: ImageBitmap, paperBounds: Rect?): Rect {
    if (paperBounds != null && fullPagePaint != null) return fullPagePaint.destination(bitmap, paperBounds)
    val fit = imageFit ?: return contentRect
    val box = contentRect
    val size = fit.objectFit.sizeIn(box, fit.intrinsicSize ?: Size(bitmap.width.toFloat(), bitmap.height.toFloat()))
    val left = box.left + fit.objectPosition.x.resolve(box.width - size.width)
    val top = box.top + fit.objectPosition.y.resolve(box.height - size.height)
    return Rect(left, top, left + size.width, top + size.height)
}

/** 解码整张位图，采样按裁剪前的目标宽度计算，避免 contain 多解码或 cover 放大低清像素。 */
internal val ReaderImage.samplingWidth: Float get() {
    val fit = imageFit ?: return contentRect.width
    val intrinsic = fit.intrinsicSize ?: return contentRect.width
    return fit.objectFit.sizeIn(contentRect, intrinsic).width
}

private fun DrawScope.drawReaderFullPageImage(image: ReaderImage, bounds: Rect, paint: ReaderPagePaint?) {
    clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom) {
        if (paint?.decorations?.image?.invoke(this, image, bounds) == true) return@clipRect
        val bitmap = image.bitmap ?: return@clipRect
        val destination = image.bitmapDestination(bitmap, bounds)
        val cover = image.cover
        if (cover == null) drawPageBitmap(bitmap, destination)
        else cover.draw(this, bitmap, bounds, destination, paint?.palette?.background ?: Color.White)
    }
}

internal fun DrawScope.drawPageBitmap(bitmap: ImageBitmap, destination: Rect) {
    if (drawFilteredImage(bitmap, destination)) return
    withTransform({
        translate(destination.left, destination.top)
        scale(destination.width / bitmap.width, destination.height / bitmap.height, pivot = Offset.Zero)
    }) { drawImage(bitmap, filterQuality = FilterQuality.Medium) }
}

/** 平台未接管时沿用原有缩放、裁剪和过滤。 */
internal expect fun DrawScope.drawSampledImage(bitmap: ImageBitmap, rect: Rect): Boolean

/** 图片在行内盒、表格和浮动定位后，绘制与命中按同一内容框解算圆角。 */
internal fun ReaderImage.contentCorners(clip: ReaderBlockImageClip?): RoundRect? {
    val box = clip?.roundedBox ?: imageFit?.roundedBox ?: return null
    val rect = contentRect
    val inner = box.innerShape(box.outerForImage(rect), rect)
    return inner.radius?.insetRoundRect(rect, rect, inner.starts, inner.ends)
}

private fun DrawScope.drawReaderImage(image: ReaderImage, paint: ReaderPagePaint?, clip: ReaderBlockImageClip? = null) {
    val corners = image.contentCorners(clip) ?: return drawImageContent(image, paint, clip)
    clipPath(Path().apply { addRoundRect(corners) }) { drawImageContent(image, paint, clip) }
}

private fun DrawScope.drawImageContent(image: ReaderImage, paint: ReaderPagePaint?, clip: ReaderBlockImageClip?) {
    val rect = image.contentRect
    image.imageFit?.icon?.let { return drawSvgPathIcon(it, rect) }
    val renderer = paint?.decorations?.image
    if (renderer != null) {
        var handled = false
        clipRect(rect.left, rect.top, rect.right, rect.bottom) { handled = renderer(image, rect) }
        if (handled) return
    }
    val preview = paint == null
    val bitmap = image.bitmap
    if (bitmap == null) {
        // 正式纸面仅保留排版位置，缺失的位图不遮挡纸色和作者背景。
        if (preview && image.drawMissingPlaceholder) drawRect(Color(0x18000000), rect.topLeft, rect.size)
        return
    }
    if (image.isInline && image.imageFit == null && drawSampledImage(bitmap, rect)) return
    val target = image.bitmapDestination(bitmap, null)
    val clipped = image.imageFit != null && (target.left < rect.left - .01f || target.top < rect.top - .01f ||
        target.right > rect.right + .01f || target.bottom > rect.bottom + .01f)
    fun tile(quality: FilterQuality) {
        val draw = {
            withTransform({
                translate(target.left, target.top)
                scale(target.width / bitmap.width, target.height / bitmap.height, pivot = Offset.Zero)
            }) { drawImage(bitmap, filterQuality = quality) }
        }
        if (clipped) clipRect(rect.left, rect.top, rect.right, rect.bottom) { draw() } else draw()
    }
    if (clip == null || preview) return tile(FilterQuality.Low)
    if (clip.clipEdges.any) return tile(FilterQuality.Medium)
    // 普通块图按无重复背景绘制，分片、背景层和内容盒的边缘覆盖分别参与合成。
    val bottom = rect.bottom + clip.insetBottom
    clipRect(top = rect.top - clip.leading, bottom = bottom) {
        clipRect(top = rect.top - clip.insetTop, bottom = bottom) {
            clipRect(top = rect.top, bottom = rect.bottom) { tile(FilterQuality.Medium) }
        }
    }
}

private fun CssObjectFit.sizeIn(box: Rect, intrinsic: Size): Size {
    if (box.isEmpty || intrinsic.width <= 0f || intrinsic.height <= 0f) return box.size
    val scale = when (this) {
        CssObjectFit.Contain -> minOf(box.width / intrinsic.width, box.height / intrinsic.height)
        CssObjectFit.Cover -> maxOf(box.width / intrinsic.width, box.height / intrinsic.height)
        CssObjectFit.None -> return intrinsic
        CssObjectFit.ScaleDown -> minOf(1f, minOf(box.width / intrinsic.width, box.height / intrinsic.height))
        CssObjectFit.Fill -> return box.size
    }
    return intrinsic * scale
}

internal expect fun DrawScope.drawFilteredImage(bitmap: ImageBitmap, rect: Rect): Boolean
