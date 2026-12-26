package dev.composeepub.demo

import dev.composeepub.demo.library.LibraryStore
import dev.composeepub.demo.library.createTxtEpubBytes
import dev.composeepub.demo.library.splitTxtChapters
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import okio.Path.Companion.toOkioPath
import org.junit.Assume.assumeFalse

class DesktopEpubExportTest {
    @Test
    fun 拒绝覆盖另一本原书且保留索引进度和书签() = withFiles { dir, _, target ->
        val store = LibraryStore(dir.toOkioPath())
        val books = listOf("甲", "乙").map { title ->
            val input = target.parentFile.resolve("$title.epub")
            val chapters = splitTxtChapters("正文$title")
            input.writeBytes(createTxtEpubBytes(title, "a".repeat(64), chapters, "2026-12-26T00:00:00Z"))
            val book = store.importBook(input.toOkioPath())
            val cfi = "epubcfi(/6/2[chapter-1]!/4/2/1:1)"
            store.saveProgress(book.id, cfi)
            checkNotNull(store.addBookmark(book.id, cfi, 0, title))
            store.bookPath(book).toFile()
        }
        val before = dir.walkTopDown().filter { it.isFile }.associateWith { it.readBytes() }
        for (selected in listOf(books[1], books[1].resolveSibling("source"))) {
            assertFailsWith<IOException> {
                exportDesktopEpub(dir, books[0], selected) { error("库内原件不能确认覆盖") }
            }
        }
        assertEquals(before.keys, dir.walkTopDown().filter { it.isFile }.toSet())
        before.forEach { (file, bytes) -> assertContentEquals(bytes, file.readBytes(), file.name) }
    }

    @Test
    fun 不向书库内缺失的原件路径写入其他书籍() = withFiles { dir, source, _ ->
        val missing = dir.resolve("B").apply { mkdir() }.resolve("source.epub")
        assertFailsWith<IOException> { exportDesktopEpub(dir, source, missing) { true } }
        assertTrue(missing.parentFile.listFiles()!!.isEmpty())
    }

    @Test
    fun 通过书籍目录的符号链接也不能覆盖原书() = withFiles { dir, source, target ->
        assumeFalse("Windows 创建符号链接可能需要额外权限", System.getProperty("os.name").startsWith("Windows"))
        val other = dir.resolve("B").apply { mkdir() }.resolve("source.epub")
        other.writeText("乙书")
        val alias = target.parentFile.resolve("别名")
        Files.createSymbolicLink(alias.toPath(), other.parentFile.toPath())
        assertFailsWith<IOException> { exportDesktopEpub(dir, source, alias.resolve("source.epub")) { true } }
        assertEquals("乙书", other.readText())
    }

    @Test
    fun 补后缀后按最终文件确认且取消不写入() = withFiles { dir, source, target ->
        val selected = File(target.parentFile, target.nameWithoutExtension)
        assertFalse(exportDesktopEpub(dir, source, selected) { assertEquals(target, it); false })
        assertEquals("原有内容", target.readText())
        assertTrue(exportDesktopEpub(dir, source, selected) { true })
        assertEquals(source.readText(), target.readText())
        assertFalse(selected.exists())
    }

    @Test
    fun 拒绝覆盖原书且复制失败保留已有文件并清理临时文件() = withFiles { dir, source, target ->
        assertFailsWith<IOException> { exportDesktopEpub(dir, source, source) { true } }
        assertEquals("书库内容", source.readText())
        val missing = File(target.parentFile, "不存在.epub")
        assertFailsWith<IOException> { exportDesktopEpub(dir, missing, target) { true } }
        assertEquals("原有内容", target.readText())
        assertEquals(setOf(dir, target), target.parentFile.listFiles()!!.toSet())
    }

    private fun withFiles(test: suspend (File, File, File) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("desktop-export-").toFile()
        try {
            val library = dir.resolve("library")
            val source = library.resolve("A/source.epub").apply { parentFile.mkdirs(); writeText("书库内容") }
            val target = dir.resolve("source.epub").apply { writeText("原有内容") }
            test(library, source, target)
        } finally {
            dir.deleteRecursively()
        }
    }
}
