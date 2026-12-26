package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.library.LibraryStore
import dev.composeepub.demo.position.progressBookEntries
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import okio.ByteString.Companion.toByteString
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 经真实书库、EPUB、偏好磁盘和 Picker 入口验证设置保存与阅读生命周期。 */
class ReaderPickerTest {
    @Test
    fun 导出互斥且保存失败后可重试() = withPicker { fixture ->
        val book = fixture.library.importBook(writePickerEpub(fixture.directory.parent!!, "原书.epub", "正文"))
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val picker = ReaderPicker(fixture.scope, fixture.library, { null }, fixture.directory / "images", fixture.store,
            exportEpub = { _, _ ->
                calls++
                release.await()
                if (calls == 1) throw IOException("写入失败")
                true
            })
        picker.loadLibrary()
        awaitPicker { picker.shelf.ready && picker.shelf.loading == null }
        picker.exportBook(book)
        picker.exportBook(book)
        assertEquals(book.id, picker.shelf.bookExportingId)
        release.complete(Unit)
        awaitPicker { picker.shelf.loading == null }
        assertEquals(1, calls)
        assertTrue(assertNotNull(picker.shelf.bookExportMessage).text.contains("写入失败"))
        assertNull(picker.shelf.bookExportingId)
        picker.exportBook(book)
        awaitPicker { picker.shelf.loading == null }
        assertEquals(2, calls)
        assertEquals(BookExportMessage(book.id, "EPUB 已导出，书库未改变。"), picker.shelf.bookExportMessage)
    }

    @Test
    fun `单个TXT确认前只展示章名确认后才转换并入架`() = withPicker { fixture ->
        val source = writePickerTxt(fixture.directory.parent!!, "确认.txt", "第一章 起点\n正文\n第二章 终点\n末段")
        var released = 0
        fixture.picker.loadLibrary()
        awaitPicker { fixture.picker.shelf.ready && fixture.picker.shelf.loading == null }

        fixture.picker.importBooks {
            listOf(PickedBookSelection(PickedBook(source, cleanup = {
                released++
                FileSystem.SYSTEM.delete(source)
            }), "确认.txt"))
        }
        awaitPicker { fixture.picker.shelf.txtImportPreview != null }

        val preview = assertNotNull(fixture.picker.shelf.txtImportPreview)
        assertEquals(listOf("第一章 起点", "第二章 终点"), preview.chapters.titles)
        assertEquals(2, preview.chapters.chapterCount)
        assertTrue(fixture.library.books().isEmpty())
        assertTrue(fixture.picker.shelf.books.isEmpty())
        assertTrue(FileSystem.SYSTEM.exists(source))
        assertNull(fixture.picker.shelf.importSummary)

        fixture.picker.confirmTxtPreview()
        assertTrue(fixture.picker.shelf.txtImportPreview?.confirming == true)
        awaitPicker { fixture.picker.shelf.loading == null }

        val entry = fixture.library.books().single()
        assertEquals(1, released)
        assertFalse(FileSystem.SYSTEM.exists(source))
        val opened = EpubBook.open(fixture.library.bookPath(entry))
        try {
            assertEquals(preview.chapters.titles, opened.chapters.map { it.title })
            assertEquals("OEBPS/chapter00002.xhtml", opened.loadChapter(1).path)
        } finally {
            opened.close()
        }
    }

    @Test
    fun `取消TXT预览后书架不变且可靠释放临时选择`() = withPicker { fixture ->
        val source = writePickerTxt(fixture.directory.parent!!, "取消.txt", "第一章\n正文\n第二章\n末段")
        var released = 0
        fixture.picker.loadLibrary()
        awaitPicker { fixture.picker.shelf.ready && fixture.picker.shelf.loading == null }

        fixture.picker.importBooks {
            listOf(PickedBookSelection(PickedBook(source, cleanup = {
                released++
                FileSystem.SYSTEM.delete(source)
            }), "取消.txt"))
        }
        awaitPicker { fixture.picker.shelf.txtImportPreview != null }
        fixture.picker.cancelTxtPreview()
        awaitPicker { fixture.picker.shelf.loading == null }

        assertTrue(fixture.library.books().isEmpty())
        assertTrue(fixture.picker.shelf.books.isEmpty())
        assertFalse(FileSystem.SYSTEM.exists(source))
        assertEquals(1, released)
        assertNull(fixture.picker.shelf.txtImportPreview)
        assertNull(fixture.picker.shelf.importSummary)
    }

    @Test
    fun `预览后源TXT变化时拒绝导入并释放临时选择`() = withPicker { fixture ->
        val source = writePickerTxt(fixture.directory.parent!!, "变更.txt", "第一章 原文\n原正文\n第二章 原文\n末段")
        var released = 0
        fixture.picker.loadLibrary()
        awaitPicker { fixture.picker.shelf.ready && fixture.picker.shelf.loading == null }

        fixture.picker.importBooks {
            listOf(PickedBookSelection(PickedBook(source, cleanup = {
                released++
                FileSystem.SYSTEM.delete(source)
            }), "变更.txt"))
        }
        awaitPicker { fixture.picker.shelf.txtImportPreview != null }
        assertEquals(listOf("第一章 原文", "第二章 原文"), fixture.picker.shelf.txtImportPreview?.chapters?.titles)
        FileSystem.SYSTEM.write(source) { writeUtf8("第一章 已变更\n新正文") }

        fixture.picker.confirmTxtPreview()
        awaitPicker { fixture.picker.shelf.loading == null }

        assertTrue(fixture.library.books().isEmpty())
        assertEquals(1, released)
        assertFalse(FileSystem.SYSTEM.exists(source))
        assertNull(fixture.picker.shelf.txtImportPreview)
        assertTrue(fixture.picker.shelf.importSummary.orEmpty().contains("预览后 TXT 内容已变化"))
    }

    @Test
    fun `宿主关闭预览时取消操作并释放TXT选择`() = withPicker { fixture ->
        val source = writePickerTxt(fixture.directory.parent!!, "关闭.txt", "第一章\n正文\n第二章\n末段")
        var released = 0
        fixture.picker.loadLibrary()
        awaitPicker { fixture.picker.shelf.ready && fixture.picker.shelf.loading == null }

        fixture.picker.importBooks {
            listOf(PickedBookSelection(PickedBook(source, cleanup = {
                released++
                FileSystem.SYSTEM.delete(source)
            }), "关闭.txt"))
        }
        awaitPicker { fixture.picker.shelf.txtImportPreview != null }
        fixture.picker.close()
        awaitPicker { fixture.picker.shelf.loading == null }

        assertTrue(fixture.library.books().isEmpty())
        assertFalse(FileSystem.SYSTEM.exists(source))
        assertEquals(1, released)
        assertNull(fixture.picker.shelf.txtImportPreview)
    }

    @Test
    fun `无效TXT预览失败也释放临时选择`() = withPicker { fixture ->
        val source = fixture.directory.parent!! / "乱码.txt"
        FileSystem.SYSTEM.write(source) { write(byteArrayOf(0xc3.toByte(), 0x28)) }
        var released = 0
        fixture.picker.loadLibrary()
        awaitPicker { fixture.picker.shelf.ready && fixture.picker.shelf.loading == null }

        fixture.picker.importBooks {
            listOf(PickedBookSelection(PickedBook(source, cleanup = {
                released++
                FileSystem.SYSTEM.delete(source)
            }), "乱码.txt"))
        }
        awaitPicker { fixture.picker.shelf.loading == null }

        assertTrue(fixture.library.books().isEmpty())
        assertFalse(FileSystem.SYSTEM.exists(source))
        assertEquals(1, released)
        val error = assertNotNull(fixture.picker.shelf.error)
        assertTrue(error.contains("尚未加入书架"))
        assertTrue(error.contains("重新选择导入"))
        assertNull(fixture.picker.shelf.txtImportPreview)
    }

    @Test
    fun 分章后清单超限在预览和批量转换时均提示原因并保留书库() = withPicker { fixture ->
        val root = fixture.directory.parent!!
        val original = writePickerEpub(root, "已入架.epub", "正文")
        val existing = fixture.library.importBook(original)
        val index = fixture.directory / "index.xml"
        val before = FileSystem.SYSTEM.read(index) { readByteArray() }
        val oversized = writePickerTxt(root, "多章.txt", buildString {
            for (i in 1..20_000) append("第${i}章\n段落\n")
        })
        var released = 0
        val picker = fixture.picker
        picker.loadLibrary()
        awaitPicker { picker.shelf.ready && picker.shelf.loading == null }
        picker.importBook { PickedBook(oversized, cleanup = { released++ }) }
        awaitPicker { picker.shelf.loading == null || picker.shelf.txtImportPreview != null }
        assertNull(picker.shelf.txtImportPreview)
        assertTrue(picker.shelf.error.orEmpty().contains("OPF"))
        assertEquals(1, released)

        picker.importBooks {
            listOf(
                PickedBookSelection(PickedBook(oversized, cleanup = { released++ }), oversized.name),
                PickedBookSelection(PickedBook(original), original.name),
            )
        }
        awaitPicker { picker.shelf.loading == null }
        assertTrue(picker.shelf.importSummary.orEmpty().contains("OPF"))
        assertEquals(2, released)
        assertEquals(listOf(existing), fixture.library.books())
        assertContentEquals(before, FileSystem.SYSTEM.read(index) { readByteArray() })
        assertEquals(setOf(existing.id, "index.xml"), FileSystem.SYSTEM.list(fixture.directory).map { it.name }.toSet())
    }

    @Test
    fun `选择器异常恢复书架状态并提示重试`() = withPicker { fixture ->
        fixture.picker.loadLibrary()
        awaitPicker { fixture.picker.shelf.ready && fixture.picker.shelf.loading == null }

        fixture.picker.importBooks { error("模拟选择器异常") }
        awaitPicker { fixture.picker.shelf.loading == null }

        assertTrue(fixture.library.books().isEmpty())
        assertNull(fixture.picker.shelf.txtImportPreview)
        assertTrue(fixture.picker.shelf.error.orEmpty().contains("尚未加入书架"))
        assertTrue(fixture.picker.shelf.error.orEmpty().contains("重新选择或重试"))
    }

    @Test
    fun `单EPUB与多TXT仍直接沿原导入流程`() = withPicker { fixture ->
        val directory = fixture.directory.parent!!
        val epub = writePickerEpub(directory, "原路径.epub", "EPUB 正文")
        val firstTxt = writePickerTxt(directory, "批量甲.txt", "第一章\n甲正文\n第二章\n甲末段")
        val secondTxt = writePickerTxt(directory, "批量乙.txt", "第一章\n乙正文\n第二章\n乙末段")
        fixture.picker.loadLibrary()
        awaitPicker { fixture.picker.shelf.ready && fixture.picker.shelf.loading == null }

        fixture.picker.importBooks {
            listOf(PickedBookSelection(PickedBook(epub, cleanup = { FileSystem.SYSTEM.delete(epub) }), "原路径.epub"))
        }
        awaitPicker { fixture.picker.shelf.loading == null }
        assertNull(fixture.picker.shelf.txtImportPreview)
        assertEquals(1, fixture.library.books().size)

        fixture.picker.importBooks {
            listOf(
                PickedBookSelection(PickedBook(firstTxt, cleanup = { FileSystem.SYSTEM.delete(firstTxt) }), "批量甲.txt"),
                PickedBookSelection(PickedBook(secondTxt, cleanup = { FileSystem.SYSTEM.delete(secondTxt) }), "批量乙.txt"),
            )
        }
        awaitPicker { fixture.picker.shelf.loading == null }

        assertNull(fixture.picker.shelf.txtImportPreview)
        assertEquals(3, fixture.library.books().size)
        assertTrue(fixture.picker.shelf.importSummary.orEmpty().contains("已导入 2 本"))
    }

    @Test
    fun `批量导入继续处理坏书并统计新增重复且保留重复书阅读位置`() = withPicker { fixture ->
        val directory = fixture.directory.parent!!
        val source = writePickerEpub(directory, "既有书.epub", "既有书正文")
        val existing = fixture.library.importBook(source)
        val cfi = "epubcfi(/6/2!/4/2/1:9)"
        fixture.library.saveProgress(existing.id, cfi)
        val duplicate = directory / "重复书.epub"
        FileSystem.SYSTEM.copy(source, duplicate)
        val valid = writePickerEpub(directory, "新书.epub", "新书正文")
        val broken = directory / "坏书.epub"
        FileSystem.SYSTEM.write(broken) { writeUtf8("不是 EPUB") }
        val released = mutableListOf<String>()

        fixture.picker.loadLibrary()
        awaitPicker { fixture.picker.shelf.ready && fixture.picker.shelf.loading == null }
        fixture.picker.importBooks {
            listOf(
                PickedBookSelection(PickedBook(valid, cleanup = { released += "新书"; FileSystem.SYSTEM.delete(valid) }), "新书.epub"),
                PickedBookSelection(PickedBook(broken, cleanup = { released += "坏书"; FileSystem.SYSTEM.delete(broken) }), "坏书.epub"),
                PickedBookSelection(PickedBook(duplicate, cleanup = { released += "重复书"; FileSystem.SYSTEM.delete(duplicate) }), "重复书.epub"),
            )
        }
        awaitPicker { fixture.picker.shelf.loading == null }

        assertEquals(setOf("新书", "坏书", "重复书"), released.toSet())
        assertEquals(2, fixture.library.books().size)
        assertEquals(cfi, fixture.library.books().single { it.id == existing.id }.cfi)
        assertTrue(fixture.picker.shelf.importSummary.orEmpty().contains("已导入 1 本，重复 1 本，失败 1 本"))
        assertTrue(fixture.picker.shelf.importSummary.orEmpty().contains("坏书.epub"))
    }

    @Test
    fun `取消批量导入保留已完成项并释放未处理文件`() = withPicker { fixture ->
        val directory = fixture.directory.parent!!
        val first = writePickerTxt(directory, "已导入.txt", "第一章 起点\n已导入正文\n第二章 终点\n正文")
        val second = writePickerEpub(directory, "未处理甲.epub", "未处理正文甲")
        val third = writePickerEpub(directory, "未处理乙.epub", "未处理正文乙")
        val cleanupStarted = CompletableDeferred<Unit>()
        val releaseCleanup = CountDownLatch(1)
        var secondReleased = false
        var thirdReleased = false
        fixture.picker.loadLibrary()
        awaitPicker { fixture.picker.shelf.ready && fixture.picker.shelf.loading == null }

        fixture.picker.importBooks {
            listOf(
                PickedBookSelection(PickedBook(first, "已导入.txt", cleanup = {
                    cleanupStarted.complete(Unit)
                    check(releaseCleanup.await(5, TimeUnit.SECONDS))
                    FileSystem.SYSTEM.delete(first)
                }), "已导入.txt"),
                PickedBookSelection(PickedBook(second, cleanup = { secondReleased = true; FileSystem.SYSTEM.delete(second) }), "未处理甲.epub"),
                PickedBookSelection(PickedBook(third, cleanup = { thirdReleased = true; FileSystem.SYSTEM.delete(third) }), "未处理乙.epub"),
            )
        }
        try {
            withTimeout(5_000) { cleanupStarted.await() }
            fixture.picker.leave()
        } finally {
            releaseCleanup.countDown()
        }
        awaitPicker { fixture.picker.shelf.loading == null }

        assertEquals(1, fixture.library.books().size)
        assertTrue(secondReleased)
        assertTrue(thirdReleased)
        assertTrue(fixture.picker.shelf.importSummary.orEmpty().contains("已停止导入：已导入 1 本"))
        assertTrue(fixture.picker.shelf.importSummary.orEmpty().contains("另有 2 本未处理"))
    }

    @Test
    fun `TXT首次导入经书库验证且改名去重并拒绝乱码`() = withPicker { fixture ->
        val directory = fixture.directory.parent!!
        val sourceBytes = "前言\n第一章 起点\n正文 & <符号>\n第二章 继续\n末段".encodeToByteArray()
        val original = directory / "原名.txt"
        val renamed = directory / "改名.txt"
        val invalid = directory / "乱码.txt"
        FileSystem.SYSTEM.write(original) { write(sourceBytes) }
        FileSystem.SYSTEM.write(renamed) { write(sourceBytes) }
        FileSystem.SYSTEM.write(invalid) { write(byteArrayOf(0xc3.toByte(), 0x28)) }
        val digest = sourceBytes.toByteString().sha256().hex()
        var released = 0
        fixture.picker.loadLibrary()
        awaitPicker { fixture.picker.shelf.ready && fixture.picker.shelf.loading == null }

        fixture.picker.importBooks {
            listOf(
                PickedBookSelection(PickedBook(original, "原名.txt", cleanup = { released++ }), "原名.txt"),
                PickedBookSelection(PickedBook(renamed, "改名.txt", cleanup = {
                    released++
                    FileSystem.SYSTEM.delete(renamed)
                }), "改名.txt"),
                PickedBookSelection(PickedBook(invalid, "乱码.txt", cleanup = {
                    released++
                    FileSystem.SYSTEM.delete(invalid)
                }), "乱码.txt"),
            )
        }
        awaitPicker { fixture.picker.shelf.loading == null }

        val entry = fixture.library.books().single()
        assertEquals(digest, entry.id)
        assertEquals("原名", entry.title)
        assertEquals(3, released)
        assertTrue(FileSystem.SYSTEM.exists(original))
        assertEquals(sourceBytes.toList(), FileSystem.SYSTEM.read(original) { readByteArray() }.toList())
        assertFalse(FileSystem.SYSTEM.exists(renamed))
        assertFalse(FileSystem.SYSTEM.exists(invalid))
        assertTrue(fixture.picker.shelf.importSummary.orEmpty().contains("重复 1 本"))
        assertTrue(fixture.picker.shelf.importSummary.orEmpty().contains("TXT 解码失败"))
        val opened = EpubBook.open(fixture.library.bookPath(entry))
        try {
            assertEquals(listOf("前言", "第一章 起点", "第二章 继续"), opened.chapters.map { it.title })
            assertEquals("OEBPS/chapter00002.xhtml", opened.loadChapter(1).path)
        } finally {
            opened.close()
        }
    }

    @Test
    fun `书架载入损坏偏好显式报错保留原文件且可恢复默认`() = withPicker { fixture ->
        FileSystem.SYSTEM.createDirectories(fixture.directory)
        val file = fixture.directory / "reader-preferences.xml"
        FileSystem.SYSTEM.write(file) { writeUtf8("<broken>") }
        fixture.picker.loadLibrary()
        awaitPicker { fixture.picker.shelf.ready }
        assertEquals(ReaderPreferences(), fixture.picker.readerPreferences)
        assertNotNull(fixture.picker.readerPreferencesError)
        assertEquals("<broken>", FileSystem.SYSTEM.read(file) { readUtf8() })
        fixture.picker.saveReaderPreferences(ReaderPreferences())
        awaitPicker { !fixture.picker.savingReaderPreferences }
        assertNull(fixture.picker.readerPreferencesError)
        assertEquals(ReaderPreferencesSnapshot(), ReaderPreferencesStore(fixture.directory).load())
        assertTrue(fixture.picker.shelf.ready)
    }

    @Test
    fun `原子保存前不发布新偏好忽略重复提交且关书不取消设置保存`() = withPicker { fixture ->
        val previous = ReaderPreferences(19f, 1.8f)
        fixture.store.save(previous)
        val reader = fixture.open()
        assertEquals(previous, fixture.picker.readerPreferences)
        fixture.writes.block = true
        val selected = ReaderPreferences(23.5f, 2.1f, ReaderContentMargins(2f, 4f, 6f, 8f))
        fixture.picker.saveReaderPreferences(selected)
        withTimeout(5_000) { fixture.writes.started.await() }
        assertTrue(fixture.picker.savingReaderPreferences)
        assertEquals(previous, fixture.picker.readerPreferences)
        assertEquals(previous, ReaderPreferencesStore(fixture.directory).load().preferences)
        assertSame(reader, fixture.picker.session)
        fixture.picker.saveReaderPreferences(ReaderPreferences(fontSizePx = 32f))
        fixture.picker.leave()
        assertNull(fixture.picker.session)
        assertTrue(fixture.picker.savingReaderPreferences)
        fixture.writes.release.countDown()
        awaitPicker { !fixture.picker.savingReaderPreferences && fixture.picker.shelf.loading == null }
        assertEquals(selected, fixture.picker.readerPreferences)
        assertEquals(selected, ReaderPreferencesStore(fixture.directory).load().preferences)
        assertNull(fixture.picker.readerPreferencesError)
        assertFalse(FileSystem.SYSTEM.exists(fixture.directory / "reader-preferences.xml.tmp"))
    }

    @Test
    fun `保存失败保留已生效偏好及阅读会话且重试成功后才发布`() = withPicker { fixture ->
        val previous = ReaderPreferences(18.5f, 1.7f)
        fixture.store.save(previous)
        val reader = fixture.open()
        val page = reader.currentPage
        fixture.writes.fail = true
        val selected = ReaderPreferences(25f, 2.3f)
        fixture.picker.saveReaderPreferences(selected)
        awaitPicker { !fixture.picker.savingReaderPreferences }
        assertEquals(previous, fixture.picker.readerPreferences)
        assertEquals(previous, ReaderPreferencesStore(fixture.directory).load().preferences)
        assertNotNull(fixture.picker.readerPreferencesError)
        assertSame(reader, fixture.picker.session)
        assertSame(page, reader.currentPage)
        fixture.writes.fail = false
        fixture.picker.saveReaderPreferences(selected)
        awaitPicker { !fixture.picker.savingReaderPreferences }
        assertEquals(selected, fixture.picker.readerPreferences)
        assertNull(fixture.picker.readerPreferencesError)
        assertSame(reader, fixture.picker.session)
        assertSame(page, reader.currentPage, "正式重排由纸面观察已发布偏好发起")
    }
}

private class PreferencesFixture(val directory: Path, val scope: CoroutineScope) {
    val writes = PreferenceWrites()
    val store = ReaderPreferencesStore(directory, writes)
    val library = LibraryStore(directory)
    val picker = ReaderPicker(scope, library, { null }, directory / "images", store)

    suspend fun open(): ReaderSession {
        val source = directory.parent!! / "input.epub"
        val entries = progressBookEntries(listOf("<p>${"真实阅读正文 abcd ".repeat(30)}</p>"))
        ZipOutputStream(Files.newOutputStream(java.nio.file.Path.of(source.toString()))).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        val book = library.importBook(source)
        picker.loadLibrary()
        awaitPicker { picker.shelf.ready && picker.shelf.loading == null }
        picker.open(book, ReaderFontPlatform({ createFontFamilyResolver() }) { error("输入不含书内字体") })
        awaitPicker { picker.session != null }
        val reader = assertNotNull(picker.session)
        val measurer = TextMeasurer(reader.fontResolver, Density(1f), LayoutDirection.Ltr)
        reader.setViewport(IntSize(200, 120), measurer)
        awaitPicker { reader.currentPage != null }
        return reader
    }
}

private fun writePickerEpub(directory: Path, name: String, body: String): Path {
    FileSystem.SYSTEM.createDirectories(directory)
    val path = directory / name
    ZipOutputStream(Files.newOutputStream(java.nio.file.Path.of(path.toString()))).use { zip ->
        for ((entryName, bytes) in progressBookEntries(listOf("<p>$body</p>"))) {
            zip.putNextEntry(ZipEntry(entryName))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return path
}

private fun writePickerTxt(directory: Path, name: String, body: String): Path {
    FileSystem.SYSTEM.createDirectories(directory)
    val path = directory / name
    FileSystem.SYSTEM.write(path) { writeUtf8(body) }
    return path
}

private class PreferenceWrites : ForwardingFileSystem(FileSystem.SYSTEM) {
    var block = false
    var fail = false
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)

    override fun atomicMove(source: Path, target: Path) {
        if (target.name == "reader-preferences.xml") {
            if (block) {
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS)) { "测试未释放偏好原子替换" }
            }
            if (fail) throw IOException("模拟存储已满")
        }
        super.atomicMove(source, target)
    }
}

private fun withPicker(test: suspend (PreferencesFixture) -> Unit) = runBlocking {
    val root = Files.createTempDirectory("reader-picker-test-").toString().toPath()
    val job = Job(coroutineContext[Job])
    val fixture = PreferencesFixture(root / "library", CoroutineScope(coroutineContext + job))
    try {
        test(fixture)
    } finally {
        fixture.writes.release.countDown()
        job.cancelAndJoin()
        FileSystem.SYSTEM.deleteRecursively(root)
    }
}

private suspend fun awaitPicker(condition: () -> Boolean) {
    withTimeout(5_000) { while (!condition()) delay(1) }
}
