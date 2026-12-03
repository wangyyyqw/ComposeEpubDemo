package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 经真实书库、EPUB、偏好磁盘和 Picker 入口验证设置保存与阅读生命周期。 */
class ReaderPickerTest {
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

private class PreferencesFixture(val directory: Path, scope: CoroutineScope) {
    val writes = PreferenceWrites()
    val store = ReaderPreferencesStore(directory, writes)
    private val library = LibraryStore(directory)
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
