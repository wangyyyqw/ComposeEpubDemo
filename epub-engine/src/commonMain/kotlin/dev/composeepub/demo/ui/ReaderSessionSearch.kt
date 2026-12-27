package dev.composeepub.demo.ui

import dev.composeepub.demo.css.ChapterStyleOptions
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.CssViewport
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.decodeEpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.search.ChapterSearchText
import dev.composeepub.demo.search.ReaderSearchHit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 会话搜索职责：复用只读章节、扫描原文并在导航前重验每个命中来源。 */
internal class ReaderSessionSearch(
    private val book: EpubBook,
    private val contentCache: ReaderContentCache,
    private val prepareDisplayChapter: (EpubChapter, ChapterStyleOptions, () -> Unit) -> PreparedChapter,
) {
    suspend fun searchChapter(index: Int, query: String): List<ReaderSearchHit> = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        context.ensureActive()
        val chapter = loadChapter(index) { context.ensureActive() }
        val markup = checkNotNull(book.readResource(chapter.path)) { "无法读取搜索章节" }.decodeEpubText()
        val title = book.chapters[index].title ?: "第 ${index + 1} 章"
        ChapterSearchText(chapter, markup).find(query, index, title) { context.ensureActive() }
    }

    suspend fun resolveSearchHit(
        hit: ReaderSearchHit, readerStyle: CssReaderStyle?, viewport: CssViewport?,
    ): String? = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        context.ensureActive()
        if (hit.chapterIndex !in book.chapters.indices) return@withContext null
        val chapter = loadChapter(hit.chapterIndex) { context.ensureActive() }
        val markup = book.readResource(chapter.path)?.decodeEpubText() ?: return@withContext null
        val sources = ChapterSearchText(chapter, markup).verifiedSources(hit) ?: return@withContext null
        val prepared = prepareDisplayChapter(chapter, ChapterStyleOptions(readerStyle, viewport)) { context.ensureActive() }
        val cfi = ChapterCfiIndex(chapter)
        val transparent = transparentTextPaths(prepared.styled.root)
        if (!sources.all { range ->
                context.ensureActive()
                range.start.sourcePath !in transparent &&
                    cfi.pointAt(range.start.sourcePath, range.start.offset)?.let { start ->
                        cfi.pointAt(range.end.sourcePath, range.end.offset)?.let { end ->
                            cfi.resolve(start) == range.start && cfi.resolve(end, preferPrevious = true) == range.end &&
                                prepared.coordinates.ratioForCfi(start) != null && prepared.coordinates.ratioForCfi(end) != null
                        }
                    } == true
            }) return@withContext null
        context.ensureActive()
        sources.first().start.let { cfi.pointAt(it.sourcePath, it.offset) }
    }

    private suspend fun loadChapter(index: Int, checkCancellation: () -> Unit): EpubChapter {
        val path = book.chapters[index].path
        return contentCache.chapterOrLoad(index, path) {
            book.loadChapterWithCancellation(index, checkCancellation)
        }
    }
}

/** 采用每个文本节点最终计算色；透明祖先下显式恢复可见色的后代仍可定位。 */
private fun transparentTextPaths(root: StyledElement): Set<List<Int>> = buildSet {
    fun collect(node: StyledElement) {
        for (child in node.children) when (child) {
            is StyledText -> if (node.style.color?.shr(24) == 0u) child.sourcePath?.let(::add)
            is StyledElement -> collect(child)
        }
    }
    collect(root)
}
