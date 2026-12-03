package dev.composeepub.demo.library

import dev.composeepub.demo.epub.EpubBook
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Buffer
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.ForwardingSource
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Source
import okio.SYSTEM

class LibraryStoreTest {
    @Test
    fun `两本真实EPUB及封面进度在重建书库后保留且关闭阅读不删原书`() = withDirectory { root ->
        val first = writeBook(root / "first.epub", "甲 &amp; 乙", "作者甲")
        val second = writeBook(root / "second.epub", "第二本", "作者乙")
        val directory = root / "library"
        val store = LibraryStore(directory)
        val a = store.importBook(first)
        val b = store.importBook(second)
        assertEquals(FileSystem.SYSTEM.read(first) { readByteArray() }.toByteString().sha256().hex(), a.id)
        assertEquals("甲 & 乙", a.title)
        assertEquals("作者甲", a.author)
        assertContentEquals(cover, store.cover(a))
        val cfi = "epubcfi(/6/2[chapter^&id]!/4/2/1:7)"
        store.saveProgress(a.id, cfi)

        EpubBook.open(store.bookPath(a)).also { assertEquals("甲 & 乙", it.title) }.close()
        assertTrue(FileSystem.SYSTEM.exists(store.bookPath(a)))
        val restarted = LibraryStore(directory)
        assertEquals(listOf(b, a.copy(cfi = cfi)), restarted.books())
        assertContentEquals(cover, restarted.cover(a))
        assertTrue(FileSystem.SYSTEM.exists(first))
    }

    @Test
    fun `相同SHA去重并在首次和重复导入后都消费临时输入`() = withDirectory { root ->
        val first = writeBook(root / "input.epub", "同一本", "作者")
        val second = root / "another-name.epub"
        FileSystem.SYSTEM.copy(first, second)
        val store = LibraryStore(root / "library")
        var releases = 0
        val a = store.importBook(first, cleanup = { releases++; FileSystem.SYSTEM.delete(first) })
        val b = store.importBook(second, cleanup = { releases++; FileSystem.SYSTEM.delete(second) })
        assertEquals(a, b)
        assertEquals(2, releases)
        assertEquals(listOf(a), LibraryStore(root / "library").books())
        assertEquals(setOf(a.id, "index.xml"), FileSystem.SYSTEM.list(root / "library").map { it.name }.toSet())
    }

    @Test
    fun `坏书导入没有索引或半条目且消费临时输入`() = withDirectory { root ->
        val input = root / "broken.epub"
        FileSystem.SYSTEM.write(input) { writeUtf8("不是ZIP") }
        val directory = root / "library"
        val store = LibraryStore(directory)
        var released = false
        assertFailsWith<IOException> {
            store.importBook(input, cleanup = { released = true; FileSystem.SYSTEM.delete(input) })
        }
        assertTrue(released)
        assertTrue(store.books().isEmpty())
        assertTrue(FileSystem.SYSTEM.list(directory).isEmpty())
    }

    @Test
    fun `导入取消关闭输入清理暂存且不发布书籍`() = withDirectory { root ->
        val input = writeBook(root / "input.epub", "取消示例", "作者")
        val reading = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        var closed = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun source(file: Path): Source {
                val source = super.source(file)
                if (file != input) return source
                return object : ForwardingSource(source) {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        reading.complete(Unit)
                        check(release.await(5, TimeUnit.SECONDS))
                        return super.read(sink, byteCount)
                    }
                    override fun close() { closed = true; super.close() }
                }
            }
        }
        val store = LibraryStore(root / "library", files)
        var cleaned = false
        val importing = async { store.importBook(input, cleanup = { cleaned = true }) }
        try {
            withTimeout(5_000) { reading.await() }
        } finally {
            importing.cancel()
            release.countDown()
            importing.cancelAndJoin()
        }
        assertTrue(closed)
        assertTrue(cleaned)
        assertTrue(store.books().isEmpty())
        assertTrue(FileSystem.SYSTEM.list(root / "library").isEmpty())
    }

    @Test
    fun `索引原子替换失败保留旧书和进度并移除新书文件`() = withDirectory { root ->
        val directory = root / "library"
        var failPublish = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failPublish && target == directory / "index.xml") throw IOException("模拟存储已满")
                super.atomicMove(source, target)
            }
        }
        val store = LibraryStore(directory, files)
        val original = store.importBook(writeBook(root / "first.epub", "原书", "作者"))
        failPublish = true
        assertFailsWith<IOException> { store.importBook(writeBook(root / "second.epub", "新书", "作者")) }
        assertFailsWith<IOException> { store.saveProgress(original.id, "epubcfi(/4/2!/4/2/1:2)") }
        assertEquals(listOf(original), store.books())
        assertEquals(listOf(original), LibraryStore(directory).books())
        assertEquals(setOf(original.id, "index.xml"), FileSystem.SYSTEM.list(directory).map { it.name }.toSet())
    }

    @Test
    fun `损坏或未来版本索引不被空书库覆盖且失败仍释放临时输入`() = withDirectory { root ->
        val directory = root / "library"
        FileSystem.SYSTEM.createDirectories(directory)
        val input = writeBook(root / "input.epub", "新书", "作者")
        for (xml in listOf("<library version='1'><book>", "<library version='2'></library>")) {
            FileSystem.SYSTEM.write(directory / "index.xml") { writeUtf8(xml) }
            val store = LibraryStore(directory)
            var cleaned = false
            assertFailsWith<IOException> { store.importBook(input, cleanup = { cleaned = true }) }
            assertTrue(cleaned)
            assertEquals(xml, FileSystem.SYSTEM.read(directory / "index.xml") { readUtf8() })
            assertEquals(listOf("index.xml"), FileSystem.SYSTEM.list(directory).map { it.name })
        }
    }

    @Test
    fun `显示文件名不会覆盖暂存封面且重启清理未发布暂存`() = withDirectory { root ->
        val directory = root / "library"
        val entry = LibraryStore(directory).importBook(writeBook(root / "input.epub", "真实书名", "作者"), "cover")
        FileSystem.SYSTEM.createDirectories(directory / ".import-abandoned")
        FileSystem.SYSTEM.write(directory / ".import-abandoned" / "partial") { writeByte(1) }
        val restarted = LibraryStore(directory)
        assertEquals(listOf(entry), restarted.books())
        assertFalse(FileSystem.SYSTEM.exists(directory / ".import-abandoned"))
        assertContentEquals(cover, restarted.cover(entry))
        EpubBook.open(restarted.bookPath(entry)).close()
    }

    private fun withDirectory(test: suspend kotlinx.coroutines.CoroutineScope.(Path) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("reader-library-test-").toString().toPath()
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
            "OPS/chapter.xhtml" to "<html><body><p>真正的正文</p></body></html>".encodeToByteArray(),
            "OPS/cover.png" to cover,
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

private val cover = java.util.Base64.getDecoder().decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a5x8AAAAASUVORK5CYII=",
)
