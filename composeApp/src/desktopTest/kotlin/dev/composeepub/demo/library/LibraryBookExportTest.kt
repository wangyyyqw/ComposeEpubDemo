package dev.composeepub.demo.library

import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

class LibraryBookExportTest {
    @Test
    fun `导出复制原书字节且不改变书库索引进度或原文件`() = withLibrary { root, library ->
        val source = writeEpub(root / "input.epub")
        val entry = library.importBook(source)
        val cfi = "epubcfi(/6/2[chapter]!/4/2/1:9)"
        library.saveProgress(entry.id, cfi)
        val beforeSnapshot = library.snapshot()
        val beforeIndex = FileSystem.SYSTEM.read(root / "library" / "index.xml") { readByteArray() }
        val beforeOriginal = FileSystem.SYSTEM.read(library.bookPath(entry)) { readByteArray() }
        val output = root / "exported.epub"
        var offeredName: String? = null

        val result = LibraryBookExport(library) { path, name ->
            offeredName = name
            FileSystem.SYSTEM.copy(path, output)
            true
        }.export(entry)

        assertEquals(LibraryBookExportResult.Saved, result)
        assertEquals("导出_书名.epub", offeredName)
        assertContentEquals(beforeOriginal, FileSystem.SYSTEM.read(output) { readByteArray() })
        assertContentEquals(beforeOriginal, FileSystem.SYSTEM.read(library.bookPath(entry)) { readByteArray() })
        assertContentEquals(beforeIndex, FileSystem.SYSTEM.read(root / "library" / "index.xml") { readByteArray() })
        assertEquals(beforeSnapshot, library.snapshot())
        assertEquals(cfi, library.books().single().cfi)
    }

    @Test
    fun `取消和软移除均不写目标且软移除书籍不会弹出保存器`() = withLibrary { root, library ->
        val entry = library.importBook(writeEpub(root / "input.epub", "书名"))
        val snapshot = library.snapshot()
        var offered = 0
        val exporter = LibraryBookExport(library) { _, _ -> offered++; false }

        assertEquals(LibraryBookExportResult.Cancelled, exporter.export(entry))
        assertEquals(snapshot, library.snapshot())
        library.removeBooks(setOf(entry.id))
        val removed = LibraryBookExport(library) { _, _ -> offered++; true }.export(entry)

        assertTrue(removed is LibraryBookExportResult.Failed)
        assertEquals(1, offered)
        assertFalse(FileSystem.SYSTEM.exists(root / "exported.epub"))
    }

    @Test
    fun `文件名替换路径危险字符并始终包含扩展名`() {
        assertEquals("_CON.epub", epubExportFileName("CON"))
        assertEquals("_CON.txt.epub", epubExportFileName("CON.txt"))
        assertEquals("书_名.epub", epubExportFileName("书/名"))
        assertEquals("未命名书籍.epub", epubExportFileName("   "))
        assertTrue(epubExportFileName("x".repeat(100)).endsWith(".epub"))
    }

    private fun withLibrary(test: suspend (Path, LibraryStore) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("library-book-export-").toString().toPath()
        try {
            test(root, LibraryStore(root / "library"))
        } finally {
            FileSystem.SYSTEM.deleteRecursively(root)
        }
    }

    private fun writeEpub(path: Path, title: String = "导出/书名"): Path {
        val entries = mapOf(
            "mimetype" to "application/epub+zip".encodeToByteArray(),
            "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".encodeToByteArray(),
            "OPS/book.opf" to """<package xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata><dc:title>$title</dc:title><dc:creator>作者</dc:creator></metadata><manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="chapter"/></spine></package>""".encodeToByteArray(),
            "OPS/chapter.xhtml" to "<html><body><p>正文</p></body></html>".encodeToByteArray(),
        )
        ZipOutputStream(java.io.File(path.toString()).outputStream()).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return path
    }
}
