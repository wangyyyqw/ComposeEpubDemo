package dev.composeepub.demo.ui

import dev.composeepub.demo.layout.ScrollPageSegment

/** 连续滚动窗口中的一个已发布分页片段。分页结果仍由 [segment.content] 持有。 */
internal data class ReaderScrollPage(
    val chapterIndex: Int,
    val pageIndex: Int,
    val segment: ScrollPageSegment,
)

/** 供滚动宿主消费的一次程序化恢复位置；[navigationVersion] 用于丢弃旧目标。 */
internal data class ReaderScrollViewport(
    val chapterIndex: Int,
    val pageIndex: Int,
    val offset: Float,
    val navigationVersion: Int,
)
