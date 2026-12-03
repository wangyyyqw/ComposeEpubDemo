package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.position.ChapterPageBounds

/** 只随本次成功搜索导航存活的页内几何；不保存 DOM，也不进入书签或标注存储。 */
internal data class ReaderSearchHighlight(
    val chapterIndex: Int,
    val navigationVersion: Int,
    val pages: List<ChapterPageBounds>,
) {
    fun rectsForPage(pageIndex: Int): List<Rect> = pages.firstOrNull { it.pageIndex == pageIndex }?.rects.orEmpty()
}
