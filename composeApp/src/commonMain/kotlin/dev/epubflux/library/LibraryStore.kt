package dev.epubflux.library

import com.fleeksoft.ksoup.parser.Parser
import com.fleeksoft.ksoup.nodes.Element
import dev.epubflux.epub.EpubBook
import dev.epubflux.epub.MAX_EPUB_RESOURCE_BYTES
import dev.epubflux.epub.isExplicitlyClosedTree
import dev.epubflux.position.comparePointCfis
import dev.epubflux.position.ReaderPageHint
import dev.epubflux.engine.readEpubMetadata
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.FileSystem
import okio.HashingSource
import okio.IOException
import okio.Path
import okio.SYSTEM
import okio.buffer
import okio.use

internal fun epubFluxLibraryDirectory(base: Path): Path = base / "EpubFlux" / "library"

private const val MAX_LIBRARY_INDEX_BYTES = 4 * 1024 * 1024
// 旧版的 true 只表示检查过清单和正文图，新增封面来源后按需再查一次。
private const val COVER_CHECK_VERSION = "2"

/** 单个应用实例串行维护版本化 XML 索引；原书先验证，再以目录和索引原子替换发布。 */
@OptIn(ExperimentalTime::class)
internal class LibraryStore(
    private val directory: Path,
    private val files: FileSystem = FileSystem.SYSTEM,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val mutex = Mutex()
    private var cached: LibrarySnapshot? = null
    var pendingRemovalIds: Set<String> = emptySet()
        private set

    fun bookPath(book: BookEntry): Path = directory / book.id / "source.epub"

    suspend fun books(): List<BookEntry> = snapshot().books.filter { it.removedAt == null }

    suspend fun retainedBooks(): List<BookEntry> = snapshot().books.filter { it.removedAt != null }

    suspend fun snapshot(): LibrarySnapshot = withContext(Dispatchers.IO) {
        mutex.withLock { load() }
    }

    suspend fun bookmarks(bookId: String): List<ReaderBookmark> = withContext(Dispatchers.IO) {
        mutex.withLock {
            requireBookmarkBook(bookId)
            readBookmarks(files, bookmarkPath(bookId), bookId)
        }
    }

    /** 同书同完整 CFI 不重复添加；真实章节和字符端点留给 Session 导航验证。 */
    suspend fun addBookmark(bookId: String, cfi: String, chapterIndex: Int, label: String): ReaderBookmark? = withContext(Dispatchers.IO) {
        mutex.withLock {
            requireBookmarkBook(bookId)
            require(chapterIndex >= 0 && comparePointCfis(cfi, cfi) != null) { "书签需要非负章号和合法点 CFI" }
            val current = readBookmarks(files, bookmarkPath(bookId), bookId)
            if (current.any { it.cfi == cfi }) return@withLock null
            val time = now()
            val bookmark = ReaderBookmark("bookmark-$time-${Random.nextLong().toULong().toString(16)}", cfi, chapterIndex, label, time)
            currentCoroutineContext().ensureActive()
            writeBookmarks(files, bookmarkPath(bookId), bookId, (current + bookmark).sortedWith(readerBookmarkOrder))
            bookmark
        }
    }

    suspend fun removeBookmark(bookId: String, bookmarkId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            requireBookmarkBook(bookId)
            val current = readBookmarks(files, bookmarkPath(bookId), bookId)
            val remaining = current.filterNot { it.id == bookmarkId }
            if (remaining.size != current.size) {
                currentCoroutineContext().ensureActive()
                writeBookmarks(files, bookmarkPath(bookId), bookId, remaining)
            }
        }
    }

    private fun bookmarkPath(bookId: String): Path = directory / bookId / "bookmarks.xml"

    private fun requireBookmarkBook(bookId: String) {
        if (load().books.none { it.id == bookId && it.removedAt == null }) throw ReaderBookmarkException("书籍不存在或已移除")
    }

    suspend fun updatePreferences(change: (ShelfPreferences) -> ShelfPreferences): ShelfPreferences = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = load()
            val preferences = change(current.preferences)
            if (preferences != current.preferences) publish(current.copy(preferences = preferences))
            preferences
        }
    }

    suspend fun createGroup(name: String, bookId: String? = null): ShelfGroup = createGroup(name, setOfNotNull(bookId))

    suspend fun createGroup(name: String, bookIds: Set<String>): ShelfGroup = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = load()
            val normalized = groupName(name, current.groups)
            requireActiveBooks(current, bookIds)
            val createdAt = now()
            val group = ShelfGroup("group-$createdAt-${Random.nextLong().toULong().toString(16)}", normalized, createdAt)
            val books = current.books.map { if (it.id in bookIds) it.copy(groupId = group.id) else it }
            publish(current.copy(books = books, groups = current.groups + group))
            group
        }
    }

    suspend fun renameGroup(id: String, name: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = load()
            val group = current.groups.firstOrNull { it.id == id } ?: throw ShelfGroupException("分组不存在")
            val normalized = groupName(name, current.groups, id)
            if (group.name != normalized) {
                publish(current.copy(groups = current.groups.map { if (it.id == id) it.copy(name = normalized) else it }))
            }
        }
    }

    /** 只移除组和归属，原书、封面、进度及其他偏好保持不变。 */
    suspend fun deleteGroup(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = load()
            if (current.groups.none { it.id == id }) return@withLock
            publish(current.copy(
                books = current.books.map { if (it.groupId == id) it.copy(groupId = null) else it },
                groups = current.groups.filterNot { it.id == id },
                preferences = current.preferences.copy(groupOrder = current.preferences.groupOrder.filterNot { it == id }),
            ))
        }
    }

    suspend fun moveBook(id: String, groupId: String?) = moveBooks(setOf(id), groupId)

    suspend fun moveBooks(ids: Set<String>, groupId: String?) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = load()
            if (groupId != null && current.groups.none { it.id == groupId }) throw ShelfGroupException("分组不存在")
            requireActiveBooks(current, ids)
            if (current.books.any { it.id in ids && it.groupId != groupId }) {
                publish(current.copy(books = current.books.map { if (it.id in ids) it.copy(groupId = groupId) else it }))
            }
        }
    }

    suspend fun removeBooks(ids: Set<String>): BookRemovalResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = load()
            val removed = current.books.filter { it.id in ids && it.removedAt == null }.map { it.id }.toSet()
            val time = now()
            val updated = current.copy(books = current.books.map { if (it.id in removed) it.copy(removedAt = time) else it })
            currentCoroutineContext().ensureActive()
            if (removed.isNotEmpty()) publish(updated)
            withContext(NonCancellable) {
                val pending = cleanupRemoved(updated.books.filter { it.id in ids })
                pendingRemovalIds = (pendingRemovalIds - ids) + pending
                BookRemovalResult(removed, pending)
            }
        }
    }

    suspend fun setGroupOrder(ids: List<String>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = load()
            val order = orderedShelfGroups(current.groups, ids).map { it.id }
            if (order != current.preferences.groupOrder) publish(current.copy(preferences = current.preferences.copy(groupOrder = order)))
        }
    }

    suspend fun createTag(name: String): ShelfTag = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = load()
            val normalized = tagName(name)
            current.tags.firstOrNull { it.name == normalized }?.let { return@withLock it }
            val tag = newTag(normalized, current.tags)
            currentCoroutineContext().ensureActive()
            publish(current.copy(tags = current.tags + tag))
            tag
        }
    }

    suspend fun renameTag(id: String, name: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = load()
            val normalized = tagName(name)
            val tag = current.tags.firstOrNull { it.id == id } ?: throw ShelfTagException("标签不存在")
            if (tag.name == normalized) return@withLock
            if (current.tags.any { it.name == normalized }) throw ShelfTagException("已存在同名标签，请使用其他名称")
            currentCoroutineContext().ensureActive()
            publish(current.copy(tags = current.tags.map { if (it.id == id) it.copy(name = normalized) else it }))
        }
    }

    /** 同次发布标签删除及全部关联清理，软移除书籍也不能在恢复时复活标签。 */
    suspend fun deleteTag(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = load()
            if (current.tags.none { it.id == id }) return@withLock
            currentCoroutineContext().ensureActive()
            publish(current.copy(
                books = current.books.map { if (id in it.tagIds) it.copy(tagIds = it.tagIds - id) else it },
                tags = current.tags.filterNot { it.id == id },
            ))
        }
    }

    /** 整书选择与新标签一次提交；入队前复制输入，失败不留下新标签或半关联。 */
    suspend fun setBookTags(bookId: String, tagIds: Set<String>, newTagNames: List<String> = emptyList()): BookEntry {
        val requestedIds = tagIds.toSet()
        val requestedNames = newTagNames.toList()
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                val current = load()
                val book = current.books.firstOrNull { it.id == bookId && it.removedAt == null }
                    ?: throw ShelfTagException("书籍不存在或已移除")
                if (!current.tags.map { it.id }.toSet().containsAll(requestedIds)) throw ShelfTagException("标签不存在")
                val names = requestedNames.map(::tagName)
                val byName = current.tags.associateBy { it.name }.toMutableMap()
                val created = mutableListOf<ShelfTag>()
                val selected = requestedIds.toMutableSet()
                names.forEach { name ->
                    val tag = byName.getOrPut(name) { newTag(name, current.tags + created).also { created.add(it) } }
                    selected.add(tag.id)
                }
                val updated = book.copy(tagIds = selected.toSet())
                if (updated != book) {
                    currentCoroutineContext().ensureActive()
                    publish(current.copy(
                        books = current.books.map { if (it.id == bookId) updated else it },
                        tags = current.tags + created,
                    ))
                }
                updated
            }
        }
    }

    private fun newTag(name: String, existing: List<ShelfTag>): ShelfTag {
        val createdAt = now()
        var id: String
        do {
            id = "tag-$createdAt-${Random.nextLong().toULong().toString(16)}"
        } while (existing.any { it.id == id })
        return ShelfTag(id, name, createdAt)
    }

    suspend fun cover(book: BookEntry): ByteArray? = withContext(Dispatchers.IO) {
        if (!book.hasCover && (!book.needsCoverCheck || !recoverCover(book.id))) return@withContext null
        val path = directory / book.id / "cover"
        val size = files.metadataOrNull(path)?.size ?: return@withContext null
        if (size !in 0..MAX_EPUB_RESOURCE_BYTES) return@withContext null
        files.read(path) { readByteArray() }
    }

    /** 旧版可能因路径解析失败而记录无封面。只在书架请求时检查一次，保留书名、进度和书签。 */
    private suspend fun recoverCover(id: String): Boolean = mutex.withLock {
        val current = load()
        val entry = current.books.firstOrNull { it.id == id && it.removedAt == null } ?: return@withLock false
        if (!entry.needsCoverCheck) return@withLock entry.hasCover
        if (!files.exists(bookPath(entry))) return@withLock false
        val bytes = readEpubMetadata(bookPath(entry), includeCover = true).coverBytes
        if (bytes != null) saveRecoveredCover(id, bytes)
        val updated = entry.copy(hasCover = bytes != null, needsCoverCheck = false)
        publish(current.copy(books = current.books.map { if (it.id == id) updated else it }))
        updated.hasCover
    }

    private suspend fun saveRecoveredCover(id: String, bytes: ByteArray) {
        val temporary = directory / id / "cover.tmp"
        try {
            files.write(temporary) { write(bytes) }
            currentCoroutineContext().ensureActive()
            files.atomicMove(temporary, directory / id / "cover")
        } finally {
            files.delete(temporary, mustExist = false)
        }
    }

    /** 无论去重、失败还是取消，平台交付的临时输入都在此处消费并释放。 */
    suspend fun importBook(
        source: Path,
        displayName: String = source.name,
        cleanup: () -> Unit = {},
        sourceIdentity: String? = null,
    ): BookEntry {
        try {
            require(sourceIdentity == null || sourceIdentity.matches(Regex("[0-9a-f]{64}"))) { "书籍来源身份无效" }
            return withContext(Dispatchers.IO) {
                mutex.withLock { import(source, displayName, sourceIdentity) }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { cleanup() }
        }
    }

    suspend fun saveProgress(id: String, cfi: String, markRead: Boolean = false, pageHint: ReaderPageHint? = null) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = load()
            val entry = current.books.firstOrNull { it.id == id } ?: return@withLock
            val hint = pageHint?.takeIf { it.pageIndex >= 0 && it.contentRevision == entry.id }?.let {
                it.copy(scrollOffset = it.scrollOffset?.takeIf { offset -> offset.isFinite() && offset >= 0f })
            }
            val updated = entry.copy(cfi = cfi, pageHint = hint, lastReadAt = if (markRead) now() else entry.lastReadAt)
            if (entry == updated) return@withLock
            publish(current.copy(books = current.books.map { if (it.id == id) updated else it }))
        }
    }

    /** 只修改展示元数据；书籍身份、原书、封面和阅读状态均沿用当前索引记录。 */
    suspend fun updateBookMetadata(id: String, title: String, author: String): BookEntry = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = load()
            val entry = current.books.firstOrNull { it.id == id && it.removedAt == null }
                ?: throw BookMetadataException("书籍不存在或已移除")
            val normalizedTitle = title.trim()
            if (normalizedTitle.isEmpty()) throw BookMetadataException("书名不能为空")
            val updated = entry.copy(title = normalizedTitle, author = author.trim())
            if (updated != entry) publish(current.copy(books = current.books.map { if (it.id == id) updated else it }))
            updated
        }
    }

    private fun load(): LibrarySnapshot {
        cached?.let { return it }
        files.createDirectories(directory)
        files.list(directory).filter { it.name.startsWith(".import-") }.forEach { files.deleteRecursively(it) }
        val index = directory / "index.xml"
        val loaded = if (files.exists(index)) {
            val size = files.metadata(index).size ?: throw IOException("无法读取书库索引")
            if (size > MAX_LIBRARY_INDEX_BYTES.toLong()) throw IOException("书库索引过大")
            parseLibraryIndex(files.read(index) { readUtf8() })
        } else LibrarySnapshot()
        cached = loaded
        pendingRemovalIds = cleanupRemoved(loaded.books)
        return loaded
    }

    private fun cleanupRemoved(books: List<BookEntry>): Set<String> = books.filter { it.removedAt != null }.mapNotNull { book ->
        try {
            files.delete(bookPath(book), mustExist = false)
            null
        } catch (_: IOException) {
            book.id
        }
    }.toSet()

    private suspend fun import(source: Path, displayName: String, sourceIdentity: String?): BookEntry {
        val current = load()
        val staging = directory / ".import-${Random.nextLong().toString(16)}"
        files.createDirectories(staging, mustCreate = true)
        try {
            val name = displayName.substringAfterLast('/').substringAfterLast('\\')
                .takeUnless { it.isBlank() || it == "." || it == ".." } ?: "未命名书籍.epub"
            val inputDirectory = staging / "input"
            files.createDirectory(inputDirectory)
            val input = inputDirectory / name
            val copiedDigest = copyAndHash(source, input)
            val id = sourceIdentity ?: copiedDigest
            val existing = current.books.firstOrNull { it.id == id }
            if (existing != null && existing.removedAt == null && files.exists(bookPath(existing))) return existing
            val inspected = inspect(input, id, staging)
            val entry = existing?.copy(removedAt = null) ?: inspected.copy(addedAt = now())
            val original = staging / "source.epub"
            files.atomicMove(input, original)
            files.delete(inputDirectory)
            currentCoroutineContext().ensureActive()
            if (existing != null) return restore(staging, entry, current)
            install(staging, entry, current)
            return entry
        } finally {
            files.deleteRecursively(staging, mustExist = false)
        }
    }

    private suspend fun copyAndHash(source: Path, destination: Path): String {
        val hash = HashingSource.sha256(files.source(source))
        hash.buffer().use { input ->
            files.sink(destination).buffer().use { output ->
                val buffer = Buffer()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer, 8192)
                    if (count == -1L) break
                    output.write(buffer, count)
                }
            }
        }
        return hash.hash.hex()
    }

    private suspend fun inspect(source: Path, id: String, staging: Path): BookEntry {
        val context = currentCoroutineContext()
        val book = EpubBook.open(source)
        try {
            for (index in book.chapters.indices) {
                try {
                    book.loadChapterWithCancellation(index) { context.ensureActive() }
                    break
                } catch (error: IOException) {
                    if (index == book.chapters.lastIndex) throw error
                }
            }
            val cover = book.coverPath?.let(book::readResource)
            if (cover != null) files.write(staging / "cover") { write(cover) }
            return BookEntry(id, book.title, book.author, cover != null)
        } finally {
            book.close()
        }
    }

    private suspend fun install(staging: Path, entry: BookEntry, current: LibrarySnapshot) = withContext(NonCancellable) {
        val destination = directory / entry.id
        // 上次进程若在目录发布后、索引发布前退出，重导入可替换未入索引的孤立目录。
        files.deleteRecursively(destination, mustExist = false)
        files.atomicMove(staging, destination)
        try {
            publish(current.copy(books = listOf(entry) + current.books.filterNot { it.id == entry.id }))
        } catch (error: Exception) {
            files.deleteRecursively(destination, mustExist = false)
            throw error
        }
    }

    /** 已有条目只补原书，旧封面不覆盖；发布失败时恢复原来的历史状态。 */
    private suspend fun restore(staging: Path, entry: BookEntry, current: LibrarySnapshot): BookEntry = withContext(NonCancellable) {
        val destination = directory / entry.id
        val source = bookPath(entry)
        val cover = destination / "cover"
        val hadSource = files.exists(source)
        val hadCover = files.exists(cover)
        var addedCover = false
        files.createDirectories(destination)
        try {
            files.atomicMove(staging / "source.epub", source)
            if (!hadCover && files.exists(staging / "cover")) {
                files.atomicMove(staging / "cover", cover)
                addedCover = true
            }
            val restored = entry.copy(hasCover = hadCover || addedCover, needsCoverCheck = false)
            publish(current.copy(books = current.books.map { if (it.id == entry.id) restored else it }))
            pendingRemovalIds = pendingRemovalIds - entry.id
            restored
        } catch (error: Exception) {
            if (!hadSource) files.delete(source, mustExist = false)
            if (addedCover) files.delete(cover, mustExist = false)
            throw error
        }
    }

    private suspend fun publish(snapshot: LibrarySnapshot) {
        val temporary = directory / "index.xml.tmp"
        try {
            val index = libraryIndex(snapshot).encodeToByteArray()
            if (index.size > MAX_LIBRARY_INDEX_BYTES) throw IOException("书库索引过大")
            files.write(temporary) { write(index) }
            currentCoroutineContext().ensureActive()
            files.atomicMove(temporary, directory / "index.xml")
            cached = snapshot
        } finally {
            files.delete(temporary, mustExist = false)
        }
    }
}

internal class BookMetadataException(message: String) : IllegalArgumentException(message)

private fun requireActiveBooks(snapshot: LibrarySnapshot, ids: Set<String>) {
    val active = snapshot.books.filter { it.removedAt == null }.map { it.id }.toSet()
    if (!active.containsAll(ids)) throw ShelfGroupException("书籍不存在")
}

private fun groupName(name: String, groups: List<ShelfGroup>, exceptId: String? = null): String {
    val normalized = name.trim()
    if (normalized.isEmpty()) throw ShelfGroupException("分组名称不能为空")
    if (groups.any { it.id != exceptId && it.name == normalized }) throw ShelfGroupException("分组名称已存在")
    return normalized
}

private fun tagName(name: String): String {
    val normalized = name.trim()
    if (normalized.isEmpty()) throw ShelfTagException("标签名称不能为空")
    return normalized
}

private fun parseLibraryIndex(xml: String): LibrarySnapshot {
    val document = Parser.xmlParser().setTrackPosition(true).parseInput(xml, "")
    val root = document.children().singleOrNull()
    if (root == null || root.normalName() != "library" || root.attr("version") !in setOf("1", "2", "3", "4", "5") || !root.isExplicitlyClosedTree(xml)) {
        throw IOException("书库索引损坏或版本不受支持")
    }
    val ids = mutableSetOf<String>()
    val version = root.attr("version").toInt()
    val settings = root.children().filter { it.normalName() == "shelf" }
    val allowed = setOfNotNull("book", "shelf".takeIf { version >= 2 }, "group".takeIf { version >= 3 }, "tag".takeIf { version >= 5 })
    if (settings.size > 1 || root.children().any { it.normalName() !in allowed }) {
        throw IOException("书库索引结构损坏")
    }
    val groups = parseGroups(root)
    val tags = parseTags(root)
    val books = root.children().filter { it.normalName() == "book" }.map { parseBook(it, ids, version) }
    if (books.any { book -> book.groupId != null && groups.none { it.id == book.groupId } }) throw IOException("书籍分组不存在")
    val tagIds = tags.map { it.id }.toSet()
    if (books.any { !tagIds.containsAll(it.tagIds) }) throw IOException("书籍标签不存在")
    return LibrarySnapshot(books, settings.singleOrNull()?.let { parsePreferences(it, version) } ?: ShelfPreferences(), groups, tags)
}

private fun parseGroups(root: Element): List<ShelfGroup> {
    val ids = mutableSetOf<String>()
    val names = mutableSetOf<String>()
    return root.children().filter { it.normalName() == "group" }.map { element ->
        val id = element.attr("id")
        val name = element.children().singleOrNull { it.normalName() == "name" }?.wholeText()?.trim()
        val createdAt = element.attr("createdAt").toLongOrNull()
        if (!id.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*")) || !ids.add(id) || name.isNullOrEmpty() || !names.add(name) || createdAt == null) {
            throw IOException("书架分组损坏")
        }
        ShelfGroup(id, name, createdAt)
    }
}

private fun parseTags(root: Element): List<ShelfTag> {
    val ids = mutableSetOf<String>()
    val names = mutableSetOf<String>()
    return root.children().filter { it.normalName() == "tag" }.map { element ->
        val id = element.attr("id")
        val nameElement = element.children().singleOrNull()
        val name = nameElement?.wholeText()?.trim()
        val createdAt = element.attr("createdAt").toLongOrNull()
        if (!id.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*")) || !ids.add(id) ||
            nameElement == null || nameElement.normalName() != "name" || nameElement.children().isNotEmpty() ||
            name.isNullOrEmpty() || !names.add(name) || createdAt == null) {
            throw IOException("书架标签损坏")
        }
        ShelfTag(id, name, createdAt)
    }
}

private fun parseBook(element: Element, ids: MutableSet<String>, version: Int): BookEntry {
    val id = element.attr("id")
    val title = element.children().firstOrNull { it.normalName() == "title" }?.wholeText()
    val author = element.children().firstOrNull { it.normalName() == "author" }?.wholeText()
    if (!id.matches(Regex("[0-9a-f]{64}")) || !ids.add(id) || title == null || author == null) {
        throw IOException("书库条目损坏")
    }
    val hasCover = element.attr("cover") == "true"
    return BookEntry(id, title, author, hasCover,
        element.children().firstOrNull { it.normalName() == "cfi" }?.wholeText()?.takeIf(String::isNotBlank),
        addedAt = if (version >= 2) element.optionalTime("addedAt") else null,
        lastReadAt = if (version >= 2) element.optionalTime("lastReadAt") else null,
        groupId = if (version >= 3) element.attr("group").takeIf(String::isNotEmpty) else null,
        removedAt = if (version >= 4) element.optionalTime("removedAt") else null,
        tagIds = parseBookTagIds(element, version),
        needsCoverCheck = !hasCover && element.attr("coverChecked") != COVER_CHECK_VERSION,
        pageHint = element.children().firstOrNull { it.normalName() == "cfi" }?.let { cfi ->
            val page = cfi.attr("pageIndex").toIntOrNull()?.takeIf { it >= 0 }
            val revision = cfi.attr("contentRevision").takeIf { it == id }
            if (cfi.wholeText().isBlank() || page == null || revision == null) null
            else ReaderPageHint(page, revision, cfi.attr("layoutFingerprint").takeIf(String::isNotBlank),
                cfi.attr("scrollOffset").toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f })
        })
}

private fun parseBookTagIds(element: Element, version: Int): Set<String> {
    val ids = mutableSetOf<String>()
    element.children().filter { it.normalName() == "tag-ref" }.forEach { reference ->
        val id = reference.wholeText()
        if (version < 5 || reference.children().isNotEmpty() || !id.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*")) || !ids.add(id)) {
            throw IOException("书籍标签损坏")
        }
    }
    return ids
}

private fun Element.optionalTime(name: String): Long? {
    if (!hasAttr(name)) return null
    return attr(name).toLongOrNull() ?: throw IOException("书库时间损坏")
}

private fun parsePreferences(element: Element, version: Int): ShelfPreferences {
    if (element.children().any { it.normalName() != "pin" && !(version >= 3 && it.normalName() == "group-ref") }) {
        throw IOException("书架设置损坏")
    }
    return ShelfPreferences(
        sort = ShelfSort.fromValue(element.attr("sort")),
        newBooksFirst = element.booleanAttribute("newBooksFirst"),
        grid = element.booleanAttribute("grid"),
        showTitles = element.booleanAttribute("showTitles"),
        pinnedIds = element.children().filter { it.normalName() == "pin" }.map { it.wholeText() }.distinct(),
        groupOrder = element.children().filter { it.normalName() == "group-ref" }.map { it.wholeText() }.distinct(),
        tagStacking = if (version >= 5) element.optionalBooleanAttribute("tagStacking", default = false) else false,
    )
}

private fun Element.booleanAttribute(name: String): Boolean =
    if (!hasAttr(name)) true else attr(name).toBooleanStrictOrNull() ?: throw IOException("书架设置损坏")

private fun Element.optionalBooleanAttribute(name: String, default: Boolean): Boolean =
    if (!hasAttr(name)) default else attr(name).toBooleanStrictOrNull() ?: throw IOException("书架设置损坏")

private fun libraryIndex(snapshot: LibrarySnapshot): String = buildString {
    append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><library version=\"5\">")
    snapshot.books.forEach { appendBook(it) }
    snapshot.groups.forEach { group ->
        append("<group id=\"").append(group.id).append("\" createdAt=\"").append(group.createdAt).append("\"><name>")
        append(group.name.xmlText()).append("</name></group>")
    }
    snapshot.tags.forEach { tag ->
        append("<tag id=\"").append(tag.id).append("\" createdAt=\"").append(tag.createdAt).append("\"><name>")
        append(tag.name.xmlText()).append("</name></tag>")
    }
    val preferences = snapshot.preferences
    append("<shelf sort=\"").append(preferences.sort.value)
    append("\" newBooksFirst=\"").append(preferences.newBooksFirst)
    append("\" grid=\"").append(preferences.grid).append("\" showTitles=\"").append(preferences.showTitles)
    append("\" tagStacking=\"").append(preferences.tagStacking).append("\">")
    preferences.pinnedIds.forEach { append("<pin>").append(it.xmlText()).append("</pin>") }
    preferences.groupOrder.forEach { append("<group-ref>").append(it.xmlText()).append("</group-ref>") }
    append("</shelf>")
    append("</library>")
}

private fun StringBuilder.appendBook(book: BookEntry) {
    append("<book id=\"").append(book.id).append("\" cover=\"").append(book.hasCover).append('"')
    if (!book.hasCover && !book.needsCoverCheck) append(" coverChecked=\"$COVER_CHECK_VERSION\"")
    book.addedAt?.let { append(" addedAt=\"").append(it).append('"') }
    book.lastReadAt?.let { append(" lastReadAt=\"").append(it).append('"') }
    book.groupId?.let { append(" group=\"").append(it).append('"') }
    book.removedAt?.let { append(" removedAt=\"").append(it).append('"') }
    append('>')
    append("<title>").append(book.title.xmlText()).append("</title><author>").append(book.author.xmlText()).append("</author>")
    book.cfi?.let { cfi ->
        append("<cfi")
        book.pageHint?.let { hint ->
            append(" pageIndex=\"").append(hint.pageIndex).append("\" contentRevision=\"").append(hint.contentRevision).append('"')
            hint.layoutFingerprint?.let { append(" layoutFingerprint=\"").append(it.xmlText().replace("\"", "&quot;")).append('"') }
            hint.scrollOffset?.let { append(" scrollOffset=\"").append(it).append('"') }
        }
        append('>').append(cfi.xmlText()).append("</cfi>")
    }
    book.tagIds.sorted().forEach { append("<tag-ref>").append(it).append("</tag-ref>") }
    append("</book>")
}

private fun String.xmlText(): String = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
