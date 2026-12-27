package dev.composeepub.demo.ui

import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.navigation.ReaderNavigationTarget

internal data class NavigationRequest(
    val target: ReaderNavigationTarget,
    val chapterIndex: Int,
    val ratio: Double? = null,
)

internal fun resolveNavigationRequest(book: EpubBook, target: ReaderNavigationTarget): NavigationRequest? {
    val ratio = (target as? ReaderNavigationTarget.Progress)?.let { book.progressIndex.locate(it.percent) }
    val index = when (target) {
        is ReaderNavigationTarget.Chapter -> target.chapterIndex
        is ReaderNavigationTarget.Cfi -> book.chapterIndexForCfi(target.cfi)
        is ReaderNavigationTarget.Document -> target.target.chapterIndex.takeIf {
            book.chapters.getOrNull(it)?.path == target.target.path
        }
        is ReaderNavigationTarget.Progress -> ratio?.chapterIndex
    } ?: return null
    return NavigationRequest(target, index, ratio?.chapterRatio).takeIf { index in book.chapters.indices }
}

internal fun NavigationRequest.resolveCfi(result: ChapterPages.Ready): String? =
    when (val destination = target) {
        is ReaderNavigationTarget.Chapter -> result.coordinates.cfiForRatio(0.0) ?: result.index.cfiForPage(0)
        is ReaderNavigationTarget.Cfi -> destination.cfi.takeIf { result.pageForCfi(it) != null }
            ?.let(result.coordinates::cfiForFragment)
        is ReaderNavigationTarget.Document -> result.coordinates.cfiForFragment(destination.target.fragment)
        is ReaderNavigationTarget.Progress -> result.coordinates.cfiForRatio(checkNotNull(ratio)) ?: result.index.cfiForPage(0)
    }

/** 仅相邻的显式章导航可越过空章；后续目标继续沿原章方向移动。 */
internal fun NavigationRequest.continuationAfterEmptyChapter(
    currentChapter: Int,
    chapterCount: Int,
): NavigationRequest? {
    val requestedChapter = (target as? ReaderNavigationTarget.Chapter)?.chapterIndex ?: return null
    val direction = requestedChapter - currentChapter
    if (direction != 1 && direction != -1) return null
    val next = chapterIndex + direction
    return copy(chapterIndex = next).takeIf { next in 0 until chapterCount }
}
