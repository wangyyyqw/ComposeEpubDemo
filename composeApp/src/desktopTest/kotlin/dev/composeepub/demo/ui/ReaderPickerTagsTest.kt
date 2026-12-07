package dev.composeepub.demo.ui

import dev.composeepub.demo.library.BookEntry
import dev.composeepub.demo.library.LibraryStore
import dev.composeepub.demo.library.ShelfTag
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

class ReaderPickerTagsTest {
    @Test
    fun `单书标签一次保存并刷新书架快照`() = withTagPicker { fixture ->
        val book = fixture.addBook()
        fixture.load()
        val result = CompletableDeferred<Pair<BookEntry?, String?>>()

        fixture.picker.setBookTags(book.id, emptySet(), listOf("待读")) { saved, failure ->
            result.complete(saved to failure)
        }

        val (saved, failure) = withTimeout(5_000) { result.await() }
        assertNull(failure)
        val committed = assertNotNull(saved)
        assertEquals(setOf("待读"), committed.tagIds.mapNotNull { id ->
            fixture.picker.shelf.tags.firstOrNull { it.id == id }?.name
        }.toSet())
        assertEquals(committed.tagIds, fixture.picker.shelf.books.single().tagIds)
        assertEquals(committed.tagIds, fixture.library.books().single().tagIds)
        assertNull(fixture.picker.shelf.loading)
    }

    @Test
    fun `标签保存失败回调错误且不发布无效关联`() = withTagPicker { fixture ->
        val book = fixture.addBook()
        fixture.load()
        val result = CompletableDeferred<Pair<BookEntry?, String?>>()

        fixture.picker.setBookTags(book.id, setOf("missing-tag"), emptyList()) { saved, failure ->
            result.complete(saved to failure)
        }

        val (saved, failure) = withTimeout(5_000) { result.await() }
        assertNull(saved)
        assertTrue(assertNotNull(failure).contains("标签不存在"))
        assertTrue(fixture.picker.shelf.tags.isEmpty())
        assertTrue(fixture.picker.shelf.books.single().tagIds.isEmpty())
        assertTrue(fixture.library.books().single().tagIds.isEmpty())
        assertNull(fixture.picker.shelf.loading)
    }

    @Test
    fun `原子替换完成后取消仍刷新已发布标签并返回成功`() = withTagPicker { fixture ->
        val book = fixture.addBook()
        fixture.load()
        fixture.files.blockIndex = true
        val result = CompletableDeferred<Pair<BookEntry?, String?>>()
        fixture.picker.setBookTags(book.id, emptySet(), listOf("保存中的标签")) { saved, failure ->
            result.complete(saved to failure)
        }
        withTimeout(5_000) { fixture.files.entered.await() }

        fixture.picker.leave()
        fixture.files.release.countDown()

        val (saved, failure) = withTimeout(5_000) { result.await() }
        assertNull(failure)
        val committed = assertNotNull(saved)
        assertEquals(committed, fixture.library.books().single())
        assertEquals(committed, fixture.picker.shelf.books.single())
        assertEquals(committed, LibraryStore(fixture.directory).books().single())
        assertEquals("保存中的标签", fixture.picker.shelf.tags.single().name)
        assertNull(fixture.picker.shelf.loading)
    }

    @Test
    fun `原子提交前离开会取消保存并保留草稿和已发布快照`() = withTagPicker { fixture ->
        val book = fixture.addBook()
        val original = fixture.library.createTag("原标签")
        fixture.library.setBookTags(book.id, setOf(original.id))
        fixture.load()
        val previous = fixture.library.snapshot()
        val bytes = FileSystem.SYSTEM.read(fixture.directory / "index.xml") { readByteArray() }
        val draft = ShelfTagDraft(previous.books.single().tagIds).add("尚未提交的标签", previous.tags)
        fixture.files.blockIndexWrite = true
        val result = CompletableDeferred<Pair<BookEntry?, String?>>()
        fixture.picker.setBookTags(book.id, draft.selectedIds, draft.newNames) { saved, failure ->
            result.complete(saved to failure)
        }
        withTimeout(5_000) { fixture.files.writeEntered.await() }

        fixture.picker.leave()
        fixture.files.releaseWrite.countDown()

        val (saved, failure) = withTimeout(5_000) { result.await() }
        assertNull(saved)
        assertTrue(assertNotNull(failure).contains("草稿已保留"))
        assertEquals(previous.tags, fixture.picker.shelf.tags)
        assertEquals(previous.books, fixture.picker.shelf.books)
        assertEquals(previous, fixture.library.snapshot())
        assertEquals(previous, LibraryStore(fixture.directory).snapshot())
        assertContentEquals(bytes, FileSystem.SYSTEM.read(fixture.directory / "index.xml") { readByteArray() })
        assertFalse(FileSystem.SYSTEM.exists(fixture.directory / "index.xml.tmp"))
        assertNull(fixture.picker.shelf.loading)

        val retry = CompletableDeferred<Pair<BookEntry?, String?>>()
        fixture.picker.setBookTags(book.id, draft.selectedIds, draft.newNames) { retried, error -> retry.complete(retried to error) }
        val (retried, error) = withTimeout(5_000) { retry.await() }
        assertNull(error)
        assertEquals(
            setOf("原标签", "尚未提交的标签"),
            assertNotNull(retried).tagIds.map { id -> fixture.picker.shelf.tags.single { it.id == id }.name }.toSet(),
        )
    }

    @Test
    fun `标签重命名和删除提交前取消均返回明确错误`() {
        for (rename in listOf(true, false)) withTagPicker { fixture ->
            val tag = fixture.library.createTag("原标签")
            fixture.load()
            fixture.files.blockIndexWrite = true
            val result = CompletableDeferred<Pair<Boolean, String?>>()
            val onResult: (Boolean, String?) -> Unit = { saved, failure -> result.complete(saved to failure) }
            if (rename) fixture.picker.renameTag(tag.id, "新标签", onResult)
            else fixture.picker.deleteTag(tag.id, onResult)
            withTimeout(5_000) { fixture.files.writeEntered.await() }

            fixture.picker.leave()
            fixture.files.releaseWrite.countDown()

            val (saved, failure) = withTimeout(5_000) { result.await() }
            assertFalse(saved)
            assertTrue(assertNotNull(failure).contains("已取消"))
            assertEquals(listOf(tag), fixture.picker.shelf.tags)
            assertEquals(listOf(tag), LibraryStore(fixture.directory).snapshot().tags)
            assertNull(fixture.picker.shelf.loading)
        }
    }

    @Test
    fun `编辑草稿新增已有标签和取消均不提前改写原书`() {
        val book = BookEntry("a".repeat(64), "书名", "作者", hasCover = false, tagIds = setOf("first"))
        val available = listOf(ShelfTag("second", "已有", 1L))
        val draft = ShelfTagDraft(book.tagIds)
            .toggle("second", true)
            .add(" 已有 ", available)
            .add(" 新建 ", available)

        assertEquals(setOf("first", "second"), draft.selectedIds)
        assertEquals(listOf("新建"), draft.newNames)
        assertEquals(ShelfTagDraft(book.tagIds), draft.cancel(book))
        assertEquals(setOf("first"), book.tagIds)
    }
}

private class TagPickerFixture(val root: Path, val files: TagIndexWrites, val scope: CoroutineScope) {
    val directory = root / "library"
    val library = LibraryStore(directory, files)
    val picker = ReaderPicker(scope, library, { null }, directory / "images", ReaderPreferencesStore(directory))

    suspend fun addBook(): BookEntry {
        val source = root / "book.epub"
        ZipOutputStream(Files.newOutputStream(java.nio.file.Path.of(source.toString()))).use { zip ->
            for ((name, bytes) in progressBookEntries(listOf("<p>标签测试正文</p>"))) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return library.importBook(source)
    }

    suspend fun load() {
        picker.loadLibrary()
        awaitTagPicker { picker.shelf.ready && picker.shelf.loading == null }
    }
}

private class TagIndexWrites : ForwardingFileSystem(FileSystem.SYSTEM) {
    @Volatile var blockIndex = false
    @Volatile var blockIndexWrite = false
    val entered = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val writeEntered = CompletableDeferred<Unit>()
    val releaseWrite = CountDownLatch(1)

    override fun sink(file: Path, mustCreate: Boolean): Sink {
        val sink = super.sink(file, mustCreate)
        if (!blockIndexWrite || file.name != "index.xml.tmp") return sink
        blockIndexWrite = false
        return object : ForwardingSink(sink) {
            override fun write(source: Buffer, byteCount: Long) {
                writeEntered.complete(Unit)
                check(releaseWrite.await(5, TimeUnit.SECONDS)) { "测试未释放标签索引临时文件写入" }
                super.write(source, byteCount)
            }
        }
    }

    override fun atomicMove(source: Path, target: Path) {
        if (blockIndex && target.name == "index.xml") {
            blockIndex = false
            super.atomicMove(source, target)
            entered.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS)) { "测试未释放标签索引原子替换" }
            return
        }
        super.atomicMove(source, target)
    }
}

private fun withTagPicker(test: suspend (TagPickerFixture) -> Unit) = runBlocking {
    val root = Files.createTempDirectory("reader-picker-tags-").toString().toPath()
    val parent = Job(coroutineContext[Job])
    val files = TagIndexWrites()
    val fixture = TagPickerFixture(root, files, CoroutineScope(coroutineContext + parent))
    try {
        test(fixture)
    } finally {
        files.release.countDown()
        files.releaseWrite.countDown()
        fixture.picker.close()
        parent.cancelAndJoin()
        FileSystem.SYSTEM.deleteRecursively(root)
    }
}

private suspend fun awaitTagPicker(condition: () -> Boolean) {
    withTimeout(5_000) { while (!condition()) delay(1) }
}
