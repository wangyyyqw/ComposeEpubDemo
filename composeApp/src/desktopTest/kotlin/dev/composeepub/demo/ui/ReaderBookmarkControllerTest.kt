package dev.composeepub.demo.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.library.BookEntry
import dev.composeepub.demo.library.LibraryStore
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
import okio.Buffer
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.ForwardingSource
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Source
import okio.SYSTEM
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 真实 Picker、书库原子文件和 Session 分页链路，不替换控制器的生产存储接口。 */
class ReaderBookmarkControllerTest {
    @Test
    fun `书签标签使用目录章名物理页号和完整显示行`() = withBookmarkPicker { fixture ->
        val entry = fixture.importBook("display-line", listOf(
            "<p style='text-transform:uppercase;white-space:pre-wrap'>  straße   😀显示行文字。${"后续原文".repeat(30)}</p>",
        ))
        val reader = fixture.open(entry)
        val page = assertNotNull(reader.currentPage)
        val line = page.lines.first()
        val display = line.textLayout.layoutInput.text.text.substring(line.layoutStart, line.layoutEnd).trim()
        assertTrue(display.contains("STRAßE"), "冻结 Dart 使用简单大小写转换，ß 不扩展为 SS")
        assertTrue(page.sourceText.contains("straße"), "显示文字不能取代原文坐标")
        val controller = assertNotNull(fixture.picker.bookmarks)

        controller.toggleCurrentPage()
        awaitBookmarks { !controller.busy }

        assertEquals("正文 · 第 1 页 · $display", controller.bookmarks.single().label)
        assertEquals(controller.bookmarks, LibraryStore(fixture.directory).bookmarks(entry.id))
    }

    @Test
    fun `连续模式行内偏移的书签标签保留真实物理页号`() = withBookmarkPicker { fixture ->
        val entry = fixture.importBook("scroll-line", listOf(
            (0..60).joinToString("") { "<p style='font-size:16px;line-height:20px'>row${it.toString().padStart(3, '0')}</p>" },
        ))
        val reader = fixture.open(entry)
        awaitBookmarks { !reader.currentChapterPending }
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        val source = reader.scrollPages.first { it.pageIndex > 0 && it.segment.content.lines.size >= 2 }
        val line = source.segment.content.lines[1]
        val display = line.textLayout.layoutInput.text.text.substring(line.layoutStart, line.layoutEnd).trim()
        reader.stageScrollPosition(source.chapterIndex, source.pageIndex, line.rect.top, reader.navigationVersion)
        assertNull(reader.currentChapterPageNumber, "连续模式页脚仍不展示分页页号")
        val controller = assertNotNull(fixture.picker.bookmarks)

        controller.toggleCurrentPage()
        awaitBookmarks { !controller.busy }

        val saved = controller.bookmarks.single()
        assertEquals(line.firstCfi, saved.cfi)
        assertEquals("正文 · 第 ${source.pageIndex + 1} 页 · $display", saved.label)
        assertEquals(listOf(saved), LibraryStore(fixture.directory).bookmarks(entry.id))
    }

    @Test
    fun `真实列表消费尚未stage时添加书签先同步捕获同一行标签与CFI`() = withBookmarkPicker { fixture ->
        val entry = fixture.importBook("last-bookmark-line", listOf(
            (0..100).joinToString("") { "<p style='font-size:16px;line-height:20px'>row${it.toString().padStart(3, '0')}</p>" },
        ))
        val reader = fixture.open(entry)
        val controller = assertNotNull(fixture.picker.bookmarks)
        lateinit var paper: ScrollPaperScene
        var expected: Pair<String, String>? = null
        val observe = Modifier.nestedScroll(object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || consumed.y == 0f || expected != null) return Offset.Zero
                val actual = paper.viewport()
                val page = reader.scrollPages.first { it.chapterIndex == actual.chapterIndex && it.pageIndex == actual.pageIndex }
                val line = page.segment.content.lines.firstOrNull { actual.offset + 0.01f < it.rect.bottom }
                    ?: return Offset.Zero
                val cfi = line.firstCfi ?: return Offset.Zero
                if (cfi == reader.currentCfi) return Offset.Zero
                val display = line.textLayout.layoutInput.text.text.substring(line.layoutStart, line.layoutEnd).trim()
                expected = cfi to "正文 · 第 ${actual.pageIndex + 1} 页 · $display"
                controller.toggleCurrentPage()
                return Offset.Zero
            }
        })
        withPaperScene(reader, cssSize = IntSize(240, 280), modifier = observe) {
            paper = it
            paper.settle()
            paper.drag(Offset(120f, 230f), Offset(120f, 50f))
            val captured = assertNotNull(expected, "须在真实消费同栈捕获尚未 stage 的新可见行")
            awaitBookmarks { !controller.busy }
            val saved = controller.bookmarks.single()
            assertEquals(captured.first, saved.cfi)
            assertEquals(captured.second, saved.label)
            assertEquals(listOf(saved), LibraryStore(fixture.directory).bookmarks(entry.id))
        }
    }

    @Test
    fun `没有本章目录项时书签沿用最近前置目录章名`() = withBookmarkPicker { fixture ->
        val entry = fixture.importBook("nearest-title", listOf("<p>第一章</p>", "<p>第二章显示行</p>"))
        val reader = fixture.open(entry)
        reader.navigate(ReaderNavigationTarget.Cfi(fixture.point(entry, 1, 0)))
        awaitBookmarks { reader.navigationState == ReaderNavigationState.Idle && reader.currentChapterIndex == 1 }
        val controller = assertNotNull(fixture.picker.bookmarks)

        controller.toggleCurrentPage()
        awaitBookmarks { !controller.busy }

        assertEquals("正文 · 第 1 页 · 第二章显示行", controller.bookmarks.single().label)
        assertEquals(1, controller.bookmarks.single().chapterIndex)
    }

    @Test
    fun `页内导航后新增书签保存可见页首且不改写逻辑导航锚点`() = withBookmarkPicker { fixture ->
        val entry = fixture.importBook("visible")
        val reader = fixture.open(entry)
        val controller = assertNotNull(fixture.picker.bookmarks)
        val visible = assertNotNull(reader.currentCfi)
        val target = fixture.point(entry, 0, 5)
        assertTrue(visible != target)

        reader.navigate(ReaderNavigationTarget.Cfi(target))
        awaitBookmarks { reader.navigationState == ReaderNavigationState.Idle }
        assertEquals(target, reader.readingCfi)
        controller.toggleCurrentPage()
        awaitBookmarks { !controller.busy }

        assertEquals(visible, controller.bookmarks.single().cfi, "实际落盘书签应使用可见页首而非页内导航目标")
        assertEquals(controller.bookmarks, fixture.library.bookmarks(entry.id))
        assertEquals(target, reader.readingCfi)
        assertEquals(visible, reader.currentCfi)
    }

    @Test
    fun `Picker绑定单书生命周期重复点击去重关书重建后可取消`() = withBookmarkPicker { fixture ->
        val entry = fixture.importBook("first")
        val reader = fixture.open(entry, layout = false)
        val controller = assertNotNull(fixture.picker.bookmarks)
        assertEquals(entry.id, controller.bookId)
        assertFalse(controller.canToggle)
        fixture.layout(reader)
        assertTrue(controller.canToggle)
        val page = reader.currentPage
        val anchor = reader.currentCfi
        controller.toggleCurrentPage()
        controller.toggleCurrentPage()
        awaitBookmarks { !controller.busy }
        val saved = controller.bookmarks.single()
        assertEquals(anchor, saved.cfi)
        assertTrue(saved.label.contains("abcdefghij"))
        assertEquals(listOf(saved), fixture.library.bookmarks(entry.id))
        assertSame(reader, fixture.picker.session)
        assertSame(page, reader.currentPage)
        assertEquals(anchor, reader.currentCfi)
        fixture.leave()
        assertFalse(controller.canToggle)
        assertNull(fixture.picker.bookmarks)
        val reopened = fixture.open(entry)
        val next = assertNotNull(fixture.picker.bookmarks)
        assertEquals(listOf(saved), next.bookmarks)
        assertTrue(next.currentPageBookmarks.isNotEmpty())
        next.toggleCurrentPage()
        awaitBookmarks { !next.busy }
        assertTrue(next.bookmarks.isEmpty())
        assertTrue(LibraryStore(fixture.directory).bookmarks(entry.id).isEmpty())
        assertSame(reopened, fixture.picker.session)
    }

    @Test
    fun `当前页所有内点一并取消其他页与其他章保留且后端顺序不变`() = withBookmarkPicker { fixture ->
        val entry = fixture.importBook("multi", listOf(longBody, longBody))
        val first = assertNotNull(fixture.library.addBookmark(entry.id, fixture.point(entry, 0, 2), 0, "二"))
        val second = assertNotNull(fixture.library.addBookmark(entry.id, fixture.point(entry, 0, 5), 0, "五"))
        val far = assertNotNull(fixture.library.addBookmark(entry.id, fixture.point(entry, 0, 700), 0, "远页"))
        val other = assertNotNull(fixture.library.addBookmark(entry.id, fixture.point(entry, 1, 2), 1, "另一章"))
        val reader = fixture.open(entry)
        val controller = assertNotNull(fixture.picker.bookmarks)
        val anchor = reader.currentCfi
        assertTrue(listOf(first, second).all { it.cfi != anchor })
        assertEquals(listOf(first, second, far, other), controller.bookmarks)
        assertEquals(listOf(first, second), controller.currentPageBookmarks)
        controller.toggleCurrentPage()
        awaitBookmarks { !controller.busy }
        assertEquals(listOf(far, other), controller.bookmarks)
        assertEquals(listOf(far, other), fixture.library.bookmarks(entry.id))
        assertEquals(anchor, reader.currentCfi)
    }

    @Test
    fun `原子替换完成前不发布添加失败保留旧列表且重试仍用捕获锚点`() = withBookmarkPicker { fixture ->
        val entry = fixture.importBook("atomic")
        val reader = fixture.open(entry)
        val controller = assertNotNull(fixture.picker.bookmarks)
        val anchor = reader.currentCfi
        fixture.files.blockWrite = true
        controller.toggleCurrentPage()
        withTimeout(5_000) { fixture.files.writeStarted.await() }
        assertTrue(controller.busy)
        assertFalse(controller.canToggle)
        assertTrue(controller.bookmarks.isEmpty())
        assertFalse(FileSystem.SYSTEM.exists(fixture.bookmarkPath(entry)))
        assertSame(reader, fixture.picker.session)
        fixture.files.failAtWrite = 1
        fixture.files.writeRelease.countDown()
        awaitBookmarks { !controller.busy }
        assertTrue(controller.bookmarks.isEmpty())
        assertNotNull(controller.error)
        assertIs<ReaderBookmarkPanelState.Ready>(controller.state)
        assertTrue(LibraryStore(fixture.directory).bookmarks(entry.id).isEmpty())
        reader.commit(PageTarget(0, 1))
        assertTrue(reader.currentCfi != anchor)
        fixture.files.failAtWrite = 0
        controller.retry()
        awaitBookmarks { !controller.busy }
        assertNull(controller.error)
        assertEquals(anchor, controller.bookmarks.single().cfi)
        assertEquals(controller.bookmarks, fixture.library.bookmarks(entry.id))
    }

    @Test
    fun `取消本页多书签部分原子成功后失败不复活已删项并可重试`() = withBookmarkPicker { fixture ->
        val entry = fixture.importBook("partial")
        val first = assertNotNull(fixture.library.addBookmark(entry.id, fixture.point(entry, 0, 2), 0, "二"))
        val second = assertNotNull(fixture.library.addBookmark(entry.id, fixture.point(entry, 0, 5), 0, "五"))
        val reader = fixture.open(entry)
        val controller = assertNotNull(fixture.picker.bookmarks)
        fixture.files.failAtWrite = fixture.files.writes.get() + 2
        controller.toggleCurrentPage()
        awaitBookmarks { !controller.busy }
        assertEquals(listOf(second), controller.bookmarks)
        assertTrue(controller.bookmarks.none { it.id == first.id })
        assertNotNull(controller.error)
        assertEquals(listOf(second), fixture.library.bookmarks(entry.id))
        controller.retry()
        awaitBookmarks { !controller.busy }
        assertNull(controller.error)
        assertTrue(controller.bookmarks.isEmpty())
        assertSame(reader, fixture.picker.session)
    }

    @Test
    fun `损坏书签读取及重试显式失败不覆盖文件也不关闭阅读`() = withBookmarkPicker { fixture ->
        val entry = fixture.importBook("corrupt")
        val file = fixture.bookmarkPath(entry)
        val corrupt = "<bookmarks version=\"1\""
        FileSystem.SYSTEM.write(file) { writeUtf8(corrupt) }
        val reader = fixture.open(entry)
        val controller = assertNotNull(fixture.picker.bookmarks)
        assertIs<ReaderBookmarkPanelState.Failed>(controller.state)
        assertFalse(controller.canToggle)
        controller.toggleCurrentPage()
        controller.retry()
        awaitBookmarks { !controller.busy }
        assertIs<ReaderBookmarkPanelState.Failed>(controller.state)
        assertEquals(corrupt, FileSystem.SYSTEM.read(file) { readUtf8() })
        assertSame(reader, fixture.picker.session)
        assertNotNull(reader.currentPage)
    }

    @Test
    fun `关书取消迟到读取换书后新控制器只发布新书数据`() = withBookmarkPicker { fixture ->
        val first = fixture.importBook("late-first")
        val second = fixture.importBook("late-second", listOf("<p>第二本正文</p>"))
        val oldBookmark = assertNotNull(fixture.library.addBookmark(first.id, fixture.point(first, 0, 2), 0, "旧书"))
        val newBookmark = assertNotNull(fixture.library.addBookmark(second.id, fixture.point(second, 0, 2), 0, "新书"))
        fixture.files.blockRead = true
        fixture.open(first, layout = false, awaitLoad = false)
        val old = assertNotNull(fixture.picker.bookmarks)
        withTimeout(5_000) { fixture.files.readStarted.await() }
        fixture.picker.leave()
        assertNull(fixture.picker.bookmarks)
        assertFalse(old.canToggle)
        old.retry()
        fixture.files.blockRead = false
        fixture.files.readRelease.countDown()
        awaitBookmarks { fixture.picker.shelf.loading == null }
        val reader = fixture.open(second)
        val current = assertNotNull(fixture.picker.bookmarks)
        assertEquals(second.id, current.bookId)
        assertEquals(listOf(newBookmark), current.bookmarks)
        assertTrue(old.bookmarks.isEmpty(), "已关闭控制器不接收旧读取结果")
        assertEquals(listOf(oldBookmark), fixture.library.bookmarks(first.id))
        assertSame(reader, fixture.picker.session)
    }

    @Test
    fun `书签严格导航坏端点保留原页与面板成功后才收起且Loading禁添加`() = withBookmarkPicker { fixture ->
        val entry = fixture.importBook("navigate", listOf(longBody, longBody, longBody, longBody))
        val reader = fixture.open(entry)
        val controller = assertNotNull(fixture.picker.bookmarks)
        val menu = ReaderMenuState(reader.toc)
        menu.showBookmarks()
        val page = reader.currentPage
        val anchor = reader.currentCfi
        val invalid = "epubcfi(/6/2!/4/2/1:99999)"
        menu.beginNavigation()
        reader.navigate(ReaderNavigationTarget.Cfi(invalid))
        awaitBookmarks { reader.navigationState !is ReaderNavigationState.Loading }
        menu.settleNavigation(reader.navigationState)
        assertIs<ReaderNavigationState.Failed>(reader.navigationState)
        assertEquals(ReaderMenuLayer.Bookmarks, menu.layer)
        assertSame(page, reader.currentPage)
        assertEquals(anchor, reader.currentCfi)
        menu.beginNavigation()
        reader.navigate(ReaderNavigationTarget.Cfi(fixture.point(entry, 3, 2)))
        assertIs<ReaderNavigationState.Loading>(reader.navigationState)
        assertFalse(controller.canToggle)
        controller.toggleCurrentPage()
        assertTrue(controller.bookmarks.isEmpty())
        awaitBookmarks { reader.navigationState !is ReaderNavigationState.Loading }
        menu.settleNavigation(reader.navigationState)
        assertEquals(ReaderNavigationState.Idle, reader.navigationState)
        assertEquals(ReaderMenuLayer.Reading, menu.layer)
        assertTrue(reader.currentCfi != anchor)
    }
}

private val longBody = "<p>${"abcdefghij ".repeat(80)}</p>"

private class BookmarkFixture(val root: Path, scope: CoroutineScope) {
    val directory = root / "library"
    val files = BookmarkFiles()
    val library = LibraryStore(directory, files)
    val picker = ReaderPicker(scope, library, { null }, directory / "images", ReaderPreferencesStore(directory))

    suspend fun importBook(name: String, bodies: List<String> = listOf(longBody)): BookEntry {
        val source = root / "$name.epub"
        val entries = progressBookEntries(bodies, "p { margin:0; padding:0; text-align:left; }").toMutableMap()
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("进度测试", name).encodeToByteArray()
        ZipOutputStream(Files.newOutputStream(java.nio.file.Path.of(source.toString()))).use { zip ->
            for ((path, bytes) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return library.importBook(source)
    }

    suspend fun open(entry: BookEntry, layout: Boolean = true, awaitLoad: Boolean = true): ReaderSession {
        picker.loadLibrary()
        awaitBookmarks { picker.shelf.ready && picker.shelf.loading == null }
        picker.open(entry, ReaderFontPlatform({ createFontFamilyResolver() }) { error("输入不含书内字体") })
        awaitBookmarks { picker.session != null }
        val reader = assertNotNull(picker.session)
        if (awaitLoad) awaitBookmarks { picker.bookmarks?.busy == false }
        if (layout) this.layout(reader)
        return reader
    }

    suspend fun layout(reader: ReaderSession) {
        val measurer = TextMeasurer(reader.fontResolver, Density(1f), LayoutDirection.Ltr)
        reader.setViewport(IntSize(200, 120), measurer)
        awaitBookmarks { reader.currentPage != null }
    }

    suspend fun leave() {
        picker.leave()
        awaitBookmarks { picker.shelf.loading == null }
    }

    fun bookmarkPath(entry: BookEntry): Path = directory / entry.id / "bookmarks.xml"

    fun point(entry: BookEntry, chapter: Int, offset: Int): String {
        val book = EpubBook.open(library.bookPath(entry))
        return try { assertNotNull(ChapterCfiIndex(book.loadChapter(chapter)).pointAt(listOf(1, 0, 0), offset)) }
        finally { book.close() }
    }
}

private class BookmarkFiles : ForwardingFileSystem(FileSystem.SYSTEM) {
    @Volatile var blockWrite = false
    @Volatile var blockRead = false
    @Volatile var failAtWrite = 0
    val writes = AtomicInteger()
    val writeStarted = CompletableDeferred<Unit>()
    val readStarted = CompletableDeferred<Unit>()
    val writeRelease = CountDownLatch(1)
    val readRelease = CountDownLatch(1)

    override fun atomicMove(source: Path, target: Path) {
        if (target.name == "bookmarks.xml") {
            val number = writes.incrementAndGet()
            if (blockWrite) {
                writeStarted.complete(Unit)
                check(writeRelease.await(5, TimeUnit.SECONDS)) { "测试未释放书签原子替换" }
            }
            if (number == failAtWrite) throw IOException("模拟书签磁盘写入失败")
        }
        super.atomicMove(source, target)
    }

    override fun source(file: Path): Source {
        val source = super.source(file)
        if (file.name != "bookmarks.xml" || !blockRead) return source
        return object : ForwardingSource(source) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                readStarted.complete(Unit)
                check(readRelease.await(5, TimeUnit.SECONDS)) { "测试未释放书签读取" }
                return super.read(sink, byteCount)
            }
        }
    }
}

private fun withBookmarkPicker(test: suspend (BookmarkFixture) -> Unit) = runBlocking {
    val root = Files.createTempDirectory("reader-bookmark-controller-").toString().toPath()
    val job = Job(coroutineContext[Job])
    val fixture = BookmarkFixture(root, CoroutineScope(coroutineContext + job))
    try { test(fixture) } finally {
        fixture.files.writeRelease.countDown()
        fixture.files.readRelease.countDown()
        job.cancelAndJoin()
        FileSystem.SYSTEM.deleteRecursively(root)
    }
}

private suspend fun awaitBookmarks(condition: () -> Boolean) {
    withTimeout(5_000) { while (!condition()) delay(1) }
}
