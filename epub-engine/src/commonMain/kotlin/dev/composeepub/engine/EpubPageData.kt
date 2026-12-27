package dev.composeepub.engine

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextLayoutResult
import dev.composeepub.demo.css.CssBorderSide
import dev.composeepub.demo.layout.ReaderBackground
import dev.composeepub.demo.layout.ReaderBorder
import dev.composeepub.demo.layout.ReaderDecorationOverrides
import dev.composeepub.demo.layout.ReaderImage
import dev.composeepub.demo.layout.ReaderInlineBox
import dev.composeepub.demo.layout.ReaderPagePaint
import dev.composeepub.demo.layout.ReaderPaintPalette
import dev.composeepub.demo.layout.ReaderRuby
import dev.composeepub.demo.layout.ReaderTableCell
import dev.composeepub.demo.layout.ReaderTextSlice
import dev.composeepub.demo.layout.bitmapDestination
import dev.composeepub.demo.layout.drawBoxOutline
import dev.composeepub.demo.layout.drawReaderBackground
import dev.composeepub.demo.layout.drawReaderBorder
import dev.composeepub.demo.layout.drawReaderTextInk
import dev.composeepub.demo.layout.paintRect
import dev.composeepub.demo.layout.prepareReaderPagePaint
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.positionLines
import dev.composeepub.demo.ui.drawPaperContent
import dev.composeepub.demo.ui.drawPaperPage

/** 当前排版的只读绘制数据，随页面使用。表格来源行只用于定位，文字绘制带已包含表格。 */
class EpubPageData internal constructor(private val page: EpubPage, private val index: ChapterCfiIndex?) {
    val chapterIndex: Int get() = page.spineIndex
    val chapterPath: String get() = page.chapterPath
    val width: Int get() = page.viewportWidth
    val height: Int get() = page.viewportHeight
    val firstOffset: Int get() = page.firstOffset
    val endOffset: Int get() = page.endOffset
    val sourceText: String get() = page.sourceText
    val firstCfi: String? get() = page.firstCfi
    val endCfi: String? get() = page.endCfi
    val lines: List<EpubLine> by lazy { page.lines.map(::EpubLine) }
    /** 与命中共用来源，包含续格和重复表头在当前页的可见部分。 */
    val tableLines: List<EpubLine> by lazy { page.positionLines().drop(page.lines.size).map(::EpubLine) }
    val tableCells: List<EpubTableCell> by lazy { page.tableFlowLines.flatMap { it.cells }.map(::EpubTableCell) }
    val galleries: List<EpubGallery> by lazy { page.galleries.map(::EpubGallery) }

    val images: List<EpubPageImage> by lazy { page.images.map(::EpubPageImage) }
    val inlineBoxes: List<EpubInlineBox> by lazy { page.inlineBoxes.map(::EpubInlineBox) }
    val textSlices: List<EpubTextSlice> by lazy { page.textSlices.map(::EpubTextSlice) }
    val rubies: List<EpubRuby> by lazy { page.rubies.map(::EpubRuby) }
    val authorBackground: Color? get() = page.authorPageBackground
    val backgrounds: List<EpubBackground> by lazy { page.backgrounds.map(::EpubBackground) }
    val borders: List<EpubBorder> by lazy { page.borders.map(::EpubBorder) }

    /** 为翻页预览选帧。绘制时使用返回值准备配色，原始页面及阅读进度保持不变。 */
    fun withGalleryFrame(galleryIndex: Int, frameIndex: Int): EpubPageData =
        EpubPageData(page.selectGalleryFrame(galleryIndex, frameIndex), index)

    /** 按绘制顺序取得指定图集当前帧的排版分片。帧内内容不会重复列入外层的文字和图片列表。 */
    fun galleryPages(galleryIndex: Int): List<EpubGalleryPage> {
        val gallery = page.galleries.getOrNull(galleryIndex) ?: throw IllegalArgumentException("画廊下标越界")
        val frame = gallery.visibleFrame ?: return emptyList()
        return frame.pages.mapIndexed { i, child ->
            EpubGalleryPage(page, gallery, frame.pageTops[i], EpubPageData(child, index))
        }
    }

    /** 章内 UTF-16 偏移 [start, end) 在本次排版中的可见矩形，使用正文局部 CSS 像素。 */
    fun boundsForRange(start: Int, end: Int): List<Rect> = page.boundsForRange(start, end)

    /** 只查询这份排版快照，其他章节和不可见范围返回空列表。预览页仅在回调内使用。 */
    fun boundsForRange(range: EpubSourceRange): List<Rect> = page.sourceBounds(index, range)

    /** 仅配色变化时复用原有分页，页面或配色改变时重新准备。 */
    fun preparePaint(palette: EpubPalette): EpubPagePaint {
        val colors = ReaderPaintPalette(palette.background, palette.text, palette.inkMode)
        return EpubPagePaint(page, palette, prepareReaderPagePaint(page, colors))
    }
}

data class EpubPalette(val background: Color, val text: Color, val inkMode: Boolean = false)

/** 配色结果与生成它的页面绑定。请勿在关书后保留排版、图片或绘制对象。 */
class EpubPagePaint internal constructor(
    private val page: EpubPage,
    val palette: EpubPalette,
    private val paint: ReaderPagePaint,
) {
    fun layoutFor(original: TextLayoutResult): TextLayoutResult = paint.layoutFor(original)

    /**
     * 复用本页排版与配色，返回使用这组装饰回调的新绘制对象。原对象不变。
     * 回调处于作者的叠放顺序、祖先裁剪与变换中，参数使用当前绘制范围（含出血）。
     * 返回 true 表示已接管此项，false 继续默认绘制。未提供的回调沿用引擎绘制。
     * 仅在回调期间使用当前画布，勿保存引用。整纸底色和根背景由引擎单独处理。
     */
    fun withDecorations(
        background: (DrawScope.(EpubBackground) -> Boolean)? = null,
        border: (DrawScope.(EpubBorder) -> Boolean)? = null,
        outline: (DrawScope.(EpubBackground) -> Boolean)? = null,
    ): EpubPagePaint {
        val overrides = ReaderDecorationOverrides(
            background?.let { draw -> { draw(EpubBackground(it)) } },
            border?.let { draw -> { draw(EpubBorder(it)) } },
            outline?.let { draw -> { draw(EpubBackground(it)) } },
            paint.decorations?.image,
        )
        return EpubPagePaint(page, palette, paint.withDecorations(overrides))
    }

    /**
     * 在原叠放位置接管正文图片、当前图集帧的图片和整页图，保留配色与装饰回调。
     * 画布已按图片内容框或整页纸面裁剪。[renderer] 的 bounds 为此范围，使用当前局部 CSS 像素。
     * 缺图时也会调用。返回 true 跳过默认绘制，返回 false 接着绘制原图。
     * 仅在回调期间使用画布。再次调用会在新对象上替换图片回调。
     */
    fun withImageRenderer(renderer: DrawScope.(image: EpubPageImage, bounds: Rect) -> Boolean): EpubPagePaint {
        val current = paint.decorations
        // 同一页的动画帧共用图片描述和原文路径副本。
        val images = mutableMapOf<ReaderImage, EpubPageImage>()
        val overrides = ReaderDecorationOverrides(current?.background, current?.border, current?.outline) { image, bounds ->
            renderer(images.getOrPut(image) { EpubPageImage(image) }, bounds)
        }
        return EpubPagePaint(page, palette, paint.withDecorations(overrides))
    }

    /**
     * 按本页 [EpubPageData.textSlices] 下标，在正文局部 CSS 像素坐标中绘制一个横排文字带。
     * 包含配色、阴影、装饰线和栅格微调，裁剪到该带与正文视口的交集。下标越界时抛出 [IllegalArgumentException]。
     * 纸色、祖先变换和分组由宿主处理。独立注音、竖排字形、列表标记等需另绘或使用整纸入口。
     */
    fun drawTextSlice(scope: DrawScope, index: Int) {
        val slice = page.textSlices.getOrNull(index) ?: throw IllegalArgumentException("文字带下标越界")
        val top = maxOf(0f, slice.top)
        val bottom = minOf(page.viewportHeight.toFloat(), slice.bottom)
        if (top >= bottom) return
        scope.clipRect(0f, top, page.viewportWidth.toFloat(), bottom) {
            drawReaderTextInk(slice, paint, BlendMode.SrcOver, clipped = true)
        }
    }

    /** 沿用阅读组件整纸绘制。inset 使用画布物理像素，高亮使用正文局部 CSS 像素。 */
    fun draw(scope: DrawScope, inset: Offset = Offset.Zero, highlights: List<Rect> = emptyList()) =
        scope.drawPaperPage(page, 0f, inset, paint, highlights)

    /**
     * 绘制连续滚动切片，并按当前可见视口定位书内 `background-attachment: fixed`。
     * [viewport] 与切片正文使用同一 CSS 坐标系，滚动时应随切片位置更新。
     */
    fun drawInViewport(
        scope: DrawScope,
        viewport: Rect,
        inset: Offset = Offset.Zero,
        highlights: List<Rect> = emptyList(),
    ) {
        val viewportPaint = paint.withFixedBackgroundViewport(viewport) ?: paint
        scope.drawPaperPage(page, 0f, inset, viewportPaint, highlights)
    }

    /** 使用宿主指定的高亮色和透明度。改变高亮无需重新排版或准备配色。 */
    fun draw(scope: DrawScope, inset: Offset, highlights: List<Rect>, highlightColor: Color) =
        scope.drawPaperContent(page, inset, paint, highlights, highlightColor)
}

class EpubTableCell internal constructor(cell: ReaderTableCell) {
    val sourcePath: List<Int> = cell.sourcePath.toList()
    val rect: Rect = cell.rect
    val order: Int = cell.order
}

/** 位图由引擎持有，缺图时为空。整页出血时最终绘制范围还取决于纸张尺寸。 */
class EpubPageImage internal constructor(private val image: ReaderImage) {
    val anchorOffset: Int = image.anchorOffset
    val sourcePath: List<Int>? = image.domPath?.toList()
    val cfi: String? = image.cfi
    val resourcePath: String? = image.resourcePath
    val rect: Rect = image.rect
    val contentRect: Rect = image.contentRect
    val bitmap: ImageBitmap? = image.bitmap
    val inline: Boolean = image.isInline
    val fullPage: Boolean = image.fullPagePaint != null
    val drawMissingPlaceholder: Boolean = image.drawMissingPlaceholder
    val paintOrder: Int = image.paintOrder

    /**
     * 裁剪前的位图目标矩形，使用正文 CSS 像素，缺图时返回 null。
     * 普通图按 [contentRect] 裁剪。整页图传 [paperBounds] 时按该纸面适配并裁剪，省略时沿用预览布局。
     */
    fun bitmapDestination(paperBounds: Rect? = null): Rect? =
        bitmap?.let { image.bitmapDestination(it, paperBounds) }
}

class EpubInlineBox internal constructor(box: ReaderInlineBox) {
    val anchorOffset: Int = box.anchorOffset
    val sourcePath: List<Int>? = box.domPath?.toList()
    val cfi: String? = box.cfi
    val rect: Rect = box.rect
    val hasContent: Boolean = box.hasContent
}

/** 文字绘制带。栅格微调不改变命中原点。 */
class EpubTextSlice internal constructor(private val slice: ReaderTextSlice) {
    val layout: TextLayoutResult = slice.layout
    val origin: Offset = slice.origin
    val top: Float = slice.top
    val bottom: Float = slice.bottom
    /** 1 倍画布下的纵向微调，单位为 CSS 像素。 */
    val paintShiftY: Float = slice.paintShiftYAt(1f)
    val paintOrder: Int = slice.paintOrder

    /** 自绘原生文字时加到 origin.y。传入画布密度，返回 CSS 像素。drawTextSlice 已自动应用。 */
    fun paintShiftYAt(density: Float): Float {
        require(density.isFinite() && density > 0f) { "画布密度必须为正有限值" }
        return slice.paintShiftYAt(density)
    }
}

class EpubRuby internal constructor(ruby: ReaderRuby) {
    val layout: TextLayoutResult = ruby.layout
    val origin: Offset = ruby.origin
    val baseStart: Int = ruby.baseStart
    val baseEnd: Int = ruby.baseEnd
    val lineIndex: Int = ruby.lineIndex
}

class EpubBackground internal constructor(private val background: ReaderBackground) {
    val rect: Rect = background.rect
    val color: Color? = background.color
    val hasGradient: Boolean = background.gradient != null
    val hasImage: Boolean = background.image != null
    val tableCell: Boolean = background.tableCell
    val paintOrder: Int = background.paintOrder

    /** 自绘时按画布密度对齐后的背景范围。使用正文局部 CSS 像素，不含出血和祖先变换。 */
    fun paintRectAt(density: Float): Rect {
        require(density.isFinite() && density > 0f) { "画布密度必须为正有限值" }
        return background.paintRect(density)
    }

    /** 在正文局部坐标中单独绘制本盒的底色、背景层和阴影。祖先变换、组裁剪和合成由宿主管理。 */
    fun draw(scope: DrawScope) = scope.drawReaderBackground(background)

    /** 轮廓位于本盒内容上方，独立于背景和边框。 */
    fun drawOutline(scope: DrawScope) = scope.drawBoxOutline(background)
}

enum class EpubBorderStyle { None, Hidden, Solid, Double, Dotted, Dashed, Groove, Ridge, Inset, Outset }

class EpubBorderSide internal constructor(side: CssBorderSide) {
    val width: Float = side.effectiveWidth
    val style: EpubBorderStyle = EpubBorderStyle.valueOf(side.style.name)
    val color: Color? = side.color?.let { Color(it.toInt()) }
}

class EpubBorder internal constructor(private val border: ReaderBorder) {
    val top: EpubBorderSide = EpubBorderSide(border.sides.top)
    val right: EpubBorderSide = EpubBorderSide(border.sides.right)
    val bottom: EpubBorderSide = EpubBorderSide(border.sides.bottom)
    val left: EpubBorderSide = EpubBorderSide(border.sides.left)
    val rect: Rect = border.rect
    val starts: Boolean = border.starts
    val ends: Boolean = border.ends
    val tableCell: Boolean = border.tableCell
    val paintOrder: Int = border.paintOrder

    /** 按作者样式和当前分页分片绘制本盒边框，包含边框图片。 */
    fun draw(scope: DrawScope) = scope.drawReaderBorder(border, BlendMode.SrcOver)
}
