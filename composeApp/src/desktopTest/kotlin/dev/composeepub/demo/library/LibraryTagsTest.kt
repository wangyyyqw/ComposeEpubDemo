package dev.composeepub.demo.library

import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Buffer
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.ForwardingSink
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.SYSTEM

class LibraryTagsTest {
    @Test
    fun `v4迁移保留完整书库字段且读取不落盘首次写入升为v5`() = withDirectory { root ->
        val directory = root / "library"
        var time = 100L
        val store = LibraryStore(directory, now = { time })
        val active = store.importBook(writeBook(root / "active.epub", "在架书", "作者甲"))
        val removed = store.importBook(writeBook(root / "removed.epub", "软移除书", "作者乙"))
        val group = store.createGroup("阅读中", active.id)
        val emptyGroup = store.createGroup("空分组")
        val cfi = "epubcfi(/6/2!/4/2/1:17)"
        store.saveProgress(active.id, cfi, markRead = true)
        store.saveProgress(removed.id, cfi, markRead = true)
        store.updateBookMetadata(active.id, "修订 & <书名>", "修订作者")
        store.updatePreferences { it.copy(sort = ShelfSort.Title, newBooksFirst = false, grid = false, showTitles = false, tagStacking = true,
            pinnedIds = listOf(removed.id, active.id)) }
        store.setGroupOrder(listOf(emptyGroup.id, group.id))
        time = 200
        store.removeBooks(setOf(removed.id))
        val expected = store.snapshot()
        val original = FileSystem.SYSTEM.read(store.bookPath(active)) { readByteArray() }
        val index = directory / "index.xml"
        val v4Xml = FileSystem.SYSTEM.read(index) { readUtf8() }
            .replace("version=\"5\"", "version=\"4\"")
            .replace(" tagStacking=\"true\"", "")
        FileSystem.SYSTEM.write(index) {
            writeUtf8(v4Xml)
        }
        val legacyBytes = FileSystem.SYSTEM.read(index) { readByteArray() }

        val migrated = LibraryStore(directory, now = { 999 })
        val expectedV4 = expected.copy(preferences = expected.preferences.copy(tagStacking = false))
        assertEquals(expectedV4, migrated.snapshot())
        assertContentEquals(legacyBytes, FileSystem.SYSTEM.read(index) { readByteArray() })
        assertTrue(FileSystem.SYSTEM.exists(migrated.bookPath(active)))
        assertFalse(FileSystem.SYSTEM.exists(migrated.bookPath(removed)))

        val tag = migrated.createTag("科幻 & <奇幻>")
        assertEquals(999L, tag.createdAt)
        val v5 = FileSystem.SYSTEM.read(index) { readUtf8() }
        assertTrue(v5.contains("version=\"5\""))
        assertTrue(v5.contains("tagStacking=\"false\""))
        assertEquals(expectedV4.copy(tags = listOf(tag)), LibraryStore(directory).snapshot())

        migrated.updatePreferences { it.copy(tagStacking = true) }
        assertTrue(FileSystem.SYSTEM.read(index) { readUtf8() }.contains("tagStacking=\"true\""))
        val expectedStacked = expectedV4.copy(preferences = expectedV4.preferences.copy(tagStacking = true), tags = listOf(tag))
        assertEquals(expectedStacked, LibraryStore(directory).snapshot())

        val missingStacking = FileSystem.SYSTEM.read(index) { readUtf8() }.replace(" tagStacking=\"true\"", "")
        FileSystem.SYSTEM.write(index) { writeUtf8(missingStacking) }
        val missingStackingBytes = FileSystem.SYSTEM.read(index) { readByteArray() }
        assertEquals(expectedV4.copy(tags = listOf(tag)), LibraryStore(directory).snapshot())
        assertContentEquals(missingStackingBytes, FileSystem.SYSTEM.read(index) { readByteArray() })

        val invalidStacking = missingStacking.replace("<shelf ", "<shelf tagStacking=\"invalid\" ")
        FileSystem.SYSTEM.write(index) { writeUtf8(invalidStacking) }
        val invalidStackingBytes = FileSystem.SYSTEM.read(index) { readByteArray() }
        assertFailsWith<IOException> { LibraryStore(directory).snapshot() }
        assertContentEquals(invalidStackingBytes, FileSystem.SYSTEM.read(index) { readByteArray() })
        assertContentEquals(original, FileSystem.SYSTEM.read(migrated.bookPath(active)) { readByteArray() })
        for (book in listOf(active, removed)) assertContentEquals(tagTestCover, migrated.cover(book))
    }

    @Test
    fun `新增同名复用多标签去重空选择与无变化不发布`() = withDirectory { root ->
        val directory = root / "library"
        var publications = 0
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (target == directory / "index.xml") publications++
                super.atomicMove(source, target)
            }
        }
        val store = LibraryStore(directory, files, now = { 100 })
        val book = store.importBook(writeBook(root / "book.epub", "书", "作者"))
        publications = 0

        val fiction = store.createTag("  科幻 ")
        assertEquals(fiction, store.createTag("科幻"))
        assertEquals(1, publications)
        val saved = store.setBookTags(book.id, setOf(fiction.id, fiction.id), listOf(" 收藏 ", "科幻", "收藏"))
        assertEquals(setOf(fiction.id, store.snapshot().tags.single { it.name == "收藏" }.id), saved.tagIds)
        assertEquals(2, store.snapshot().tags.size)
        assertEquals(2, publications)
        assertEquals(saved, LibraryStore(directory).books().single())

        store.setBookTags(book.id, saved.tagIds.reversed().toSet(), listOf(" 科幻 ", "收藏"))
        store.renameTag(fiction.id, " 科幻 ")
        store.deleteTag("missing")
        assertEquals(2, publications)
        val cleared = store.setBookTags(book.id, emptySet())
        assertTrue(cleared.tagIds.isEmpty())
        assertEquals(3, publications)
        store.setBookTags(book.id, emptySet())
        assertEquals(3, publications)
        assertEquals(2, store.snapshot().tags.size)
        val differentlyCased = store.createTag("Science")
        assertTrue(differentlyCased.id != store.createTag("science").id)
    }

    @Test
    fun `无效新名标签或书籍不留下标签和半关联`() = withDirectory { root ->
        val directory = root / "library"
        val store = LibraryStore(directory)
        val book = store.importBook(writeBook(root / "book.epub", "书", "作者"))
        val removed = store.importBook(writeBook(root / "removed.epub", "软移除书", "作者"))
        store.removeBooks(setOf(removed.id))
        val existing = store.createTag("已有")
        store.setBookTags(book.id, setOf(existing.id))
        val previous = store.snapshot()
        val bytes = FileSystem.SYSTEM.read(directory / "index.xml") { readByteArray() }

        assertFailsWith<ShelfTagException> { store.setBookTags(book.id, setOf(existing.id), listOf("新建", " \t ")) }
        assertFailsWith<ShelfTagException> { store.setBookTags(book.id, setOf("missing"), listOf("新建")) }
        assertFailsWith<ShelfTagException> { store.setBookTags("missing", emptySet(), listOf("新建")) }
        assertFailsWith<ShelfTagException> { store.setBookTags(book.id, emptySet(), listOf("  ")) }
        assertFailsWith<ShelfTagException> { store.setBookTags(removed.id, emptySet(), listOf("新建")) }
        assertFailsWith<ShelfTagException> { store.createTag(" \t ") }

        assertEquals(previous, store.snapshot())
        assertEquals(previous, LibraryStore(directory).snapshot())
        assertContentEquals(bytes, FileSystem.SYSTEM.read(directory / "index.xml") { readByteArray() })
        assertFalse(FileSystem.SYSTEM.exists(directory / "index.xml.tmp"))
    }

    @Test
    fun `重命名保留标签身份并删除清除活跃和软移除书籍关联`() = withDirectory { root ->
        val directory = root / "library"
        val store = LibraryStore(directory, now = { 123 })
        val active = store.importBook(writeBook(root / "active.epub", "在架书", "作者甲"))
        val removed = store.importBook(writeBook(root / "removed.epub", "软移除书", "作者乙"))
        val rename = store.createTag("科幻")
        val conflict = store.createTag("历史")
        val kept = store.createTag("待读")
        store.setBookTags(active.id, setOf(rename.id, kept.id))
        store.setBookTags(removed.id, setOf(rename.id, conflict.id))
        store.removeBooks(setOf(removed.id))
        val original = FileSystem.SYSTEM.read(store.bookPath(active)) { readByteArray() }

        store.renameTag(rename.id, "  科学幻想 ")
        assertEquals(rename.copy(name = "科学幻想"), store.snapshot().tags.first { it.id == rename.id })
        assertEquals(setOf(rename.id, kept.id), store.snapshot().books.first { it.id == active.id }.tagIds)
        assertEquals(setOf(rename.id, conflict.id), store.snapshot().books.first { it.id == removed.id }.tagIds)
        val beforeInvalidRename = store.snapshot()
        assertFailsWith<ShelfTagException> { store.renameTag(rename.id, "历史") }
        assertFailsWith<ShelfTagException> { store.renameTag(rename.id, " ") }
        assertFailsWith<ShelfTagException> { store.renameTag("missing", "新名") }
        assertEquals(beforeInvalidRename, store.snapshot())

        store.deleteTag(rename.id)
        store.deleteTag(rename.id)
        val restarted = LibraryStore(directory)
        val saved = restarted.snapshot()
        assertEquals(listOf(conflict, kept), saved.tags)
        assertEquals(setOf(kept.id), saved.books.first { it.id == active.id }.tagIds)
        assertEquals(setOf(conflict.id), saved.books.first { it.id == removed.id }.tagIds)
        assertEquals(beforeInvalidRename.copy(
            books = beforeInvalidRename.books.map { it.copy(tagIds = it.tagIds - rename.id) },
            tags = listOf(conflict, kept),
        ), saved)
        assertContentEquals(original, FileSystem.SYSTEM.read(store.bookPath(active)) { readByteArray() })
        for (book in listOf(active, removed)) assertContentEquals(tagTestCover, restarted.cover(book))
    }

    @Test
    fun `软移除重导恢复标签且全局删除后恢复不会复活`() = withDirectory { root ->
        val directory = root / "library"
        val input = writeBook(root / "book.epub", "同一本", "作者")
        val store = LibraryStore(directory)
        val book = store.importBook(input)
        val tag = store.createTag("保留")
        store.setBookTags(book.id, setOf(tag.id))
        store.removeBooks(setOf(book.id))
        assertEquals(setOf(tag.id), store.retainedBooks().single().tagIds)
        assertEquals(setOf(tag.id), LibraryStore(directory).importBook(input).tagIds)

        val restarted = LibraryStore(directory)
        restarted.removeBooks(setOf(book.id))
        restarted.deleteTag(tag.id)
        assertTrue(restarted.retainedBooks().single().tagIds.isEmpty())
        assertTrue(LibraryStore(directory).importBook(input).tagIds.isEmpty())
        assertTrue(LibraryStore(directory).snapshot().tags.isEmpty())
    }

    @Test
    fun `原子发布失败时新增改名删除与整书分配均保留内存磁盘旧值`() = withDirectory { root ->
        val directory = root / "library"
        var failPublish = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failPublish && target == directory / "index.xml") throw IOException("模拟存储已满")
                super.atomicMove(source, target)
            }
        }
        val store = LibraryStore(directory, files)
        val book = store.importBook(writeBook(root / "book.epub", "书", "作者"))
        val removed = store.importBook(writeBook(root / "removed.epub", "软移除书", "作者"))
        val tag = store.createTag("旧名")
        val kept = store.createTag("保留")
        store.setBookTags(book.id, setOf(tag.id, kept.id))
        store.setBookTags(removed.id, setOf(tag.id))
        store.saveProgress(book.id, "epubcfi(/6/2!/4/2/1:2)", markRead = true)
        store.createGroup("原分组", book.id)
        store.updatePreferences { it.togglePinned(book.id) }
        store.removeBooks(setOf(removed.id))
        val previous = store.snapshot()
        val bytes = FileSystem.SYSTEM.read(directory / "index.xml") { readByteArray() }
        val original = FileSystem.SYSTEM.read(store.bookPath(book)) { readByteArray() }
        failPublish = true
        val actions = listOf<suspend () -> Unit>(
            { store.createTag("新建失败"); Unit },
            { store.renameTag(tag.id, "改名失败") },
            { store.deleteTag(tag.id) },
            { store.setBookTags(book.id, setOf(kept.id), listOf("关联失败")); Unit },
            { store.setBookTags(book.id, emptySet()); Unit },
        )
        for (action in actions) {
            assertFailsWith<IOException> { action() }
            assertEquals(previous, store.snapshot())
            assertEquals(previous, LibraryStore(directory).snapshot())
            assertContentEquals(bytes, FileSystem.SYSTEM.read(directory / "index.xml") { readByteArray() })
            assertFalse(FileSystem.SYSTEM.exists(directory / "index.xml.tmp"))
        }
        assertContentEquals(original, FileSystem.SYSTEM.read(store.bookPath(book)) { readByteArray() })
        for (entry in listOf(book, removed)) assertContentEquals(tagTestCover, store.cover(entry))
        failPublish = false
        assertEquals(setOf(kept.id), store.setBookTags(book.id, setOf(kept.id)).tagIds)
    }

    @Test
    fun `索引临时文件写入期间取消不会发布且清理临时索引`() = withDirectory { root ->
        val directory = root / "library"
        val writing = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val temporary = directory / "index.xml.tmp"
        var blockWrites = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun sink(file: Path, mustCreate: Boolean): Sink {
                val sink = super.sink(file, mustCreate)
                if (!blockWrites || file != temporary) return sink
                return object : ForwardingSink(sink) {
                    override fun write(source: Buffer, byteCount: Long) {
                        writing.complete(Unit)
                        check(release.await(5, TimeUnit.SECONDS))
                        super.write(source, byteCount)
                    }
                }
            }
        }
        val store = LibraryStore(directory, files)
        val book = store.importBook(writeBook(root / "book.epub", "书", "作者"))
        val previous = store.snapshot()
        val bytes = FileSystem.SYSTEM.read(directory / "index.xml") { readByteArray() }
        blockWrites = true
        val updating = async { store.setBookTags(book.id, emptySet(), listOf("取消标签")) }
        try {
            withTimeout(5_000) { writing.await() }
        } finally {
            updating.cancel()
            release.countDown()
            updating.cancelAndJoin()
        }

        assertFailsWith<CancellationException> { updating.await() }
        assertEquals(previous, store.snapshot())
        assertEquals(previous, LibraryStore(directory).snapshot())
        assertContentEquals(bytes, FileSystem.SYSTEM.read(directory / "index.xml") { readByteArray() })
        assertFalse(FileSystem.SYSTEM.exists(temporary))
    }

    private fun withDirectory(test: suspend CoroutineScope.(Path) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("reader-tags-test-").toString().toPath()
        try { test(root) } finally { FileSystem.SYSTEM.deleteRecursively(root) }
    }

    private fun writeBook(path: Path, title: String, author: String): Path {
        val entries = mapOf(
            "OPS/book.opf" to """
                <package xmlns:dc="http://purl.org/dc/elements/1.1/">
                  <metadata><dc:title>$title</dc:title><dc:creator>$author</dc:creator></metadata>
                  <manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>
                    <item id="cover" href="cover.png" media-type="image/png" properties="cover-image"/></manifest>
                  <spine><itemref idref="chapter"/></spine>
                </package>
            """.trimIndent().encodeToByteArray(),
            "OPS/chapter.xhtml" to "<html><body><p>正文</p></body></html>".encodeToByteArray(),
            "OPS/cover.png" to tagTestCover,
        )
        ZipOutputStream(java.io.File(path.toString()).outputStream()).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return path
    }
}

private val tagTestCover = java.util.Base64.getDecoder().decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a5x8AAAAASUVORK5CYII=",
)
