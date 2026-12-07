package dev.composeepub.demo.library

import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM

class LibraryBookmarksTest {
    @Test
    fun `同书同CFI并发只成功一次且重复不会改写标签或v4索引`() = withDirectory { root ->
        val directory = root / "library"
        var publications = 0
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (target.name == "bookmarks.xml") publications++
                super.atomicMove(source, target)
            }
        }
        val store = LibraryStore(directory, files, now = { 100 })
        val book = store.importBook(writeBook(root / "book.epub", "甲"))
        val cfi = pointInBook(store.bookPath(book), 2)
        val index = FileSystem.SYSTEM.read(directory / "index.xml") { readByteArray() }
        val results = (0 until 24).map { number ->
            async(Dispatchers.Default) { store.addBookmark(book.id, cfi, 0, "标签$number") }
        }.awaitAll().filterNotNull()
        assertEquals(1, results.size)
        assertEquals(1, publications)
        assertEquals(listOf(results.single()), store.bookmarks(book.id))
        assertNull(store.addBookmark(book.id, cfi, 9, "不可覆盖"))
        assertEquals(listOf(results.single()), LibraryStore(directory).bookmarks(book.id))
        assertContentEquals(index, FileSystem.SYSTEM.read(directory / "index.xml") { readByteArray() })
    }

    @Test
    fun `真实文本与图片点书签重建软移除和同SHA恢复后保留`() = withDirectory { root ->
        val directory = root / "library"
        val input = writeBook(root / "book.epub", "甲")
        val store = LibraryStore(directory, now = { 123 })
        val book = store.importBook(input)
        val text = assertNotNull(store.addBookmark(book.id, pointInBook(store.bookPath(book), 2), 0, "甲 & <乙>\n😀"))
        val image = assertNotNull(store.addBookmark(book.id, imageInBook(store.bookPath(book)), 0, "图片"))
        val expected = listOf(text, image)
        assertEquals(expected, LibraryStore(directory).bookmarks(book.id))
        val path = directory / book.id / "bookmarks.xml"
        val bytes = FileSystem.SYSTEM.read(path) { readByteArray() }
        store.removeBooks(setOf(book.id))
        val removed = LibraryStore(directory)
        assertFailsWith<ReaderBookmarkException> { removed.bookmarks(book.id) }
        assertFailsWith<ReaderBookmarkException> { removed.addBookmark(book.id, text.cfi, 0, "失效") }
        assertFailsWith<ReaderBookmarkException> { removed.removeBookmark(book.id, text.id) }
        assertContentEquals(bytes, FileSystem.SYSTEM.read(path) { readByteArray() })
        assertEquals(book, removed.importBook(input))
        assertEquals(expected, removed.bookmarks(book.id))
        assertEquals(expected, LibraryStore(directory).bookmarks(book.id))
    }

    @Test
    fun `跨书读取和删除隔离未知与路径型书籍ID均拒绝`() = withDirectory { root ->
        val directory = root / "library"
        val store = LibraryStore(directory)
        val a = store.importBook(writeBook(root / "a.epub", "甲"))
        val b = store.importBook(writeBook(root / "b.epub", "乙"))
        val cfi = pointInBook(store.bookPath(a), 2)
        val first = assertNotNull(store.addBookmark(a.id, cfi, 0, "甲书"))
        val second = assertNotNull(store.addBookmark(b.id, cfi, 0, "乙书"))
        store.removeBookmark(b.id, first.id)
        assertEquals(listOf(first), store.bookmarks(a.id))
        assertEquals(listOf(second), store.bookmarks(b.id))
        store.removeBookmark(a.id, first.id)
        store.removeBookmark(a.id, first.id)
        assertTrue(store.bookmarks(a.id).isEmpty())
        assertEquals(listOf(second), LibraryStore(directory).bookmarks(b.id))
        for (id in listOf("missing", "../escape", "0".repeat(64))) {
            assertFailsWith<ReaderBookmarkException> { store.bookmarks(id) }
            assertFailsWith<ReaderBookmarkException> { store.addBookmark(id, cfi, 0, "") }
            assertFailsWith<ReaderBookmarkException> { store.removeBookmark(id, second.id) }
        }
        assertFalse(FileSystem.SYSTEM.exists(root / "escape"))
    }

    @Test
    fun `章号优先且章内按解析CFI数值排序并允许尚未解析的真实端点`() = withDirectory { root ->
        val directory = root / "library"
        val store = LibraryStore(directory, now = { 100 })
        val book = store.importBook(writeBook(root / "a.epub", "甲"))
        val nextChapter = assertNotNull(store.addBookmark(book.id, "epubcfi(/6/4!/4/2/1:0)", 1, "下一章"))
        val ten = assertNotNull(store.addBookmark(book.id, pointInBook(store.bookPath(book), 10), 0, "十"))
        val laterNode = assertNotNull(store.addBookmark(book.id, "epubcfi(/6/2!/4/10/1:0)", 0, "后节点"))
        val two = assertNotNull(store.addBookmark(book.id, pointInBook(store.bookPath(book), 2), 0, "二"))
        assertEquals(listOf(two, ten, laterNode, nextChapter), store.bookmarks(book.id))
        assertEquals(listOf(two, ten, laterNode, nextChapter), LibraryStore(directory).bookmarks(book.id))
    }

    @Test
    fun `坏点范围和负章号拒绝且不产生文件合法图片与转义断言可存`() = withDirectory { root ->
        val directory = root / "library"
        val store = LibraryStore(directory)
        val book = store.importBook(writeBook(root / "a.epub", "甲"))
        val invalid = listOf("", "not-cfi", "epubcfi(/6/2!/4/2/1:-1)", "epubcfi(/6/2!/4/2,/1:0,/1:2)",
            "epubcfi(/6/2!/4/2/2:1)", "epubcfi(/6/2!/4/1/2)")
        for (cfi in invalid) assertFailsWith<IllegalArgumentException> { store.addBookmark(book.id, cfi, 0, "坏点") }
        assertFailsWith<IllegalArgumentException> { store.addBookmark(book.id, pointInBook(store.bookPath(book), 2), -1, "坏章号") }
        assertFalse(FileSystem.SYSTEM.exists(directory / book.id / "bookmarks.xml"))
        val cfi = "epubcfi(/6/2[chapter^,one]!/4/2[a^]b!/1]/1:2)"
        val saved = assertNotNull(store.addBookmark(book.id, cfi, 0, "断言"))
        assertEquals(listOf(saved), LibraryStore(directory).bookmarks(book.id))
    }

    @Test
    fun `原子替换失败添加与删除均不发布并清理临时文件`() = withDirectory { root ->
        val directory = root / "library"
        var failPublish = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failPublish && target.name == "bookmarks.xml") throw IOException("模拟书签存储已满")
                super.atomicMove(source, target)
            }
        }
        val store = LibraryStore(directory, files)
        val book = store.importBook(writeBook(root / "a.epub", "甲"))
        val firstCfi = pointInBook(store.bookPath(book), 2)
        failPublish = true
        assertFailsWith<IOException> { store.addBookmark(book.id, firstCfi, 0, "首次失败") }
        assertTrue(store.bookmarks(book.id).isEmpty())
        assertFalse(FileSystem.SYSTEM.exists(directory / book.id / "bookmarks.xml.tmp"))
        failPublish = false
        val first = assertNotNull(store.addBookmark(book.id, firstCfi, 0, "成功"))
        val path = directory / book.id / "bookmarks.xml"
        val bytes = FileSystem.SYSTEM.read(path) { readByteArray() }
        failPublish = true
        assertFailsWith<IOException> { store.addBookmark(book.id, pointInBook(store.bookPath(book), 10), 0, "失败") }
        assertFailsWith<IOException> { store.removeBookmark(book.id, first.id) }
        assertEquals(listOf(first), store.bookmarks(book.id))
        assertEquals(listOf(first), LibraryStore(directory).bookmarks(book.id))
        assertContentEquals(bytes, FileSystem.SYSTEM.read(path) { readByteArray() })
        assertFalse(FileSystem.SYSTEM.exists(directory / book.id / "bookmarks.xml.tmp"))
        failPublish = false
        store.removeBookmark(book.id, first.id)
        assertTrue(LibraryStore(directory).bookmarks(book.id).isEmpty())
    }

    @Test
    fun `损坏截断未来版本身份错误及重复记录保留原字节且不被读写覆盖`() = withDirectory { root ->
        val directory = root / "library"
        val store = LibraryStore(directory)
        val book = store.importBook(writeBook(root / "a.epub", "甲"))
        val cfi = pointInBook(store.bookPath(book), 2)
        val bookmark = assertNotNull(store.addBookmark(book.id, cfi, 0, "原书签"))
        val path = directory / book.id / "bookmarks.xml"
        val valid = FileSystem.SYSTEM.read(path) { readUtf8() }
        val record = valid.substringAfter("<bookmark ").substringBefore("</bookmark>")
        val corrupt = listOf(
            valid.substringBeforeLast("</bookmarks>"), valid.replace("version=\"1\"", "version=\"9\""),
            valid.replace("bookId=\"${book.id}\"", "bookId=\"${"f".repeat(64)}\""),
            valid.replace("</bookmarks>", "<bookmark $record</bookmark></bookmarks>"),
            valid.replace("chapterIndex=\"0\"", "chapterIndex=\"-1\""),
            valid.replace(cfi, "epubcfi(/6/2!/4/2,/1:0,/1:2)"),
            valid.replace("</bookmarks>", "<unknown/></bookmarks>"),
            valid.replace("</label>", "<nested/></label>"),
        )
        for (xml in corrupt) {
            FileSystem.SYSTEM.write(path) { writeUtf8(xml) }
            val error = assertFailsWith<ReaderBookmarkException> { LibraryStore(directory).bookmarks(book.id) }
            assertTrue(error.message.orEmpty().contains("书签"))
            assertFailsWith<ReaderBookmarkException> { store.addBookmark(book.id, cfi, 0, "不可覆盖") }
            assertFailsWith<ReaderBookmarkException> { store.removeBookmark(book.id, bookmark.id) }
            assertEquals(xml, FileSystem.SYSTEM.read(path) { readUtf8() })
            assertFalse(FileSystem.SYSTEM.exists(directory / book.id / "bookmarks.xml.tmp"))
        }
    }

    private fun withDirectory(test: suspend CoroutineScope.(Path) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("reader-bookmarks-test-").toString().toPath()
        try { test(root) } finally { FileSystem.SYSTEM.deleteRecursively(root) }
    }

    private fun writeBook(path: Path, title: String): Path {
        val entries = mapOf(
            "OPS/book.opf" to """<package xmlns:dc="http://purl.org/dc/elements/1.1/">
                <metadata><dc:title>$title</dc:title></metadata>
                <manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/></manifest>
                <spine><itemref idref="chapter"/></spine></package>""".trimIndent(),
            "OPS/chapter.xhtml" to "<html><body><p id=\"text\">abcdefghijklmnop</p><img id=\"picture\" src=\"picture.png\"/></body></html>",
        )
        ZipOutputStream(java.io.File(path.toString()).outputStream()).use { zip ->
            for ((name, text) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.encodeToByteArray())
                zip.closeEntry()
            }
        }
        return path
    }

    private fun pointInBook(path: Path, offset: Int): String {
        val book = EpubBook.open(path)
        return try {
            val chapter = book.loadChapter(0)
            checkNotNull(ChapterCfiIndex(chapter).pointAt(chapter.resolveFragment("text") + 0, offset))
        }
        finally { book.close() }
    }

    private fun imageInBook(path: Path): String {
        val book = EpubBook.open(path)
        return try {
            val chapter = book.loadChapter(0)
            checkNotNull(ChapterCfiIndex(chapter).pointAt(chapter.resolveFragment("picture")))
        }
        finally { book.close() }
    }
}
