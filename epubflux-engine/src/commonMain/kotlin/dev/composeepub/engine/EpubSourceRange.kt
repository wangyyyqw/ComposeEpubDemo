package dev.composeepub.engine

import androidx.compose.ui.geometry.Rect
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForDocumentRange

/** 命中位置。offset 是章内排版原文偏移，nodeOffset 是节点内偏移，均按 UTF-16 计。元素没有节点内偏移。 */
class EpubSourceHit internal constructor(hit: EpubPageHit) {
    val offset: Int = hit.offset
    val nodeOffset: Int? = hit.point.offset
    val sourcePath: List<Int> = hit.point.sourcePath.toList()
    val cfi: String? = hit.cfi
    val rect: Rect = hit.rect
}

/** 同章、左闭右开的原文范围。持久化 [cfi] 即可，重排后重新获取矩形。 */
class EpubSourceRange internal constructor(val cfi: String, val startCfi: String, val endCfi: String)

internal fun ChapterCfiIndex.sourceRange(cfi: String): EpubSourceRange? {
    val range = resolveRange(cfi) ?: return null
    val start = pointAt(range.start.sourcePath, range.start.offset) ?: return null
    val end = pointAt(range.end.sourcePath, range.end.offset) ?: return null
    return if (start == end) null else EpubSourceRange(cfi, start, end)
}

internal fun EpubPage.sourceBounds(index: ChapterCfiIndex?, range: EpubSourceRange): List<Rect> =
    index?.resolveRange(range.cfi)?.let { boundsForDocumentRange(it) }.orEmpty()
