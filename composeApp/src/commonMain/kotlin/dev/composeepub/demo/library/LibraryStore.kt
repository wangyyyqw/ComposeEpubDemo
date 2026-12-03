package dev.composeepub.demo.library

import com.fleeksoft.ksoup.parser.Parser
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.MAX_EPUB_FILE_BYTES
import dev.composeepub.demo.epub.MAX_EPUB_RESOURCE_BYTES
import dev.composeepub.demo.epub.isExplicitlyClosedTree
import kotlin.random.Random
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

/** 单个应用实例串行维护版本化 XML 索引；原书先验证，再以目录和索引原子替换发布。 */
internal class LibraryStore(
    private val directory: Path,
    private val files: FileSystem = FileSystem.SYSTEM,
) {
    private val mutex = Mutex()
    private var cached: List<BookEntry>? = null

    fun bookPath(book: BookEntry): Path = directory / book.id / "source.epub"

    suspend fun books(): List<BookEntry> = withContext(Dispatchers.IO) {
        mutex.withLock { load() }
    }

    suspend fun cover(book: BookEntry): ByteArray? = withContext(Dispatchers.IO) {
        if (!book.hasCover) return@withContext null
        val path = directory / book.id / "cover"
        val size = files.metadataOrNull(path)?.size ?: return@withContext null
        if (size !in 0..MAX_EPUB_RESOURCE_BYTES) return@withContext null
        files.read(path) { readByteArray() }
    }

    /** 无论去重、失败还是取消，平台交付的临时输入都在此处消费并释放。 */
    suspend fun importBook(source: Path, displayName: String = source.name, cleanup: () -> Unit = {}): BookEntry {
        try {
            return withContext(Dispatchers.IO) {
                mutex.withLock { import(source, displayName) }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { cleanup() }
        }
    }

    suspend fun saveProgress(id: String, cfi: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = load()
            val entry = current.firstOrNull { it.id == id } ?: return@withLock
            if (entry.cfi == cfi) return@withLock
            publish(current.map { if (it.id == id) it.copy(cfi = cfi) else it })
        }
    }

    private fun load(): List<BookEntry> {
        cached?.let { return it }
        files.createDirectories(directory)
        files.list(directory).filter { it.name.startsWith(".import-") }.forEach { files.deleteRecursively(it) }
        val index = directory / "index.xml"
        val loaded = if (files.exists(index)) {
            val size = files.metadata(index).size ?: throw IOException("无法读取书库索引")
            if (size > 4L * 1024 * 1024) throw IOException("书库索引过大")
            parseLibraryIndex(files.read(index) { readUtf8() })
        } else emptyList()
        cached = loaded
        return loaded
    }

    private suspend fun import(source: Path, displayName: String): BookEntry {
        val current = load()
        val staging = directory / ".import-${Random.nextLong().toString(16)}"
        files.createDirectories(staging, mustCreate = true)
        try {
            val name = displayName.substringAfterLast('/').substringAfterLast('\\')
                .takeUnless { it.isBlank() || it == "." || it == ".." } ?: "未命名书籍.epub"
            val inputDirectory = staging / "input"
            files.createDirectory(inputDirectory)
            val input = inputDirectory / name
            val id = copyAndHash(source, input)
            val existing = current.firstOrNull { it.id == id }
            if (existing != null && files.exists(bookPath(existing))) return existing
            val entry = inspect(input, id, staging).copy(cfi = existing?.cfi)
            val original = staging / "source.epub"
            files.atomicMove(input, original)
            files.delete(inputDirectory)
            currentCoroutineContext().ensureActive()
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
                var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer, 8192)
                    if (count == -1L) break
                    total += count
                    if (total > MAX_EPUB_FILE_BYTES) throw IOException("EPUB 文件超过 512 MiB")
                    output.write(buffer, count)
                }
            }
        }
        return hash.hash.hex()
    }

    private fun inspect(source: Path, id: String, staging: Path): BookEntry {
        val book = EpubBook.open(source)
        try {
            book.loadChapter(0)
            val cover = book.coverPath?.let(book::readResource)
            if (cover != null) files.write(staging / "cover") { write(cover) }
            return BookEntry(id, book.title, book.author, cover != null)
        } finally {
            book.close()
        }
    }

    private suspend fun install(staging: Path, entry: BookEntry, current: List<BookEntry>) = withContext(NonCancellable) {
        val destination = directory / entry.id
        // 上次进程若在目录发布后、索引发布前退出，重导入可替换未入索引的孤立目录。
        files.deleteRecursively(destination, mustExist = false)
        files.atomicMove(staging, destination)
        try {
            publish(listOf(entry) + current.filterNot { it.id == entry.id })
        } catch (error: Exception) {
            files.deleteRecursively(destination, mustExist = false)
            throw error
        }
    }

    private fun publish(entries: List<BookEntry>) {
        val temporary = directory / "index.xml.tmp"
        try {
            files.write(temporary) { writeUtf8(libraryIndex(entries)) }
            files.atomicMove(temporary, directory / "index.xml")
            cached = entries
        } finally {
            files.delete(temporary, mustExist = false)
        }
    }
}

private fun parseLibraryIndex(xml: String): List<BookEntry> {
    val document = Parser.xmlParser().setTrackPosition(true).parseInput(xml, "")
    val root = document.children().singleOrNull()
    if (root == null || root.normalName() != "library" || root.attr("version") != "1" || !root.isExplicitlyClosedTree(xml)) {
        throw IOException("书库索引损坏或版本不受支持")
    }
    val ids = mutableSetOf<String>()
    return root.children().map { element ->
        val id = element.attr("id")
        val title = element.children().firstOrNull { it.normalName() == "title" }?.wholeText()
        val author = element.children().firstOrNull { it.normalName() == "author" }?.wholeText()
        if (element.normalName() != "book" || !id.matches(Regex("[0-9a-f]{64}")) || !ids.add(id) || title.isNullOrBlank() || author == null) {
            throw IOException("书库条目损坏")
        }
        BookEntry(id, title, author, element.attr("cover") == "true",
            element.children().firstOrNull { it.normalName() == "cfi" }?.wholeText()?.takeIf(String::isNotBlank))
    }
}

private fun libraryIndex(entries: List<BookEntry>): String = buildString {
    append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><library version=\"1\">")
    for (book in entries) {
        append("<book id=\"").append(book.id).append("\" cover=\"").append(book.hasCover).append("\">")
        append("<title>").append(book.title.xmlText()).append("</title><author>").append(book.author.xmlText()).append("</author>")
        book.cfi?.let { append("<cfi>").append(it.xmlText()).append("</cfi>") }
        append("</book>")
    }
    append("</library>")
}

private fun String.xmlText(): String = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
