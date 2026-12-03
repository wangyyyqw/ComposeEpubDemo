package dev.composeepub.demo.navigation

import dev.composeepub.demo.epub.EpubDocumentTarget

/** 导航意图独立于分页；章号是 EpubBook.chapters 的下标，比例是 0～1。 */
sealed interface ReaderNavigationTarget {
    data class Chapter(val chapterIndex: Int) : ReaderNavigationTarget
    data class Cfi(val cfi: String) : ReaderNavigationTarget
    data class Document(val target: EpubDocumentTarget) : ReaderNavigationTarget
    data class Progress(val percent: Double) : ReaderNavigationTarget
}

/** 失败只描述本次跳转，当前已提交的页面和持久位置仍可阅读。 */
sealed interface ReaderNavigationState {
    data object Idle : ReaderNavigationState
    data class Loading(val target: ReaderNavigationTarget) : ReaderNavigationState
    data class Failed(val target: ReaderNavigationTarget) : ReaderNavigationState
}
