package dev.composeepub.engine

import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.layout.ReaderGallery
import dev.composeepub.demo.layout.ReaderGalleryFrame
import dev.composeepub.demo.layout.withImages

/** 多看画廊的正文坐标与可见帧。宿主可在底部预留区域绘制帧指示器。 */
class EpubGallery internal constructor(gallery: ReaderGallery) {
    val sourcePath: List<Int> = gallery.sourcePath.toList()
    val firstCfi: String? = gallery.firstCfi
    val rect: Rect = gallery.rect
    val indicatorHeight: Float = gallery.indicatorExtent
    val selectedFrameIndex: Int = gallery.selectedFrameIndex
    val frames: List<EpubGalleryFrame> by lazy { gallery.frames.map(::EpubGalleryFrame) }
}

/** 帧按原文顺序排列，空帧已略过。主图路径为空时仍可展示文字帧。 */
class EpubGalleryFrame internal constructor(frame: ReaderGalleryFrame) {
    val sourcePath: List<Int> = frame.sourcePath.toList()
    /** 优先返回帧内第一张有资源路径的正文图，缺省时回退到无文字元素的背景图。 */
    val imageResourcePath: String? = frame.imageResourcePath
    val sourceText: String by lazy { frame.pages.joinToString("") { it.sourceText } }
}

internal fun EpubPage.selectGalleryFrame(galleryIndex: Int, frameIndex: Int): EpubPage {
    val gallery = galleries.getOrNull(galleryIndex) ?: throw IllegalArgumentException("画廊下标越界")
    require(frameIndex in gallery.frames.indices) { "画廊帧下标越界" }
    if (gallery.selectedFrameIndex == frameIndex) return this
    val selected = galleries.toMutableList()
    selected[galleryIndex] = gallery.copy(selectedFrameIndex = frameIndex)
    return withImages(images, selected)
}
