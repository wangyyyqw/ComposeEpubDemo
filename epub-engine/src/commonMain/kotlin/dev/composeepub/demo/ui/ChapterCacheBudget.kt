package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextLayoutResult
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderVerticalGlyph
import dev.composeepub.demo.layout.ReaderVerticalRuby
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

internal data class ChapterPayloadEstimate(
    val bytes: Long,
    val fontBytes: Map<FontSourceKey, Long> = emptyMap(),
    val bitmapBytes: Map<ReaderBitmapIdentity, Long> = emptyMap(),
)

/** 当前章及最近显式目标不拒绝；等距邻章优先阅读方向，再按章序准入。 */
internal class ChapterCacheBudget(val maxBytes: Long = 64L * 1024 * 1024) {
    init { require(maxBytes >= 0) { "章节预算不能为负数" } }

    fun usage(chapters: Map<Int, ChapterPayloadEstimate>, skipped: Set<Int> = emptySet()): ChapterCacheUsage {
        val fonts = mutableMapOf<FontSourceKey, Long>()
        val bitmaps = mutableMapOf<ReaderBitmapIdentity, Long>()
        for (chapter in chapters.values) for ((key, bytes) in chapter.fontBytes) {
            fonts[key] = maxOf(fonts[key] ?: 0, bytes)
        }
        for (chapter in chapters.values) bitmaps.putAll(chapter.bitmapBytes)
        val privateBytes = chapters.values.sumOf { it.bytes - it.bitmapBytes.values.sum() }
        return ChapterCacheUsage(privateBytes + bitmaps.values.sum() + fonts.values.sum(), maxBytes, chapters.keys.toSet(), skipped)
    }

    fun retained(chapters: Map<Int, ChapterPayloadEstimate>, fixed: Set<Int>, current: Int, preferred: Int? = null): Set<Int> {
        val admitted = chapters.filterKeys { it in fixed }.toMutableMap()
        val order = compareBy<Int> { abs(it - current) }.thenBy { it != preferred }.thenBy { it }
        for (index in (chapters.keys - fixed).sortedWith(order)) {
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
    return ChapterPayloadMeter(chapter, coordinateBytes).apply { append(pages) }.estimate(fontBytes)
}

/** 与整章估算使用相同系数；DOM/坐标只计一次，布局和位图跨批次仍按引用去重。 */
internal class ChapterPayloadMeter(chapter: EpubChapter, coordinateBytes: Long = 0L) {
    private val layouts = mutableSetOf<Identity<TextLayoutResult>>()
    private val bitmaps = mutableMapOf<ReaderBitmapIdentity, Long>()
    private val verticalGlyphLists = mutableSetOf<Identity<List<ReaderVerticalGlyph>>>()
    private val verticalGlyphs = mutableSetOf<Identity<ReaderVerticalGlyph>>()
    private val verticalRubyLists = mutableSetOf<Identity<List<ReaderVerticalRuby>>>()
    private val verticalRubies = mutableSetOf<Identity<ReaderVerticalRuby>>()
    private var bytes = chapter.root.estimatedCacheBytes() + coordinateBytes

    fun append(pages: List<ReaderPage>) {
        pages.forEach(::appendPage)
    }

    private fun appendPage(page: ReaderPage) {
        bytes += 160L + page.sourceText.length * 2L + (page.firstCfi.orEmpty().length + page.endCfi.orEmpty().length) * 2L
        bytes += page.backgrounds.size * 40L + page.borders.size * 96L + page.textSlices.size * 40L
        bytes += page.inlineBoxes.sumOf { 80L + (it.domPath?.size ?: 0) * 4L + it.cfi.orEmpty().length * 2L }
        bytes += page.paintGroups.count { it.contentClip != null || it.opacity < 1f } * 96L
        // 背景和边框对象已有固定元数据估算；补计其位图，作者整页背景单独计一条固定记录。
        page.backgrounds.forEach { background ->
            val image = background.image
            bytes += 40L * ((image?.layers ?: background.gradient?.layers).orEmpty().size - 1).coerceAtLeast(0)
            image?.forEachBitmap(::addBitmap)
        }
        page.authorPageBackgroundImage?.let { image ->
            bytes += 40L * image.layers.size.coerceAtLeast(1)
            image.forEachBitmap(::addBitmap)
        }
        page.borders.forEach { border -> border.borderImage?.bitmap?.let(::addBitmap) }
        page.textSlices.forEach { addLayout(it.layout) }
        bytes += page.rubies.size * 64L
        page.rubies.forEach { addLayout(it.layout) }
        page.lines.forEach(::addLine)
        page.tableLines.forEach(::addLine)
        for (image in page.images) {
            bytes += 144L + (image.domPath?.size ?: 0) * 4L + image.cfi.orEmpty().length * 2L
            image.bitmap?.let(::addBitmap)
        }
        for (gallery in page.galleries) {
            bytes += 128L + gallery.sourceText.length * 2L +
                (gallery.firstCfi.orEmpty().length + gallery.endCfi.orEmpty().length) * 2L
            for (frame in gallery.frames) {
                bytes += 64L + frame.sourcePath.size * 4L + (frame.imageResourcePath?.length ?: 0) * 2L
                frame.pages.forEach(::appendPage)
            }
        }
    }

    // 正文图、全部装饰图共用引用集合；位图按像素数估算，不按值或来源键合并。
    private fun addBitmap(bitmap: ImageBitmap) {
        val identity = ReaderBitmapIdentity(bitmap)
        if (identity !in bitmaps) {
            bitmaps[identity] = identity.estimatedBytes
            bytes += identity.estimatedBytes
        }
    }

    private fun addLine(line: dev.composeepub.demo.layout.ReaderLine) {
                addLayout(line.textLayout)
                addVerticalGlyphs(line.verticalGlyphs)
                addVerticalRubies(line.verticalRubies)
                bytes += 192L + (line.firstCfi.orEmpty().length + line.endCfi.orEmpty().length) * 2L
                bytes += line.sourceMarkers.sumOf { 128L + (it.domPath?.size ?: 0) * 4L }
                for (run in line.sourceRuns) {
                    // 来源记录同时保留在页内和章节定位索引中。
                    bytes += 160L + run.domPath.size * 4L
                    bytes += run.aliases.sumOf { 128L + it.domPath.size * 4L }
                }
    }

    // 同段多行、跨页切片共享同一布局；字形缓冲按每码元 24 字节另加每行 64 字节估算。
    private fun addLayout(layout: TextLayoutResult) {
        if (layouts.add(Identity(layout))) bytes += 128L + layout.layoutInput.text.length * 26L + layout.lineCount * 64L
    }

    private fun addVerticalGlyphs(glyphs: List<ReaderVerticalGlyph>) {
        if (glyphs.isEmpty()) return
        if (verticalGlyphLists.add(Identity(glyphs))) bytes += 24L + glyphs.size * 8L
        for (glyph in glyphs) {
            if (verticalGlyphs.add(Identity(glyph))) bytes += 96L
            addLayout(glyph.layout)
        }
    }

    private fun addVerticalRubies(rubies: List<ReaderVerticalRuby>) {
        if (rubies.isEmpty()) return
        if (verticalRubyLists.add(Identity(rubies))) bytes += 24L + rubies.size * 8L
        for (ruby in rubies) {
            if (verticalRubies.add(Identity(ruby))) bytes += 48L
            addVerticalGlyphs(ruby.glyphs)
        }
    }

    fun estimate(fontBytes: Map<FontSourceKey, Long>): ChapterPayloadEstimate =
        ChapterPayloadEstimate(bytes, fontBytes.toMap(), bitmaps.toMap())
}

internal fun EpubNode.estimatedCacheBytes(): Long = when (this) {
    is EpubText -> 32L + text.length * 2L
    is EpubElement -> 64L + tag.length * 2L + children.size * 8L +
        attributes.entries.sumOf { 32L + (it.key.length + it.value.length) * 2L } + children.sumOf { it.estimatedCacheBytes() }
}

/** 用引用而非值去重，避免相同内容的独立布局/位图被误算成一次分配。 */
internal class Identity<T : Any>(val value: T) {
    override fun equals(other: Any?): Boolean = other is Identity<*> && value === other.value
    override fun hashCode(): Int = value.hashCode()
}
