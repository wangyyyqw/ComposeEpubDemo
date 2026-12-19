package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.concurrent.ReaderLock

internal data class ParagraphLayoutCacheStats(
    val hits: Long,
    val misses: Long,
    val evictions: Long,
    val entries: Int,
    val retainedBytes: Long,
)

/** 仅共享已完成且可复现的普通横排段落布局；来源映射仍由各段重新绑定。 */
internal class ParagraphLayoutCache(
    private val maxEntries: Int = 96,
    private val maxBytes: Long = 8L * 1024 * 1024,
) {
    private class MeasurerKey(val value: TextMeasurer) {
        override fun equals(other: Any?): Boolean = other is MeasurerKey && value === other.value
        override fun hashCode(): Int = value.hashCode()
    }

    private data class TextKey(
        val text: String,
        val spans: List<AnnotatedString.Range<SpanStyle>>,
        val paragraphStyles: List<AnnotatedString.Range<ParagraphStyle>>,
        val annotations: List<AnnotatedString.Range<String>>,
    )

    private data class Key(
        val measurer: MeasurerKey,
        val fontKey: String,
        val text: TextKey,
        val style: TextStyle,
        val softWrap: Boolean,
        val constraints: Constraints,
        val direction: LayoutDirection,
        val density: Density,
        val placeholders: List<AnnotatedString.Range<Placeholder>>,
    )

    private data class Entry(val layout: TextLayoutResult, val bytes: Long)

    private val monitor = ReaderLock()
    private val entries = linkedMapOf<Key, Entry>()
    private var bytes = 0L
    private var hits = 0L
    private var misses = 0L
    private var evictions = 0L

    fun measure(
        measurer: TextMeasurer,
        fontKey: String,
        text: AnnotatedString,
        style: TextStyle,
        softWrap: Boolean,
        constraints: Constraints,
        direction: LayoutDirection,
        density: Density,
        placeholders: List<AnnotatedString.Range<Placeholder>>,
        compute: () -> TextLayoutResult,
    ): TextLayoutResult {
        val key = Key(
            MeasurerKey(measurer), fontKey,
            TextKey(
                text.text,
                text.spanStyles,
                text.paragraphStyles,
                text.getStringAnnotations(0, text.length).map { AnnotatedString.Range(it.item, it.start, it.end) },
            ),
            style, softWrap, constraints, direction, density, placeholders,
        )
        val cached = monitor.withLock {
            val found = entries.remove(key)
            if (found == null) {
                misses++
                null
            } else {
                entries[key] = found
                hits++
                found.layout
            }
        }
        if (cached != null) return cached
        val computed = compute()
        val entry = Entry(computed, 128L + computed.layoutInput.text.length * 26L + computed.lineCount * 64L)
        monitor.withLock {
            if (key !in entries && entry.bytes <= maxBytes && maxEntries > 0) {
                entries[key] = entry
                bytes += entry.bytes
                while (entries.size > maxEntries || bytes > maxBytes) {
                    val oldest = entries.entries.firstOrNull() ?: break
                    entries.remove(oldest.key)
                    bytes -= oldest.value.bytes
                    evictions++
                }
            }
        }
        return computed
    }

    val retainedBytes: Long get() = monitor.withLock { bytes }
    fun exclusiveBytes(held: (TextLayoutResult) -> Boolean): Long = monitor.withLock {
        entries.values.sumOf { if (held(it.layout)) 0L else it.bytes }
    }
    val size: Int get() = monitor.withLock { entries.size }
    val hitCount: Long get() = monitor.withLock { hits }
    val missCount: Long get() = monitor.withLock { misses }
    val evictionCount: Long get() = monitor.withLock { evictions }
    val stats: ParagraphLayoutCacheStats get() = monitor.withLock {
        ParagraphLayoutCacheStats(hits, misses, evictions, entries.size, bytes)
    }

    fun clear() = monitor.withLock {
        entries.clear()
        bytes = 0L
    }

    fun evictOne(): Boolean = monitor.withLock {
        val oldest = entries.entries.firstOrNull() ?: return@withLock false
        entries.remove(oldest.key)
        bytes -= oldest.value.bytes
        evictions++
        true
    }
}
