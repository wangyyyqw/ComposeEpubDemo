package dev.composeepub.demo.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.library.BookEntry
import dev.composeepub.demo.library.LibraryStore
import dev.composeepub.demo.position.progressBookEntries
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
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

/** 正式 Picker、真实书库 IO 与 Compose 纸面之间的退出屏障，不替换生产保存回调。 */
class ReaderLifecycleTest {
    @Test
    fun `真实指针最后位移在宿主关闭前落盘并等待资源释放`() = withLifecyclePicker { fixture ->
        val entry = fixture.import()
        val reader = fixture.open(entry)
        lateinit var paper: ScrollPaperScene
        var closing: Deferred<String?>? = null
        var actual: ReaderScrollViewport? = null
        val observer = Modifier.nestedScroll(object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && consumed.y != 0f && closing == null) {
                    actual = paper.viewport()
                    closing = fixture.host.async(start = CoroutineStart.UNDISPATCHED) { fixture.picker.closeFromHost() }
                }
                return Offset.Zero
            }
        })
        withPaperScene(reader, cssSize = IntSize(240, 280), modifier = observer) {
            paper = it
            paper.settle()
            fixture.awaitSaved(reader)
            fixture.writes.block = true
            paper.drag(Offset(120f, 230f), Offset(120f, 80f))
            withTimeout(5_000) { fixture.writes.started.await() }
            val exit = assertNotNull(closing)
            assertFalse(exit.isCompleted, "进度原子写入仍受阻，宿主不能先结束退出回调")
            fixture.writes.release.countDown()
            assertNull(withTimeout(5_000) { exit.await() })
            val saved = LibraryStore(fixture.directory).books().single()
            assertEquals(actual?.pageIndex, saved.pageHint?.pageIndex)
            assertEquals(actual?.offset, saved.pageHint?.scrollOffset, "同栈关闭必须同步采样未合帧的真实列表")
            assertNull(fixture.picker.session)
            assertEquals(fixture.fontReads.get(), fixture.fontReleases.get())
        }
    }

    @Test
    fun `失焦刷新等待当前写入且保持阅读和字体租约`() = withLifecyclePicker { fixture ->
        val entry = fixture.import()
        val reader = fixture.open(entry)
        fixture.awaitSaved(reader)
        val released = fixture.fontReleases.get()
        fixture.writes.block = true
        reader.stageScrollPosition(0, 1, 37.25f, reader.navigationVersion)
        val flush = fixture.host.async(start = CoroutineStart.UNDISPATCHED) { fixture.picker.flushFromHost() }
        withTimeout(5_000) { fixture.writes.started.await() }
        assertFalse(flush.isCompleted, "后台刷新应等现有进度保存，不在排队后立即报告完成")
        fixture.writes.release.countDown()
        withTimeout(5_000) { flush.await() }
        assertSame(reader, fixture.picker.session)
        assertNotNull(reader.currentPage)
        assertEquals(released, fixture.fontReleases.get())
        assertEquals(37.25f, LibraryStore(fixture.directory).books().single().pageHint?.scrollOffset)
    }

    @Test
    fun `取消后保留已交付可见页和已确认位置且拒绝新stage`() = withLifecyclePicker { fixture ->
        val entry = fixture.import()
        val reader = fixture.open(entry)
        reader.stageScrollPosition(0, 1, 37.25f, reader.navigationVersion)
        reader.flushScrollPosition()
        val page = assertNotNull(reader.currentPage)
        val cfi = assertNotNull(reader.currentCfi)
        val text = reader.currentLineText
        val position = assertNotNull(reader.currentPosition)
        fixture.picker.leave()
        awaitLifecycle { fixture.picker.shelf.loading == null }
        assertSame(page, reader.currentPage, "冻结Flutter dispose后page仍返回pager已交付内容")
        assertEquals(cfi, reader.currentCfi)
        assertEquals(text, reader.currentLineText)
        reader.stageScrollPosition(0, 0, 0f, reader.navigationVersion)
        reader.registerViewportSnapshotProvider { ReaderScrollViewport(0, 0, 0f, reader.navigationVersion) }
        reader.flushScrollPosition()
        assertEquals(position, reader.currentPosition)
        assertEquals(cfi, reader.currentCfi)
    }

    @Test
    fun `开书未发布时重复关闭均等原任务退出且不发布迟到会话`() = withLifecyclePicker { fixture ->
        val entry = fixture.import()
        fixture.picker.open(entry, fixture.platform)
        assertNull(fixture.picker.session)
        val first = fixture.host.async(start = CoroutineStart.UNDISPATCHED) { fixture.picker.closeFromHost() }
        val second = fixture.host.async(start = CoroutineStart.UNDISPATCHED) { fixture.picker.closeFromHost() }
        assertNull(withTimeout(5_000) { first.await() })
        assertNull(withTimeout(5_000) { second.await() })
        assertNull(fixture.picker.shelf.loading, "完成回调发生前应完成取消收尾")
        assertNull(fixture.picker.session)
        assertEquals(fixture.fontReads.get(), fixture.fontReleases.get())
        assertTrue(fixture.owner.isActive, "退出单个宿主不能取消共享的父scope")
    }

    @Test
    fun `退出保存失败仍等待释放并返回原有具体错误`() = withLifecyclePicker { fixture ->
        val entry = fixture.import()
        val reader = fixture.open(entry)
        fixture.awaitSaved(reader)
        fixture.writes.fail = true
        reader.stageScrollPosition(0, 1, 37.25f, reader.navigationVersion)
        val error = fixture.picker.closeFromHost()
        assertEquals("阅读进度保存失败，请检查设备存储空间。", error)
        assertEquals(error, fixture.picker.shelf.error)
        assertNull(fixture.picker.shelf.loading)
        assertNull(fixture.picker.session)
        assertNotNull(reader.currentPosition)
        assertEquals(fixture.fontReads.get(), fixture.fontReleases.get())
        assertEquals(error, fixture.picker.closeFromHost(), "重复关闭不重开或重复释放资源")
    }
}

/** 负控直接走旧产品已有close/flush入口；候选通过同一宿主适配器调用新的等待入口。 */
private suspend fun ReaderPicker.closeFromHost(): String? {
    val method = javaClass.methods.firstOrNull { it.name == "closeAndJoin" }
        ?: run { close(); return null }
    return suspendCoroutineUninterceptedOrReturn { method.invoke(this, it) }
}

private suspend fun ReaderPicker.flushFromHost() {
    val method = javaClass.methods.firstOrNull { it.name == "flushProgress" }
        ?: run { session?.flushScrollPosition(); return }
    suspendCoroutineUninterceptedOrReturn<Unit> { method.invoke(this, it) }
}

private class LifecycleWrites : ForwardingFileSystem(FileSystem.SYSTEM) {
    @Volatile var block = false
    @Volatile var fail = false
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)

    override fun atomicMove(source: Path, target: Path) {
        if (target.name == "index.xml") {
            if (block) {
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS)) { "测试未释放进度写入" }
            }
            if (fail) throw IOException("模拟进度磁盘写满")
        }
        super.atomicMove(source, target)
    }
}

private class LifecyclePicker(val directory: Path, val owner: Job, val host: CoroutineScope, scope: CoroutineScope) {
    val writes = LifecycleWrites()
    val library = LibraryStore(directory, files = writes)
    val picker = ReaderPicker(scope, library, { null }, directory / "images", ReaderPreferencesStore(directory))
    val fontReads = AtomicInteger()
    val fontReleases = AtomicInteger()
    val platform = ReaderFontPlatform({ createFontFamilyResolver() }) { request ->
        fontReads.incrementAndGet()
        val loaded = request.inMemory(::Font)
        LoadedBookFont(loaded.font) { loaded.release(); fontReleases.incrementAndGet() }
    }

    suspend fun import(): BookEntry {
        val path = directory.parent!! / "lifecycle.epub"
        val entries = progressBookEntries(listOf("<p>${"FIRST SECOND THIRD ".repeat(200)}</p>"),
            "html,body,p{margin:0;padding:0}p{font-family:Life;font-size:16px;line-height:24px}" +
                "@font-face{font-family:Life;src:url(life.ttf)}").toMutableMap()
        entries["OPS/life.ttf"] = syntheticTrueTypeFont()
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
            "<item id='life' href='life.ttf' media-type='font/ttf'/></manifest>").encodeToByteArray()
        ZipOutputStream(Files.newOutputStream(java.nio.file.Path.of(path.toString()))).use { zip ->
            for ((name, bytes) in entries) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
        }
        return library.importBook(path)
    }

    suspend fun open(entry: BookEntry): ReaderSession {
        picker.open(entry, platform)
        awaitLifecycle { picker.session != null }
        return assertNotNull(picker.session).also { reader ->
            reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
            reader.setViewport(IntSize(240, 280), TextMeasurer(reader.fontResolver, Density(1f), LayoutDirection.Ltr))
            awaitLifecycle { reader.currentChapterPageCount != null }
        }
    }

    suspend fun awaitSaved(reader: ReaderSession) {
        val position = assertNotNull(reader.currentPosition)
        awaitLifecycle { library.books().single().let { it.cfi == position.cfi && it.pageHint == position.pageHint } }
    }
}

private fun withLifecyclePicker(test: suspend (LifecyclePicker) -> Unit) = runBlocking {
    val root = Files.createTempDirectory("reader-lifecycle-").toString().toPath()
    val owner = Job(coroutineContext[Job])
    val fixture = LifecyclePicker(root / "library", owner, CoroutineScope(coroutineContext), CoroutineScope(coroutineContext + owner))
    try {
        fixture.picker.loadLibrary()
        awaitLifecycle { fixture.picker.shelf.ready && fixture.picker.shelf.loading == null }
        test(fixture)
    } finally {
        fixture.writes.release.countDown()
        fixture.picker.close()
        owner.cancelAndJoin()
        FileSystem.SYSTEM.deleteRecursively(root)
    }
}

private suspend fun awaitLifecycle(condition: suspend () -> Boolean) = withTimeout(5_000) {
    while (!condition()) delay(1)
}
