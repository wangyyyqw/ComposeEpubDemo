package dev.composeepub.demo.ui

import dev.composeepub.demo.concurrent.ReaderLock
import dev.composeepub.demo.css.CssAuthorStyles
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.epub.ChapterDocumentIndex
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubLink
import dev.composeepub.demo.epub.LinkedDocumentCache
import dev.composeepub.demo.position.ChapterTextCoordinates
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class ContentCacheStats(
    val chapterHits: Long,
    val chapterMisses: Long,
    val preparedHits: Long,
    val preparedMisses: Long,
    val evictions: Long,
    val parsedBytes: Long,
    val preparedBytes: Long,
)

internal data class PreparedChapter(val styled: StyledChapter, val coordinates: ChapterTextCoordinates)

/** 只保留已完成且可复用的只读章节与样式树；取消或失败的结果不进入缓存。 */
internal class ReaderContentCache(
    private val maxChapters: Int = 4,
    private val maxChapterBytes: Long = 4L * 1024 * 1024,
    private val maxPrepared: Int = 4,
    private val maxPreparedBytes: Long = 12L * 1024 * 1024,
) : LinkedDocumentCache {
    // 空下标指仅解析 DOM 的链接目标。不得当成已完成出站链接分类的正文章。
    private data class ChapterKey(val spineIndex: Int?, val path: String)
    private data class ChapterEntry(
        val chapter: EpubChapter, val bytes: Long, val domBytes: Long, val stamp: Long,
        val noteIndex: ChapterDocumentIndex? = null,
    )

    private class PreparedKey(
        val chapter: EpubChapter,
        val author: CssAuthorStyles,
        val width: Int,
        val height: Int,
        val dark: Boolean,
        val baseFontSize: Float,
        val baseLineHeight: Float?,
        val readerStyle: CssReaderStyle?,
    ) {
        // 只用常数时间取得的字段分桶。章节和作者规则按实例判等，避免遍历整棵 DOM 和选择器。
        override fun hashCode(): Int = ((chapter.spineIndex * 31 + width) * 31 + height) * 31 + dark.hashCode()

        override fun equals(other: Any?): Boolean = other is PreparedKey &&
            chapter === other.chapter && author === other.author &&
            width == other.width && height == other.height && dark == other.dark &&
            baseFontSize.toBits() == other.baseFontSize.toBits() && baseLineHeight == other.baseLineHeight &&
            readerStyle == other.readerStyle
    }

    private data class PreparedEntry(val prepared: PreparedChapter, val bytes: Long, val stamp: Long)

    private val monitor = ReaderLock()
    private val chapterLoadGate = Mutex()
    private val chapters = linkedMapOf<ChapterKey, ChapterEntry>()
    private val prepared = linkedMapOf<PreparedKey, PreparedEntry>()
    private var chapterBytes = 0L
    private var preparedBytes = 0L
    private var stamp = 0L
    private var chapterHits = 0L
    private var chapterMisses = 0L
    private var preparedHits = 0L
    private var preparedMisses = 0L
    private var evictions = 0L

    override fun linkedDocument(path: String, load: () -> EpubChapter?): EpubChapter? {
        val key = ChapterKey(null, path)
        return chapter(key) ?: load()?.also { putChapter(it, key) }
    }

    /** 配对时已有链接就直接建索引，其余注释首次点击再建。构建期间不阻塞正文缓存。 */
    override fun noteIndex(
        chapter: EpubChapter, checkCancellation: () -> Unit, links: List<EpubLink>?,
    ): ChapterDocumentIndex {
        val key = ChapterKey(null, chapter.path)
        val entry = monitor.withLock { chapters[key]?.takeIf { it.chapter === chapter } }
        entry?.noteIndex?.let { return it }
        val index = if (links == null) ChapterDocumentIndex(chapter, checkCancellation)
            else ChapterDocumentIndex(chapter, checkCancellation, links)
        if (entry == null) return index
        val extra = index.estimatedBytes
        checkCancellation()
        monitor.withLock {
            if (chapters[key] === entry && chapterBytes + extra <= maxChapterBytes) {
                chapters[key] = entry.copy(bytes = entry.bytes + extra, noteIndex = index)
                chapterBytes += extra
            }
        }
        return index
    }

    fun chapter(spineIndex: Int, path: String): EpubChapter? = chapter(ChapterKey(spineIndex, path))

    private fun chapter(key: ChapterKey): EpubChapter? = monitor.withLock {
        val found = chapters.remove(key)
        if (found == null) {
            chapterMisses++
            null
        } else {
            chapters[key] = found.copy(stamp = ++stamp)
            chapterHits++
            found.chapter
        }
    }

    fun putChapter(chapter: EpubChapter) = putChapter(chapter, ChapterKey(chapter.spineIndex, chapter.path))

    private fun putChapter(chapter: EpubChapter, key: ChapterKey) {
        val domBytes = chapter.root.estimatedCacheBytes()
        val bytes = domBytes + chapter.styleSheets.sumOf {
            64L + (it.path.length + it.text.length) * 2L
        }
        if (maxChapters <= 0 || bytes > maxChapterBytes) return
        monitor.withLock {
            if (chapters.containsKey(key)) removeChapter(key)
            chapters[key] = ChapterEntry(chapter, bytes, domBytes, ++stamp)
            chapterBytes += bytes
            while (chapters.size > maxChapters || chapterBytes > maxChapterBytes) {
                val oldest = chapters.entries.firstOrNull() ?: break
                removeChapter(oldest.key)
                evictions++
            }
        }
    }

    /** 缓存未命中时串行复查，避免分页与搜索并发解析同一章节。 */
    suspend fun chapterOrLoad(spineIndex: Int, path: String, load: () -> EpubChapter): EpubChapter {
        chapter(spineIndex, path)?.let { return it }
        return chapterLoadGate.withLock {
            chapter(spineIndex, path)?.let { return@withLock it }
            load().also(::putChapter)
        }
    }

    /** 样式键引用原章节。解析条目退出后不能留下永远无法再命中的样式。 */
    private fun removeChapter(key: ChapterKey) {
        val entry = chapters.remove(key) ?: return
        chapterBytes -= entry.bytes
        val iterator = prepared.entries.iterator()
        while (iterator.hasNext()) {
            val (style, value) = iterator.next()
            if (style.chapter !== entry.chapter) continue
            iterator.remove()
            preparedBytes -= value.bytes
            evictions++
        }
    }

    fun prepared(
        chapter: EpubChapter,
        author: CssAuthorStyles,
        width: Int,
        height: Int,
        dark: Boolean,
        baseFontSize: Float,
        baseLineHeight: Float?,
        readerStyle: CssReaderStyle?,
    ): PreparedChapter? = monitor.withLock {
        val key = PreparedKey(chapter, author, width, height, dark,
            baseFontSize, baseLineHeight, readerStyle)
        val found = prepared.remove(key)
        if (found == null) {
            preparedMisses++
            null
        } else {
            prepared[key] = found.copy(stamp = ++stamp)
            preparedHits++
            found.prepared
        }
    }

    fun putPrepared(
        chapter: EpubChapter,
        author: CssAuthorStyles,
        width: Int,
        height: Int,
        dark: Boolean,
        baseFontSize: Float,
        baseLineHeight: Float?,
        readerStyle: CssReaderStyle?,
        value: PreparedChapter,
    ) {
        val bytes = value.coordinates.estimatedBytes + estimateStyledBytes(value.styled.root)
        if (maxPrepared <= 0 || bytes > maxPreparedBytes) return
        val key = PreparedKey(chapter, author, width, height, dark,
            baseFontSize, baseLineHeight, readerStyle)
        monitor.withLock {
            if (chapters[ChapterKey(chapter.spineIndex, chapter.path)]?.chapter !== chapter) return@withLock
            prepared.remove(key)?.let { preparedBytes -= it.bytes }
            prepared[key] = PreparedEntry(value, bytes, ++stamp)
            preparedBytes += bytes
            while (prepared.size > maxPrepared || preparedBytes > maxPreparedBytes) {
                val oldest = prepared.entries.firstOrNull() ?: break
                preparedBytes -= oldest.value.bytes
                prepared.remove(oldest.key)
                evictions++
            }
        }
    }

    val estimatedBytes: Long get() = monitor.withLock { chapterBytes + preparedBytes }
    val parsedBytes: Long get() = monitor.withLock { chapterBytes }
    val styledBytes: Long get() = monitor.withLock { preparedBytes }

    val stats: ContentCacheStats get() = monitor.withLock {
        ContentCacheStats(chapterHits, chapterMisses, preparedHits, preparedMisses, evictions, chapterBytes, preparedBytes)
    }

    fun exclusiveBytes(ready: List<ChapterPages.Ready>): Pair<Long, Long> = monitor.withLock {
        val dom = chapters.values.sumOf { entry -> if (ready.any { it.chapter === entry.chapter }) entry.domBytes else 0L }
        val coordinates = prepared.values.sumOf { entry ->
            val value = entry.prepared.coordinates
            if (ready.any { it.coordinates === value }) value.estimatedBytes else 0L
        }
        (chapterBytes - dom) to (preparedBytes - coordinates)
    }

    fun evictOne(): Boolean = monitor.withLock {
        val chapterOldest = chapters.entries.firstOrNull()
        val preparedOldest = prepared.entries.firstOrNull()
        when {
            chapterOldest == null && preparedOldest == null -> false
            preparedOldest == null || chapterOldest != null && chapterOldest.value.stamp < preparedOldest.value.stamp -> {
                removeChapter(chapterOldest!!.key)
                evictions++
                true
            }
            else -> {
                preparedBytes -= preparedOldest.value.bytes
                prepared.remove(preparedOldest.key)
                evictions++
                true
            }
        }
    }

    fun clear() = monitor.withLock {
        chapters.clear()
        prepared.clear()
        chapterBytes = 0L
        preparedBytes = 0L
    }
}

private fun estimateStyledBytes(node: StyledNode): Long = when (node) {
    is StyledText -> 40L + node.text.length * 2L
    is StyledElement -> 256L + node.tag.length * 2L + node.children.size * 8L +
        node.attributes.entries.sumOf { 32L + (it.key.length + it.value.length) * 2L } +
        node.children.sumOf(::estimateStyledBytes)
}

internal data class SessionMemoryUsage(
    val chapterBytes: Long,
    val parsedChapterBytes: Long,
    val preparedStyleBytes: Long,
    val paragraphLayoutBytes: Long,
    val encodedImageBytes: Long,
    val inlineImageBytes: Long,
    val imageBitmapBytes: Long,
    val presentedLayerBytes: Long,
    val totalManagedBytes: Long,
    val budgetBytes: Long,
) {
    val overBudget: Boolean get() = totalManagedBytes > budgetBytes
}
