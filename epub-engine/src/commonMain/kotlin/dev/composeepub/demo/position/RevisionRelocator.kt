package dev.composeepub.demo.position

import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.engine.EpubLocation
import dev.composeepub.engine.EpubRevisionKind
import dev.composeepub.engine.EpubRevisionRecord
import dev.composeepub.engine.EpubRevisionResult
import dev.composeepub.engine.EpubRevisionStatus

internal class RevisionRelocator(
    private val old: EpubBook,
    private val new: EpubBook,
    private val checkCancellation: () -> Unit,
) {
    private val byPath = new.chapters.indices.filter { it !in new.progressIndex.excluded }
        .groupBy { new.chapters[it].path }
    private var cachedIndex = -1
    private var cachedChapter: RevisionChapter? = null
    private val matcher by lazy {
        val spans = mutableListOf<RevisionSpan>()
        val text = buildString {
            for (index in new.chapters.indices) {
                checkCancellation()
                if (index in new.progressIndex.excluded) continue
                val chapter = target(index)
                if (chapter.text.isEmpty()) continue
                spans += RevisionSpan(index, chapter.path, length, length + chapter.text.length)
                append(chapter.text)
            }
        }
        RevisionMatcher(text, spans, checkCancellation)
    }

    fun relocate(records: List<EpubRevisionRecord>): List<EpubRevisionResult> {
        val results = records.map { EpubRevisionResult(it, EpubRevisionStatus.Pending) }.toMutableList()
        val groups = records.indices.groupBy {
            checkCancellation()
            old.chapterIndexForCfi(records[it].location.cfi)
        }
        for ((index, group) in groups) {
            if (index == null || index in old.progressIndex.excluded) continue
            val chapter = old.revisionChapter(index, checkCancellation)
            for (i in group) {
                checkCancellation()
                val record = records[i]
                val source = chapter.capture(record.location.cfi) ?: continue
                results[i] = locate(record, source, index) ?: results[i]
            }
        }
        return results
    }

    private fun target(index: Int): RevisionChapter {
        if (cachedIndex != index) {
            cachedChapter = new.revisionChapter(index, checkCancellation)
            cachedIndex = index
        }
        return checkNotNull(cachedChapter)
    }

    private fun locate(record: EpubRevisionRecord, source: RevisionAnchor, index: Int): EpubRevisionResult? {
        val same = byPath[source.chapter.path]?.singleOrNull()
        if (same != null) {
            val chapter = target(same)
            chapter.verifiedPoint(source)?.let { return success(record, it) }
            if (chapter.text == source.text && chapter.text.isNotBlank()) {
                val hit = chapter.capture(record.location.cfi)
                if (hit != null && hit.start == source.start && hit.end == source.end && source.end != null) {
                    return range(record, chapter, chapter, source.start, source.end)
                }
            }
        }
        val hit = matcher.find(source)
        if (hit != null) return resolve(record, hit)
        if (record.kind != EpubRevisionKind.Progress) return null
        val percent = old.progressIndex.percentOf(index, source.ratio)
        val fallback = same?.let { BookProgressLocation(it, source.ratio) } ?: new.progressIndex.locate(percent) ?: return null
        val point = target(fallback.chapterIndex).cfiAt(fallback.chapterRatio) ?: return null
        return EpubRevisionResult(record, EpubRevisionStatus.Approximate, EpubLocation(point))
    }

    private fun resolve(record: EpubRevisionRecord, hit: RevisionHit): EpubRevisionResult? {
        val first = matcher.chapterAt(hit.start, end = hit.preferPrevious)
        val chapter = target(first.index)
        val offset = hit.start - first.from
        val end = hit.end ?: return success(record, chapter.pointAt(offset, hit.preferPrevious) ?: return null)
        if (hit.edited && !chapter.inOneParagraph(offset, end - first.from)) return null
        val last = matcher.chapterAt(end, end = true)
        return range(record, chapter, target(last.index), offset, end - last.from)
    }

    private fun range(
        record: EpubRevisionRecord, first: RevisionChapter, last: RevisionChapter, from: Int, until: Int,
    ): EpubRevisionResult? {
        val start = first.pointAt(from, false) ?: return null
        val end = last.pointAt(until, true) ?: return null
        val combined = if (first === last) {
            val left = first.cfi.resolve(start) ?: return null
            val right = first.cfi.resolve(end, preferPrevious = true) ?: return null
            first.cfi.rangeAt(left, right) ?: return null
        } else null
        return success(record, start, end, combined)
    }

    private fun success(
        record: EpubRevisionRecord, start: String, end: String? = null, range: String? = null,
    ): EpubRevisionResult {
        val unchanged = record.location.cfi == (range ?: start)
        val status = if (unchanged) EpubRevisionStatus.Verified else EpubRevisionStatus.Relocated
        return EpubRevisionResult(record, status, EpubLocation(start), end, range)
    }
}
