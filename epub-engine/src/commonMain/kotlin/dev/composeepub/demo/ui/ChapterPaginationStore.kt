package dev.composeepub.demo.ui

import dev.composeepub.demo.layout.ChapterResumePoint
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.TextPageCut
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.TextPageBoundary
import dev.composeepub.engine.EpubPaginationCacheOptions
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.SYSTEM
import kotlin.random.Random

// 文件头是请求摘要、完整布局摘要和页数。行内只保留章节与 DOM 的 UTF-16 边界和可见页首 CFI 摘要。
// v2 在完整页表后附带受校验的纯文本恢复点，旧 v1 记录仍可读取但不会启用前缀跳过。
private const val DIGEST = 32
private const val BASE_HEADER = 2 * DIGEST + 4
private const val ROW = 16 + DIGEST
private const val SUFFIX = ".pagination"
private val MAGIC = "EPUBPAG2".encodeToByteArray()
private const val MAX_RESUME_PATH = 64

internal class ChapterPaginationStore(private val options: EpubPaginationCacheOptions) {
    private val directory = options.directory / "chapter-pagination-v1"
    private val files = FileSystem.SYSTEM
    private val gate = Mutex()

    fun forBook(file: Path, revision: String?, fonts: ReaderFontPlatform): BookPaginationCache? {
        if (revision.isNullOrBlank()) return null
        val scope = Buffer().writeUtf8(file.toString()).writeByte(0).writeUtf8(revision)
            .writeByte(0).writeUtf8(fonts.applicationFonts?.faces.toString()).sha256()
        return BookPaginationCache(this, scope)
    }

    suspend fun read(key: ByteString): CachedPageBoundaries? = gate.withLock {
        val path = directory / (key.hex() + SUFFIX)
        try {
            val metadata = files.metadataOrNull(path) ?: return@withLock null
            val size = metadata.size ?: return@withLock null
            if (!metadata.isRegularFile || size > options.maxBytes || size > Int.MAX_VALUE ||
                size < BASE_HEADER + ROW + DIGEST) return@withLock null
            files.read(path) decode@{
                val bytes = readByteString(size - DIGEST)
                if (bytes.sha256() != readByteString(DIGEST.toLong())) return@decode null
                val versioned = bytes.size >= MAGIC.size && MAGIC.indices.all { bytes[it] == MAGIC[it] }
                val headerStart = if (versioned) MAGIC.size else 0
                if (bytes.size < headerStart + BASE_HEADER + ROW) return@decode null
                val header = Buffer().write(bytes.substring(headerStart, headerStart + BASE_HEADER))
                if (header.readByteString(DIGEST.toLong()) != key) return@decode null
                val layout = header.readByteString(DIGEST.toLong())
                val count = header.readInt()
                if (count <= 0 || count > MAX_PAGE_COUNT) return@decode null
                val rowsStart = headerStart + BASE_HEADER
                val rowsEnd = rowsStart.toLong() + count.toLong() * ROW
                if (rowsEnd > bytes.size) return@decode null
                if (!versioned) {
                    if (rowsEnd != bytes.size.toLong()) return@decode null
                    return@decode CachedPageBoundaries(layout, count, bytes, rowsStart, emptyList())
                }
                val resumes = readResumePoints(bytes, rowsEnd.toInt(), count, rowsStart) ?: return@decode null
                if (resumes.second != bytes.size) return@decode null
                CachedPageBoundaries(layout, count, bytes, rowsStart, resumes.first)
            }
        } catch (_: IOException) {
            null
        }
    }

    private fun readResumePoints(
        bytes: ByteString, start: Int, pageCount: Int, rowsStart: Int,
    ): Pair<List<ChapterResumePoint>, Int>? {
        if (start + 4 > bytes.size) return null
        var cursor = start
        val total = readInt(bytes, cursor)
        cursor += 4
        if (total < 0 || total > pageCount) return null
        val points = ArrayList<ChapterResumePoint>(total)
        var previousPage = 0
        repeat(total) {
            if (cursor + 12 > bytes.size) return null
            val page = readInt(bytes, cursor)
            val pathSize = readInt(bytes, cursor + 4)
            val sourceOffset = readInt(bytes, cursor + 8)
            cursor += 12
            if (page !in 1 until pageCount || page <= previousPage || pathSize !in 1..MAX_RESUME_PATH || sourceOffset < 0) {
                return null
            }
            if (readInt(bytes, rowsStart + page * ROW) != sourceOffset) return null
            if (cursor.toLong() + pathSize.toLong() * 4 > bytes.size) return null
            val path = ArrayList<Int>(pathSize)
            repeat(pathSize) {
                path += readInt(bytes, cursor)
                cursor += 4
            }
            points += ChapterResumePoint(page, path, sourceOffset)
            previousPage = page
        }
        return points to cursor
    }

    private fun readInt(bytes: ByteString, offset: Int): Int {
        var value = 0
        for (index in offset until offset + 4) value = (value shl 8) or (bytes[index].toInt() and 255)
        return value
    }

    suspend fun write(
        key: ByteString, layout: ByteString, pages: List<ReaderPage>, index: ChapterPageIndex,
        resumePoints: List<ChapterResumePoint> = emptyList(),
    ) {
        if (pages.isEmpty()) return
        val points = resumePoints
            .filter { it.pageIndex in 1 until pages.size && it.sourceOffset >= 0 && it.path.size in 1..MAX_RESUME_PATH }
            .distinctBy { it.pageIndex }
            .sortedBy { it.pageIndex }
        val resumeSize = 4L + points.sumOf { 12L + it.path.size.toLong() * 4L }
        val size = MAGIC.size + BASE_HEADER + ROW * pages.size.toLong() + resumeSize + DIGEST
        if (size > options.maxBytes || size > Int.MAX_VALUE) return
        val body = Buffer().write(MAGIC).write(key).write(layout).writeInt(pages.size)
        for ((i, page) in pages.withIndex()) {
            body.writeInt(page.firstOffset).writeInt(page.endOffset)
            val start = page.lines.firstOrNull()?.sourceRuns?.firstOrNull()?.domStart
            val end = page.lines.lastOrNull()?.sourceRuns?.lastOrNull()?.domEnd
            body.writeInt(start ?: -1).writeInt(end ?: -1)
            body.write(index.cfiForPage(i).orEmpty().encodeUtf8().sha256())
        }
        body.writeInt(points.size)
        for (point in points) {
            body.writeInt(point.pageIndex).writeInt(point.path.size).writeInt(point.sourceOffset)
            for (segment in point.path) body.writeInt(segment)
        }
        val digest = body.sha256()
        gate.withLock { replace(key, body.write(digest)) }
    }

    private fun replace(key: ByteString, data: Buffer) {
        val file = directory / (key.hex() + SUFFIX)
        val temporary = directory / "${key.hex()}.${Random.nextLong()}.part"
        try {
            files.createDirectories(directory)
            files.write(temporary, mustCreate = true) { writeAll(data) }
            files.atomicMove(temporary, file)
            trim(file)
        } catch (_: IOException) {
            // 损坏、只读或空间不足不改变已交付的阅读结果。
        } finally {
            try { files.delete(temporary) } catch (_: IOException) { /* 临时文件不参与索引查找。 */ }
        }
    }

    /** 每次完整成功的阅读都原子刷新记录，因此修改时间代表最后一次成功使用。 */
    private fun trim(retained: Path) {
        val entries = files.list(directory).filter { it.name.endsWith(SUFFIX) }.mapNotNull { path ->
            files.metadataOrNull(path)?.takeIf { it.isRegularFile }?.let { path to it }
        }
        var bytes = entries.sumOf { it.second.size ?: 0L }
        for ((file, metadata) in entries.sortedBy { it.second.lastModifiedAtMillis ?: 0L }) {
            if (bytes <= options.maxBytes) break
            if (file == retained) continue
            files.delete(file)
            bytes -= metadata.size ?: 0L
        }
    }

    private companion object {
        const val MAX_PAGE_COUNT = 10_000_000
    }
}

internal class BookPaginationCache(private val store: ChapterPaginationStore, private val scope: ByteString) {
    suspend fun lookup(chapter: Int, path: String, geometry: String): PaginationLookup {
        val key = Buffer().write(scope).writeInt(chapter).writeUtf8(geometry).writeUtf8(path).sha256()
        return PaginationLookup(store, key, store.read(key))
    }
}

internal class PaginationLookup(
    private val store: ChapterPaginationStore,
    private val key: ByteString,
    val cached: CachedPageBoundaries?,
) {
    suspend fun remember(
        layout: ByteString, pages: List<ReaderPage>, index: ChapterPageIndex,
        resumePoints: List<ChapterResumePoint> = emptyList(),
    ) = store.write(key, layout, pages, index, resumePoints)
}

/** 未验证的页界只触发更早交付，普通文字另由实际排版来源校验后回放。 */
internal class CachedPageBoundaries(
    val layout: ByteString,
    val count: Int,
    private val data: ByteString,
    private val rowsStart: Int = MAGIC.size + BASE_HEADER,
    private val resumePoints: List<ChapterResumePoint> = emptyList(),
) {
    fun checkpoint(i: Int, page: ReaderPage): TextPageBoundary? {
        if (i !in 0 until count || page.firstOffset != boundary(i, 0) || page.endOffset != boundary(i, 4)) return null
        val first = page.lines.firstOrNull()?.firstCfi ?: return null
        if (!data.rangeEquals(rowsStart + i * ROW + 16, first.encodeUtf8().sha256(), 0, DIGEST)) return null
        return TextPageBoundary(boundary(i, 8), boundary(i, 12))
    }

    /** 只提议可接续的段内边界，测量侧必须再次验证实际换行和余高。 */
    fun textCut(i: Int, first: ReaderLine): TextPageCut? {
        if (i !in 0 until count - 1 || first.firstOffset != boundary(i, 0)) return null
        if (first.sourceRuns.firstOrNull()?.domStart != boundary(i, 8)) return null
        val end = boundary(i, 4)
        if (end <= first.endOffset || end != boundary(i + 1, 0)) return null
        val cfi = first.firstCfi ?: return null
        if (!data.rangeEquals(rowsStart + i * ROW + 16, cfi.encodeUtf8().sha256(), 0, DIGEST)) return null
        return TextPageCut(end, boundary(i, 12))
    }

    /** 取不超过目标页的最后一个已验证纯文本块恢复点。 */
    fun resumePointAt(targetPage: Int): ChapterResumePoint? =
        resumePoints.filter { it.pageIndex <= targetPage }.maxByOrNull { it.pageIndex }

    fun target(cfi: String?, pageHint: Int?, ratio: Double?): Int? {
        if (cfi == null && ratio == null) return null
        val digest = cfi?.encodeUtf8()?.sha256()
        val offset = ratio?.let { (it * boundary(count - 1, 4)).toInt() }
        var first: Int? = null
        var nearby: Int? = if (ratio == 1.0) count - 1 else null
        for (page in 0 until count) {
            if (digest != null && data.rangeEquals(rowsStart + page * ROW + 16, digest, 0, DIGEST)) {
                if (page == pageHint) return page
                if (first == null) first = page
            }
            if (offset != null && nearby == null && offset >= boundary(page, 0) && offset < boundary(page, 4)) nearby = page
        }
        return first ?: nearby
    }

    private fun boundary(page: Int, delta: Int): Int {
        val start = rowsStart + page * ROW + delta
        var value = 0
        for (i in start until start + 4) value = (value shl 8) or (data[i].toInt() and 255)
        return value
    }
}
