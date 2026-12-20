package dev.composeepub.engine

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.layout.ReaderGallery
import dev.composeepub.demo.layout.ReaderGalleryFrame
import dev.composeepub.demo.layout.withImages
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.mapFrameRect
import dev.composeepub.demo.position.visualBounds

/** 多看画廊的正文坐标与可见帧。宿主可在底部预留区域绘制帧指示器。 */
class EpubGallery internal constructor(gallery: ReaderGallery) {
    val sourcePath: List<Int> = gallery.sourcePath.toList()
    val firstCfi: String? = gallery.firstCfi
    val rect: Rect = gallery.rect
    val indicatorHeight: Float = gallery.indicatorExtent
    val selectedFrameIndex: Int = gallery.selectedFrameIndex
    /** 仅在同一绘制组内比较，祖先的层级与合成仍由整页绘制处理。 */
    val paintOrder: Int = gallery.paintOrder
    val frames: List<EpubGalleryFrame> by lazy { gallery.frames.map(::EpubGalleryFrame) }
}

/** 当前帧中的一个排版分片。坐标使用 CSS 像素，原文偏移仍相对整章。 */
class EpubGalleryPage internal constructor(
    private val parent: EpubPage,
    private val gallery: ReaderGallery,
    private val pageTop: Float,
    val data: EpubPageData,
) {
    /** 祖先变换前的图集内容框。先裁剪到此框，再平移到 [origin]，以原点为中心缩放 [scale]。 */
    val clip: Rect = gallery.contentClip
    val origin: Offset = gallery.mapFrameRect(Rect.Zero, pageTop).topLeft
    val scale: Float = gallery.scale

    /** 将分片局部矩形映射到上级页面，计入图集及祖先的变换和裁剪。裁剪后为空时返回空值。 */
    fun boundsInPage(rect: Rect): Rect? {
        val local = gallery.mapFrameRect(rect, pageTop).intersect(clip)
        if (local.isEmpty) return null
        val viewport = Rect(0f, 0f, parent.viewportWidth.toFloat(), parent.viewportHeight.toFloat())
        return parent.visualBounds(local, gallery.paintGroupId).intersect(viewport).takeUnless(Rect::isEmpty)
    }
}

/** 帧按原文顺序排列，空帧已略过。主图路径为空时仍可展示文字帧。 */
class EpubGalleryFrame internal constructor(frame: ReaderGalleryFrame) {
    val sourcePath: List<Int> = frame.sourcePath.toList()
    /** 优先返回帧内第一张有资源路径的正文图，缺省时回退到无文字元素的背景图。 */
    val imageResourcePath: String? = frame.imageResourcePath
    val sourceText: String by lazy { frame.pages.joinToString("") { it.sourceText } }
}

/** 原始分页或滚动片段的图集，按原文顺序排列。 */
fun EpubPage.galleryItems(): List<EpubGallery> = galleries.map(::EpubGallery)

/** 对当前会话正在展示的选帧页执行精确命中，坐标相对正文区域。 */
fun EpubSession.hitTestGalleryPage(page: EpubPage, point: Offset): EpubPageHit? =
    sourceIndex(page.spineIndex)?.let { page.hitTest(point, it) }

/** 返回选中指定帧的页面，不改变原始页面和阅读进度。 */
fun EpubPage.selectGalleryFrame(galleryIndex: Int, frameIndex: Int): EpubPage {
    val gallery = galleries.getOrNull(galleryIndex) ?: throw IllegalArgumentException("画廊下标越界")
    require(frameIndex in gallery.frames.indices) { "画廊帧下标越界" }
    if (gallery.selectedFrameIndex == frameIndex) return this
    val selected = galleries.toMutableList()
    selected[galleryIndex] = gallery.copy(selectedFrameIndex = frameIndex)
    return withImages(images, selected)
}
