package dev.epubflux.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import dev.epubflux.library.BookEntry
import dev.epubflux.library.LibraryStore
import dev.epubflux.library.ShelfStack
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 真实书库与 Picker 入口，假 common 计划只测试生命周期，不证明 Android 物理内存。 */
class ReaderPickerCoverLifecycleTest {
    @Test
    fun `两百本书先展示目录再加载可见和邻近封面且往返淘汰最久未用项`() =
        withPickerCovers(PickerCoverOptions(maxSize = IntSize(320, 480), pixelLimit = 64L * 1024 * 1024)) { f ->
            repeat(200) { f.library.importBook(f.writeBook("第${it}本")) }
            f.load()
            assertEquals(0, f.decodes.get())
            val books = f.picker.shelf.books
            val stacks = books.map { ShelfStack(listOf(it)) }
            suspend fun scroll(first: Int) {
                val range = first..minOf(first + 8, books.lastIndex)
                f.picker.showCovers(shelfCoverWindow(stacks, range, grid = true))
                assertTrue(range.all { books[it].id in f.picker.shelf.covers })
                assertTrue(f.pool.usage.bitmapCount <= 48)
            }
            scroll(0)
            assertEquals(12, f.decodes.get())
            val first = assertNotNull(f.picker.shelf.covers[books[0].id])
            for (start in 9..36 step 9) scroll(start)
            f.picker.showCovers(books.take(1))
            scroll(45)
            assertSame(first, f.picker.shelf.covers[books[0].id])
            assertNull(f.picker.shelf.covers[books[1].id])
            for (start in 54..199 step 9) scroll(start)
            assertNull(f.picker.shelf.covers[books[0].id])
            scroll(0)
            assertEquals(48, f.pool.usage.bitmapCount)
            assertEquals(48L * 320 * 480 * 4, f.pool.usage.estimatedBitmapBytes)
        }

    @Test
    fun `优先请求可见书籍并按网格和列表限制堆叠预览且去重`() {
        val books = (1..9).map { BookEntry("$it", "书$it", "", true) }
        val stacks = listOf(ShelfStack(books.take(2)), ShelfStack(books.drop(1)), ShelfStack(books.takeLast(1)))
        assertEquals(listOf("2", "3", "4", "5", "9", "1"), shelfCoverWindow(stacks, 1..1, true).map { it.id })
        assertEquals(listOf("2", "3", "4", "9", "1"), shelfCoverWindow(stacks, 1..1, false).map { it.id })
    }

    @Test
    fun `正式载入重载metadata开关书导入移除均保留真实封面消费者数据`() = withPickerCovers { f ->
        val first = f.library.importBook(f.writeBook("甲"))
        val cfi = "epubcfi(/6/2!/4/2/1:1)"
        f.library.saveProgress(first.id, cfi)
        val original = FileSystem.SYSTEM.read(f.library.bookPath(first)) { readByteArray() }
        val encoded = f.library.cover(first)
        f.load()
        val cover = assertNotNull(f.picker.shelf.covers[first.id])
        f.load()
        assertSame(cover, f.picker.shelf.covers[first.id])
        assertEquals(1, f.decodes.get())

        val saved = CompletableDeferred<BookEntry>()
        f.picker.updateBookMetadata(first.id, "新书名", "新作者") { updated, failure ->
            assertNull(failure)
            saved.complete(assertNotNull(updated))
        }
        val updated = withTimeout(5_000) { saved.await() }
        assertEquals(cfi, updated.cfi)
        assertSame(cover, f.picker.shelf.covers[first.id])
        assertContentEquals(original, FileSystem.SYSTEM.read(f.library.bookPath(updated)) { readByteArray() })
        assertContentEquals(encoded, f.library.cover(updated))
        f.picker.open(updated, coverTestFonts())
        awaitCoverPicker { f.picker.session != null }
        assertSame(cover, f.picker.shelf.covers[first.id])
        f.picker.leave()
        awaitCoverPicker { f.picker.shelf.loading == null }
        assertSame(cover, f.picker.shelf.covers[first.id])

        f.picker.importBook { PickedBook(f.writeBook("乙")) }
        awaitCoverPicker { f.picker.shelf.loading == null }
        val second = f.picker.shelf.books.single { it.title == "乙" }
        assertNotNull(f.picker.shelf.covers[second.id])
        f.picker.importBook { PickedBook(f.writeBook("无封面", hasCover = false)) }
        awaitCoverPicker { f.picker.shelf.loading == null }
        val missing = f.picker.shelf.books.single { it.title == "无封面" }
        assertFalse(missing.hasCover)
        assertNull(f.picker.shelf.covers[missing.id])
        f.picker.toggleSelection()
        f.picker.open(updated, coverTestFonts())
        f.picker.removeSelected {}
        awaitCoverPicker { f.picker.shelf.loading == null }
        assertFalse(first.id in f.picker.shelf.covers)
        assertEquals(9_600L, f.pool.usage.estimatedBitmapBytes)
        assertEquals(0, f.legacyCalls.get())
    }

    @Test
    fun `有planner但额度不足保持书籍metadata与占位且不回退legacy`() =
        withPickerCovers(PickerCoverOptions(pixelLimit = 47_999)) { f ->
            val entry = f.library.importBook(f.writeBook("受限封面"))
            f.load()
            assertEquals(entry.id, f.picker.shelf.books.single().id)
            assertTrue(f.picker.shelf.covers.isEmpty())
            assertEquals(0, f.decodes.get())
            assertEquals(0, f.legacyCalls.get())
            assertNull(f.picker.shelf.error)
        }

    @Test
    fun `仅为封面配置解码规划时仍按预算加载并释放`() =
        withPickerCovers(PickerCoverOptions(plannerPresent = false, useManagedCovers = true)) { f ->
            val entry = f.library.importBook(f.writeBook("独立封面"))
            f.load()
            val bitmap = assertNotNull(f.picker.shelf.covers[entry.id])
            assertEquals(IntSize(60, 40), IntSize(bitmap.width, bitmap.height))
            assertEquals(0, f.legacyCalls.get())
            assertEquals(9_600L, f.pool.usage.estimatedBitmapBytes)
            f.picker.close()
            assertEquals(0L, f.pool.usage.estimatedBitmapBytes)
        }

    @Test
    fun `传入资源池但没有正式planner仍兼容原始解码分支`() =
        withPickerCovers(PickerCoverOptions(plannerPresent = false)) { f ->
            val entry = f.library.importBook(f.writeBook("旧平台"))
            f.load()
            val bitmap = assertNotNull(f.picker.shelf.covers[entry.id])
            assertEquals(IntSize(2, 3), IntSize(bitmap.width, bitmap.height))
            assertEquals(1, f.legacyCalls.get())
            assertEquals(0, f.decodes.get())
            assertEquals(0, f.pool.usage.bitmapCount)
            f.picker.close()
            assertTrue(f.picker.shelf.covers.isEmpty())
            assertTrue(f.parent.isActive)
        }

    @Test
    fun `无planner取消收尾保留已有封面且不新增legacy解码`() {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val options = PickerCoverOptions(plannerPresent = false, legacyDecode = { call ->
            if (call == 3) {
                entered.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS)) { "测试未释放legacy同步解码" }
            }
            ImageBitmap(2, 3)
        })
        try {
            withPickerCovers(options) { f ->
                try {
                    val first = f.library.importBook(f.writeBook("已有封面"))
                    f.load()
                    val original = assertNotNull(f.picker.shelf.covers[first.id])

                    f.picker.importBooks {
                        listOf("取消时新增一", "取消时新增二").map { title ->
                            PickedBookSelection(PickedBook(f.writeBook(title)), "$title.epub")
                        }
                    }
                    withTimeout(5_000) { entered.await() }
                    assertEquals(3, f.legacyCalls.get())
                    f.picker.leave()
                    release.countDown()
                    awaitCoverPicker { f.picker.shelf.loading == null }

                    assertEquals(3, f.picker.shelf.books.size, "取消时仍应对账已提交的书籍metadata")
                    assertEquals(setOf(first.id), f.picker.shelf.covers.keys)
                    assertSame(original, f.picker.shelf.covers[first.id])
                    assertEquals(3, f.legacyCalls.get(), "取消收尾不能再次启动legacy解码")
                } finally { release.countDown() }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `共父scope共池切库旧同步退出前新库不解码旧结果不发布`() {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val insideOld = AtomicBoolean()
        val options = PickerCoverOptions(decode = { size, call ->
            if (call == 1) {
                insideOld.set(true)
                try {
                    entered.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS)) { "测试未释放旧书库解码" }
                    ImageBitmap(size.width, size.height)
                } finally { insideOld.set(false) }
            } else {
                assertFalse(insideOld.get(), "新库不能在旧同步 callback 退出前开始解码")
                ImageBitmap(size.width, size.height)
            }
        })
        try {
            withPickerCovers(options) { f ->
                try {
                    val old = f.library.importBook(f.writeBook("旧书库"))
                    f.picker.loadLibrary()
                    withTimeout(5_000) { entered.await() }
                    f.picker.close()
                    assertTrue(f.picker.shelf.covers.isEmpty())
                    assertEquals(1, f.pool.usage.tasks)
                    assertEquals(1, f.pool.usage.retiringTasks)
                    val directory = f.root / "second-library"
                    val library = LibraryStore(directory)
                    val entry = library.importBook(f.writeBook("新书库"))
                    val next = f.createPicker(library, directory)
                    next.loadLibrary()
                    assertEquals(1, f.decodes.get())
                    assertTrue(f.parent.isActive)
                    release.countDown()
                    awaitCoverPicker { next.shelf.ready && next.shelf.loading == null }
                    awaitCoverPicker { f.picker.shelf.loading == null }
                    assertNotNull(next.shelf.covers[entry.id])
                    assertFalse(old.id in next.shelf.covers)
                    assertTrue(f.picker.shelf.covers.isEmpty())
                    assertEquals(2, f.decodes.get())
                    assertEquals(9_600L, f.pool.usage.estimatedBitmapBytes)
                    next.close()
                    assertEquals(0, f.pool.usage.bitmapCount)
                    assertTrue(f.parent.isActive)
                } finally { release.countDown() }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `取消导入仍对账已提交metadata但收尾不新增封面解码且随后可重载`() {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        try {
            withPickerCovers { f ->
                try {
                    f.load()
                    val first = f.writeBook("已提交")
                    val second = f.writeBook("未处理")
                    var releasedSecond = false
                    f.picker.importBooks {
                        listOf(PickedBookSelection(PickedBook(first, cleanup = {
                            entered.complete(Unit)
                            check(release.await(5, TimeUnit.SECONDS)) { "测试未释放导入清理" }
                        }), "已提交.epub"), PickedBookSelection(PickedBook(second, cleanup = {
                            releasedSecond = true
                        }), "未处理.epub"))
                    }
                    withTimeout(5_000) { entered.await() }
                    f.picker.leave()
                    release.countDown()
                    awaitCoverPicker { f.picker.shelf.loading == null }
                    assertEquals("已提交", f.picker.shelf.books.single().title)
                    assertEquals(1, f.library.books().size)
                    assertTrue(releasedSecond)
                    assertTrue(f.picker.shelf.covers.isEmpty())
                    assertEquals(0, f.decodes.get())
                    assertTrue(f.picker.shelf.importSummary.orEmpty().contains("已停止导入"))
                    f.load()
                    assertEquals(1, f.picker.shelf.covers.size)
                    assertEquals(1, f.decodes.get())
                } finally { release.countDown() }
            }
        } finally { release.countDown() }
    }

    @Test
    fun `移除及分组提交后关闭库仍完成磁盘对账但不复活封面`() {
        for (action in listOf("移除", "分组")) {
            val files = CoverIndexGate()
            try {
                withPickerCovers(PickerCoverOptions(files = files)) { f ->
                    try {
                        val first = f.library.importBook(f.writeBook("已有封面"))
                        f.load()
                        val missing = f.library.importBook(f.writeBook("尚未刷新封面"))
                        files.block.set(true)
                        if (action == "移除") {
                            f.picker.toggleSelection()
                            f.picker.open(first, coverTestFonts())
                            f.picker.removeSelected {}
                        } else f.picker.saveGroup(null, "已提交组", emptySet()) {}
                        withTimeout(5_000) { files.entered.await() }
                        f.picker.close()
                        assertTrue(f.picker.shelf.covers.isEmpty())
                        files.release.countDown()
                        awaitCoverPicker { f.picker.shelf.loading == null }
                        val snapshot = LibraryStore(f.root / "library").snapshot()
                        assertTrue(snapshot.books.any { it.id == missing.id && it.removedAt == null })
                        if (action == "移除") assertNotNull(snapshot.books.single { it.id == first.id }.removedAt)
                        else assertEquals("已提交组", snapshot.groups.single().name)
                        assertTrue(f.picker.shelf.covers.isEmpty())
                        assertEquals(1, f.decodes.get(), "关闭后的不可取消收尾不能开始尚缺封面的解码")
                        assertEquals(0, f.pool.usage.bitmapCount)
                        assertTrue(f.parent.isActive)
                    } finally { files.release.countDown() }
                }
            } finally { files.release.countDown() }
        }
    }
}

private data class PickerCoverOptions(
    val plannerPresent: Boolean = true,
    val useManagedCovers: Boolean = plannerPresent,
    val maxSize: IntSize = IntSize(60, 40),
    val pixelLimit: Long = 57_600,
    val files: FileSystem = FileSystem.SYSTEM,
    val decode: (IntSize, Int) -> ImageBitmap? = { size, _ -> ImageBitmap(size.width, size.height) },
    val legacyDecode: (Int) -> ImageBitmap? = { ImageBitmap(2, 3) },
)

private class PickerCoverFixture(val root: Path, val parent: Job, scope: CoroutineScope, options: PickerCoverOptions) {
    val legacyCalls = AtomicInteger()
    val decodes = AtomicInteger()
    val library = LibraryStore(root / "library", options.files)
    private val pickers = mutableListOf<ReaderPicker>()
    private val planner: (ByteArray, Int?) -> ReaderImageDecodePlan? = { bytes, width ->
        assertContentEquals(pickerCoverBytes, bytes)
        // 合法 PNG 仍走真实书库；假几何只服务 common 生命周期测试。
        val request = readerImageDecodeRequest(options.maxSize * 2, width)
        request?.let {
            object : ReaderImageDecodePlan {
                override val sourceSize = it.expectedSourceSize
                override val outputSize = it.outputSize
                override val peakEstimatedPixelBytes = it.peakEstimatedPixelBytes
                override fun decode(bytes: ByteArray): ImageBitmap? = options.decode(outputSize, decodes.incrementAndGet())
            }
        }
    }
    val pool = BookshelfCoverResources(planner, BookshelfCoverPolicy(options.maxSize, options.pixelLimit))
    private val newPicker: (LibraryStore, Path) -> ReaderPicker = { store, directory ->
        ReaderPicker(scope, store, { options.legacyDecode(legacyCalls.incrementAndGet()) }, directory / "images",
            ReaderPreferencesStore(directory), planImageDecode = planner.takeIf { options.plannerPresent },
            coverResources = pool, useManagedCovers = options.useManagedCovers)
    }
    val picker = createPicker(library, root / "library")

    fun createPicker(store: LibraryStore, directory: Path): ReaderPicker = newPicker(store, directory).also { pickers.add(it) }

    suspend fun load() {
        picker.loadLibrary()
        awaitCoverPicker { picker.shelf.ready && picker.shelf.loading == null }
    }

    fun writeBook(title: String, hasCover: Boolean = true): Path {
        val path = root / "$title.epub"
        val item = if (hasCover) "<item id='cover' href='cover.png' media-type='image/png' properties='cover-image'/>" else ""
        val entries = linkedMapOf(
            "OPS/book.opf" to ("<package xmlns:dc='http://purl.org/dc/elements/1.1/'><metadata>" +
                "<dc:title>$title</dc:title><dc:creator>真实作者</dc:creator></metadata><manifest>" +
                "<item id='chapter' href='chapter.xhtml' media-type='application/xhtml+xml'/>$item</manifest>" +
                "<spine><itemref idref='chapter'/></spine></package>").encodeToByteArray(),
            "OPS/chapter.xhtml" to "<html><body><p>真实正文$title</p></body></html>".encodeToByteArray(),
        )
        if (hasCover) entries["OPS/cover.png"] = pickerCoverBytes
        ZipOutputStream(Files.newOutputStream(java.nio.file.Path.of(path.toString()))).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
        }
        return path
    }

    suspend fun close() {
        pickers.forEach { it.close() }
        pool.close()
        withTimeout(5_000) { parent.cancelAndJoin(); pool.awaitClosed() }
    }
}

private class CoverIndexGate : ForwardingFileSystem(FileSystem.SYSTEM) {
    val block = AtomicBoolean()
    val entered = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)

    override fun atomicMove(source: Path, target: Path) {
        super.atomicMove(source, target)
        if (target.name == "index.xml" && block.compareAndSet(true, false)) {
            entered.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS)) { "测试未释放书库索引发布" }
        }
    }
}

private fun withPickerCovers(options: PickerCoverOptions = PickerCoverOptions(), test: suspend (PickerCoverFixture) -> Unit) = runBlocking {
    val root = Files.createTempDirectory("s88a-picker-covers-").toString().toPath()
    val parent = Job(coroutineContext[Job])
    val fixture = PickerCoverFixture(root, parent, CoroutineScope(coroutineContext + parent), options)
    try { test(fixture) } finally {
        try { fixture.close() } finally { FileSystem.SYSTEM.deleteRecursively(root) }
    }
}

private fun coverTestFonts() = ReaderFontPlatform({ createFontFamilyResolver() }) { error("夹具不含书内字体") }

private suspend fun awaitCoverPicker(condition: () -> Boolean) {
    withTimeout(5_000) { while (!condition()) delay(1) }
}

private val pickerCoverBytes = Base64.getDecoder().decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a5x8AAAAASUVORK5CYII=",
)
