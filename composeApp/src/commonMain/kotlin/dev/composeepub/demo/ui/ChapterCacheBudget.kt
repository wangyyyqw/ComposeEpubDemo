package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextLayoutResult
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.layout.ReaderPage
import kotlin.math.abs

/** 已准入章节的受管负载估算，不是 RSS、native 缓存或分页/同步解码峰值的硬上限。 */
internal data class ChapterCacheUsage(
    val estimatedBytes: Long,
    val budgetBytes: Long,
    val retainedChapters: Set<Int>,
    val skippedChapters: Set<Int> = emptySet(),
) {
    val overBudget: Boolean get() = estimatedBytes > budgetBytes
}

internal data class ChapterPayloadEstimate(val bytes: Long, val fontBytes: Map<FontSourceKey, Long> = emptyMap())

/** 当前章及最近显式目标不拒绝；邻章按距离、章序确定准入顺序，不引入 LRU。 */
internal class ChapterCacheBudget(val maxBytes: Long = 64L * 1024 * 1024) {
    init { require(maxBytes >= 0) { "章节预算不能为负数" } }

    fun usage(chapters: Map<Int, ChapterPayloadEstimate>, skipped: Set<Int> = emptySet()): ChapterCacheUsage {
        val fonts = mutableMapOf<FontSourceKey, Long>()
        for (chapter in chapters.values) for ((key, bytes) in chapter.fontBytes) {
            fonts[key] = maxOf(fonts[key] ?: 0, bytes)
        }
        return ChapterCacheUsage(chapters.values.sumOf { it.bytes } + fonts.values.sum(), maxBytes, chapters.keys.toSet(), skipped)
    }

    fun retained(chapters: Map<Int, ChapterPayloadEstimate>, fixed: Set<Int>, current: Int): Set<Int> {
        val admitted = chapters.filterKeys { it in fixed }.toMutableMap()
        for (index in (chapters.keys - fixed).sortedWith(compareBy<Int> { abs(it - current) }.thenBy { it })) {
            val candidate = admitted + (index to chapters.getValue(index))
            if (!usage(candidate).overBudget) admitted[index] = chapters.getValue(index)
        }
        return admitted.keys.toSet()
    }
}

/** 系数是可复现的缓存准入模型：UTF-16 每码元 2 字节，位图按 RGBA 4 字节估算。 */
internal fun estimateChapterPayload(
    chapter: EpubChapter,
    pages: List<ReaderPage>,
    fontBytes: Map<FontSourceKey, Long>,
    coordinateBytes: Long = 0L,
): ChapterPayloadEstimate {
    val layouts = mutableSetOf<Identity<TextLayoutResult>>()
    val bitmaps = mutableSetOf<Identity<ImageBitmap>>()
    var bytes = chapter.root.estimatedBytes() + coordinateBytes
    for (page in pages) {
        bytes += 160L + page.sourceText.length * 2L + (page.firstCfi.orEmpty().length + page.endCfi.orEmpty().length) * 2L
        bytes += page.backgrounds.size * 40L + page.borders.size * 96L + page.textSlices.size * 40L
        page.textSlices.forEach { layouts += Identity(it.layout) }
        for (line in page.lines) {
            layouts += Identity(line.textLayout)
            bytes += 192L + (line.firstCfi.orEmpty().length + line.endCfi.orEmpty().length) * 2L
            bytes += line.sourceMarkers.sumOf { 128L + (it.domPath?.size ?: 0) * 4L }
            for (run in line.sourceRuns) {
                // 来源记录同时保留在页内和章节定位索引中。
                bytes += 160L + run.domPath.size * 4L
                bytes += run.aliases.sumOf { 128L + it.domPath.size * 4L }
            }
        }
        for (image in page.images) {
            bytes += 144L + (image.domPath?.size ?: 0) * 4L + image.cfi.orEmpty().length * 2L
            image.bitmap?.let { bitmaps += Identity(it) }
        }
    }
    // 同段多行、跨页切片共享同一布局；字形缓冲按每码元 24 字节另加每行 64 字节估算。
    bytes += layouts.sumOf { 128L + it.value.layoutInput.text.length * 26L + it.value.lineCount * 64L }
    bytes += bitmaps.sumOf { it.value.width.toLong() * it.value.height * 4L }
    return ChapterPayloadEstimate(bytes, fontBytes.toMap())
}

private fun EpubNode.estimatedBytes(): Long = when (this) {
    is EpubText -> 32L + text.length * 2L
    is EpubElement -> 64L + tag.length * 2L + children.size * 8L +
        attributes.entries.sumOf { 32L + (it.key.length + it.value.length) * 2L } + children.sumOf { it.estimatedBytes() }
}

/** 用引用而非值去重，避免相同内容的独立布局/位图被误算成一次分配。 */
private class Identity<T : Any>(val value: T) {
    override fun equals(other: Any?): Boolean = other is Identity<*> && value === other.value
    override fun hashCode(): Int = value.hashCode()
}
