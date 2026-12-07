package dev.composeepub.demo.ui

import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.library.LibraryStore
import dev.composeepub.demo.library.TxtChapterRule
import dev.composeepub.demo.library.TxtRulePreview
import dev.composeepub.demo.library.TxtRuleStore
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
import okio.Buffer
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.ForwardingSink
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.SYSTEM
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderPickerTxtRulesTest {
    @Test
    fun `载入保存自动开关删除均更新并持久化规则列表`() = withTxtRulePicker { fixture ->
        fixture.load()
        assertTrue(fixture.picker.shelf.txtRules.isEmpty())

        val original = rule()
        assertEquals(original, fixture.saveRule(original))
        assertEquals(listOf(original), fixture.picker.shelf.txtRules)

        val reloaded = fixture.newPicker()
        try {
            reloaded.loadLibrary()
            awaitTxtRulePicker { reloaded.shelf.ready && reloaded.shelf.loading == null }
            assertEquals(listOf(original), reloaded.shelf.txtRules)
        } finally {
            reloaded.close()
        }

        assertTrue(fixture.setAutoEnabled(original.id, true))
        val enabled = original.copy(autoEnabled = true)
        assertEquals(listOf(enabled), fixture.picker.shelf.txtRules)
        assertEquals(listOf(enabled), TxtRuleStore(fixture.directory).load())

        assertTrue(fixture.setAutoEnabled(original.id, false))
        assertEquals(listOf(original), fixture.picker.shelf.txtRules)
        assertTrue(fixture.deleteRule(original.id))
        assertTrue(fixture.picker.shelf.txtRules.isEmpty())
        assertTrue(TxtRuleStore(fixture.directory).load().isEmpty())
    }

    @Test
    fun `显式预览EPUB不改书籍且自动规则不改变默认TXT导入`() = withTxtRulePicker { fixture ->
        val body = "<p>自定义章节 甲</p><p>正文甲</p><p>自定义章节 乙</p><p>正文乙</p>"
        val epub = writeRulePickerEpub(fixture.directory.parent!!, "已有书.epub", body)
        val book = fixture.library.importBook(epub)
        fixture.load()
        val rule = rule(pattern = "^自定义章节 .+$", autoEnabled = true)
        fixture.saveRule(rule)

        val snapshotBeforePreview = fixture.library.snapshot()
        val indexBeforePreview = FileSystem.SYSTEM.read(fixture.directory / "index.xml") { readByteArray() }
        val epubBytesBeforePreview = FileSystem.SYSTEM.read(fixture.library.bookPath(book)) { readByteArray() }
        val preview = fixture.preview(book.id, rule.id)

        assertEquals(listOf("自定义章节 甲", "自定义章节 乙"), preview.titles)
        assertEquals(snapshotBeforePreview, fixture.library.snapshot())
        assertContentEquals(indexBeforePreview, FileSystem.SYSTEM.read(fixture.directory / "index.xml") { readByteArray() })
        assertContentEquals(epubBytesBeforePreview, FileSystem.SYSTEM.read(fixture.library.bookPath(book)) { readByteArray() })
        assertEquals(listOf(rule), fixture.picker.shelf.txtRules)
        assertEquals(listOf(book), fixture.picker.shelf.books)

        val txt = writeRulePickerTxt(
            fixture.directory.parent!!,
            "默认拆章.txt",
            "自定义章节 甲\n正文甲\n自定义章节 乙\n正文乙",
        )
        fixture.picker.importBooks {
            listOf(PickedBookSelection(PickedBook(txt, cleanup = { FileSystem.SYSTEM.delete(txt) }), "默认拆章.txt"))
        }
        awaitTxtRulePicker { fixture.picker.shelf.txtImportPreview != null }
        assertEquals(listOf("第1节"), fixture.picker.shelf.txtImportPreview?.chapters?.titles)

        fixture.picker.confirmTxtPreview()
        awaitTxtRulePicker { fixture.picker.shelf.loading == null }

        val importedTxt = fixture.library.books().single { it.id != book.id }
        val converted = EpubBook.open(fixture.library.bookPath(importedTxt))
        try {
            assertEquals(listOf("第1节"), converted.chapters.map { it.title })
        } finally {
            converted.close()
        }
        assertEquals(book, fixture.library.books().single { it.id == book.id })
        assertContentEquals(epubBytesBeforePreview, FileSystem.SYSTEM.read(fixture.library.bookPath(book)) { readByteArray() })
    }

    @Test
    fun `规则保存失败保留旧规则快照和磁盘内容`() = withTxtRulePicker { fixture ->
        fixture.load()
        val original = rule()
        fixture.saveRule(original)
        val file = fixture.directory / "txt-rules.json"
        val bytesBeforeFailure = FileSystem.SYSTEM.read(file) { readByteArray() }
        fixture.files.failRulePublish = true

        val result = CompletableDeferred<Pair<TxtChapterRule?, String?>>()
        fixture.picker.saveTxtRule(original.copy(name = "未发布的名称")) { saved, failure -> result.complete(saved to failure) }
        val (saved, failure) = withTimeout(5_000) { result.await() }

        assertNull(saved)
        assertNotNull(failure)
        assertEquals(listOf(original), fixture.picker.shelf.txtRules)
        assertEquals(listOf(original), TxtRuleStore(fixture.directory).load())
        assertContentEquals(bytesBeforeFailure, FileSystem.SYSTEM.read(file) { readByteArray() })
        assertFalse(FileSystem.SYSTEM.exists(fixture.directory / "txt-rules.json.tmp"))
    }

    @Test
    fun `提交前取消规则保存不会发布草稿`() = withTxtRulePicker { fixture ->
        fixture.load()
        fixture.files.blockRuleWrite = true
        val result = CompletableDeferred<Pair<TxtChapterRule?, String?>>()
        fixture.picker.saveTxtRule(rule()) { saved, failure -> result.complete(saved to failure) }
        withTimeout(5_000) { fixture.files.writeEntered.await() }

        fixture.job.cancel()
        fixture.files.releaseWrite.countDown()
        val (saved, failure) = withTimeout(5_000) { result.await() }

        assertNull(saved)
        assertTrue(assertNotNull(failure).contains("取消"))
        assertTrue(fixture.picker.shelf.txtRules.isEmpty())
        assertTrue(TxtRuleStore(fixture.directory).load().isEmpty())
        assertFalse(FileSystem.SYSTEM.exists(fixture.directory / "txt-rules.json"))
        assertFalse(FileSystem.SYSTEM.exists(fixture.directory / "txt-rules.json.tmp"))
    }
}

private class TxtRulePickerFixture(
    val root: Path,
    val files: TxtRulePickerWrites,
    val scope: CoroutineScope,
    val job: Job,
) {
    val directory = root / "library"
    val library = LibraryStore(directory)
    val picker = newPicker()

    fun newPicker() = ReaderPicker(
        scope,
        library,
        { null },
        directory / "images",
        ReaderPreferencesStore(directory),
        txtRuleStore = TxtRuleStore(directory, files),
    )

    suspend fun load() {
        picker.loadLibrary()
        awaitTxtRulePicker { picker.shelf.ready && picker.shelf.loading == null }
    }

    suspend fun saveRule(rule: TxtChapterRule): TxtChapterRule {
        val result = CompletableDeferred<Pair<TxtChapterRule?, String?>>()
        picker.saveTxtRule(rule) { saved, failure -> result.complete(saved to failure) }
        val (saved, failure) = withTimeout(5_000) { result.await() }
        assertNull(failure)
        return assertNotNull(saved)
    }

    suspend fun setAutoEnabled(id: String, enabled: Boolean): Boolean {
        val result = CompletableDeferred<Pair<Boolean, String?>>()
        picker.setTxtRuleAutoEnabled(id, enabled) { saved, failure -> result.complete(saved to failure) }
        val (saved, failure) = withTimeout(5_000) { result.await() }
        assertNull(failure)
        return saved
    }

    suspend fun deleteRule(id: String): Boolean {
        val result = CompletableDeferred<Pair<Boolean, String?>>()
        picker.deleteTxtRule(id) { deleted, failure -> result.complete(deleted to failure) }
        val (deleted, failure) = withTimeout(5_000) { result.await() }
        assertNull(failure)
        return deleted
    }

    suspend fun preview(bookId: String, ruleId: String): TxtRulePreview {
        val result = CompletableDeferred<Pair<TxtRulePreview?, String?>>()
        picker.previewTxtRule(bookId, ruleId) { preview, failure -> result.complete(preview to failure) }
        val (preview, failure) = withTimeout(5_000) { result.await() }
        assertNull(failure)
        return assertNotNull(preview)
    }
}

private class TxtRulePickerWrites : ForwardingFileSystem(FileSystem.SYSTEM) {
    @Volatile var failRulePublish = false
    @Volatile var blockRuleWrite = false
    val writeEntered = CompletableDeferred<Unit>()
    val releaseWrite = CountDownLatch(1)

    override fun sink(file: Path, mustCreate: Boolean): Sink {
        val sink = super.sink(file, mustCreate)
        if (!blockRuleWrite || file.name != "txt-rules.json.tmp") return sink
        blockRuleWrite = false
        return object : ForwardingSink(sink) {
            override fun write(source: Buffer, byteCount: Long) {
                writeEntered.complete(Unit)
                check(releaseWrite.await(5, TimeUnit.SECONDS)) { "测试未释放规则索引临时文件写入" }
                super.write(source, byteCount)
            }
        }
    }

    override fun atomicMove(source: Path, target: Path) {
        if (failRulePublish && target.name == "txt-rules.json") throw okio.IOException("模拟章节规则保存失败")
        super.atomicMove(source, target)
    }
}

private fun rule(
    id: String = "txt-rule-test",
    name: String = "自定义章节",
    pattern: String = "^章节 .+$",
    autoEnabled: Boolean = false,
) = TxtChapterRule(id, name, pattern, autoEnabled = autoEnabled)

private fun writeRulePickerEpub(directory: Path, name: String, body: String): Path {
    FileSystem.SYSTEM.createDirectories(directory)
    val path = directory / name
    ZipOutputStream(Files.newOutputStream(java.nio.file.Path.of(path.toString()))).use { zip ->
        for ((entryName, bytes) in progressBookEntries(listOf(body))) {
            zip.putNextEntry(ZipEntry(entryName))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return path
}

private fun writeRulePickerTxt(directory: Path, name: String, body: String): Path {
    FileSystem.SYSTEM.createDirectories(directory)
    val path = directory / name
    FileSystem.SYSTEM.write(path) { writeUtf8(body) }
    return path
}

private fun withTxtRulePicker(test: suspend (TxtRulePickerFixture) -> Unit) = runBlocking {
    val root = Files.createTempDirectory("reader-picker-txt-rules-").toString().toPath()
    val job = Job(coroutineContext[Job])
    val files = TxtRulePickerWrites()
    val fixture = TxtRulePickerFixture(root, files, CoroutineScope(coroutineContext + job), job)
    try {
        test(fixture)
    } finally {
        files.releaseWrite.countDown()
        fixture.picker.close()
        job.cancelAndJoin()
        FileSystem.SYSTEM.deleteRecursively(root)
    }
}

private suspend fun awaitTxtRulePicker(condition: () -> Boolean) {
    withTimeout(5_000) { while (!condition()) delay(1) }
}
