package dev.composeepub.demo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.translate
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.position.ReaderPageHit
import dev.composeepub.engine.EpubLinkResult
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okio.Path.Companion.toPath
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 独立正式ZIP→会话资源→分页/连续控制器→Dialog；闸门只注入既有decoder。 */
class ReaderFootnoteImageStateTest {
    @Test
    fun 公共接口替换脚注后归还图片且旧解码不覆盖新内容() {
        for (continuous in listOf(false, true)) withStateFixture(setOf(9), continuous) { f ->
            val original = f.identity()
            f.openPublic("#state-partial")
            f.awaitBlocked(1)
            withTimeout(5_000) {
                while (f.links.footnote.value?.images?.count { !it.loading } != 2) delay(1)
            }
            val images = assertNotNull(f.links.footnote.value).images
            assertTrue(images.first().loading)
            assertNotNull(images[1].bitmap)
            assertNull(images.last().bitmap)
            f.openPublic("#state-empty")
            val replacement = assertNotNull(f.links.footnote.value)
            withTimeout(5_000) {
                while ((f.resources.imageUsage.owners[ReaderImageOwnerKind.Preparing] ?: 0) != 0) delay(1)
            }
            assertEquals(1, f.resources.imageUsage.tasks)
            f.release()
            f.awaitTasks()
            assertSame(replacement, f.links.footnote.value)
            assertEquals(0, f.resources.imageUsage.bitmapCount)
            f.links.dismissFootnote()
            assertEquals(original, f.identity())
        }
    }

    @Test
    fun `慢首图不阻塞后图和失败项且所有快照保持URL原序`() {
        for (continuous in listOf(false, true)) withStateFixture(setOf(9), continuous) { f ->
            val original = f.identity()
            f.open("#state-partial")
            f.awaitPartial()
            val partial = assertNotNull(f.popup?.images)
            assertEquals(listOf("OPS/slow-a.png"), partial.pendingPaths)
            assertEquals(listOf("OPS/fast.png", "OPS/bad.png"), partial.values.map { it.path })
            assertNotNull(partial.values[0].bitmap); assertNull(partial.values[1].bitmap)
            withStateDialog(f) { dialog ->
                dialog.assertSlots(listOf("pending", "fast.png", "failed"))
                dialog.capture("${f.mode}-partial")
                f.release(); f.awaitComplete(); dialog.render()
                dialog.assertSlots(listOf("slow-a.png", "fast.png", "failed"))
                dialog.capture("${f.mode}-complete")
                assertEquals(listOf("OPS/slow-a.png", "OPS/fast.png", "OPS/bad.png"),
                    assertNotNull(f.popup?.images).values.map { it.path })
                assertEquals(listOf("OPS/slow-a.png"), partial.pendingPaths, "旧快照不可原地改写")
            }
            assertEquals(listOf("OPS/slow-a.png", "OPS/fast.png", "OPS/bad.png"), f.batch().map { it.path })
            assertEquals(original, f.identity())
        }
    }

    @Test
    fun `每URL各自pending或失败且只有真正无图无文字才显示空内容`() {
        for (continuous in listOf(false, true)) withStateFixture(setOf(9, 11), continuous) { f ->
            f.open("#state-pending"); f.awaitBlocked(2)
            assertNull(f.popup?.images, "首项完成前不制造初始图片holder")
            withStateDialog(f) { dialog ->
                dialog.assertSlots(listOf("pending", "pending")); dialog.capture("${f.mode}-pending")
            }
            f.release(); f.awaitComplete()
            f.open("#state-failed"); f.awaitComplete()
            withStateDialog(f) { dialog ->
                dialog.assertSlots(listOf("failed", "failed")); dialog.capture("${f.mode}-failed")
            }
            f.open("#state-empty"); f.awaitComplete()
            val note = assertNotNull(f.popup?.resolved?.footnote)
            assertTrue(note.imagePaths.isEmpty()); assertTrue(note.text.isBlank()); assertNull(note.displayContent)
            withStateDialog(f) { dialog ->
                dialog.assertSlots(emptyList(), empty = true); dialog.capture("${f.mode}-empty")
            }
        }
    }

    @Test
    fun `部分结果真实呈现后取消归还快照且迟到解码不复活替换弹层`() {
        for (continuous in listOf(false, true)) withStateFixture(setOf(9), continuous) { f ->
            val original = f.identity()
            f.open("#state-partial"); f.awaitPartial()
            withStateDialog(f) { dialog ->
                dialog.assertSlots(listOf("pending", "fast.png", "failed"))
                assertTrue((f.resources.imageUsage.owners[ReaderImageOwnerKind.Presenting] ?: 0) > 0)
                f.dismiss(); dialog.render()
                // scroll 的取消与 Flow(IO) 清理异步完成；等待公开租约归还，decoder 闸门仍关闭。
                withTimeout(5_000) {
                    while ((f.resources.imageUsage.owners[ReaderImageOwnerKind.Preparing] ?: 0) != 0 ||
                        (f.resources.imageUsage.owners[ReaderImageOwnerKind.Presenting] ?: 0) != 0) delay(1)
                }
                assertEquals(0, f.resources.imageUsage.owners[ReaderImageOwnerKind.Presenting] ?: 0)
                assertEquals(0, f.resources.imageUsage.owners[ReaderImageOwnerKind.Preparing] ?: 0)
                assertEquals(1, f.resources.imageUsage.tasks, "同步decoder尚未返回，任务预算不能提前归零")
                assertTrue(f.resources.encodedImageBytes > 0)
                f.open("#state-empty"); f.awaitComplete(); dialog.render()
                val replacement = assertNotNull(f.popup)
                f.release(); f.awaitTasks(); dialog.render()
                assertSame(replacement, f.popup, "旧请求迟到结果不得替换新请求")
                dialog.assertSlots(emptyList(), empty = true)
                f.dismiss(); dialog.render()
            }
            assertEquals(0, f.resources.imageUsage.bitmapCount)
            assertEquals(0L, f.resources.encodedImageBytes)
            assertEquals(0, f.resources.imageUsage.owners[ReaderImageOwnerKind.Preparing] ?: 0)
            assertEquals(0, f.resources.imageUsage.owners[ReaderImageOwnerKind.Presenting] ?: 0)
            assertEquals(original, f.identity())
        }
    }
}

private class StateImageGate(private val blockedWidths: Set<Int>) {
    private val release = CountDownLatch(1)
    val entered = ConcurrentHashMap.newKeySet<Int>()
    fun decode(bytes: ByteArray): ImageBitmap? {
        val width = if (bytes.size >= 24 && bytes[0] == 0x89.toByte()) ByteBuffer.wrap(bytes, 16, 4).int else 0
        if (width in blockedWidths) {
            entered.add(width)
            check(release.await(5, TimeUnit.SECONDS)) { "测试图片decoder闸门未释放" }
        }
        return decodeDisplayBoxOriginal(bytes)
    }
    fun release() { release.countDown() }
}

private class StateFixture(val book: EpubBook, private val scope: CoroutineScope,
    private val gate: StateImageGate, private val continuous: Boolean) {
    private val platform = desktopReaderFontPlatform()
    val resolver = platform.createResolver()
    private val directory = displayBoxCacheDirectory()
    val resources = ReaderImageResources(directory, gate::decode)
    private val owner = Job(scope.coroutineContext[Job])
    private val sessionScope = CoroutineScope(scope.coroutineContext + owner)
    private val reader = ReaderSession(book, gate::decode, platform.bookFonts(lazyOf(resolver)),
        lazyOf(resolver), sessionScope, imageResources = resources)
    private val paged = ReaderFootnoteController(reader, PageTurn(reader, sessionScope), sessionScope)
    private val scroll = ScrollFootnoteController(reader, sessionScope)
    private val chapter = book.loadChapter(0)
    private var loading: Job? = null
    val mode: String get() = if (continuous) "scroll" else "paged"
    val popup: ReaderFootnotePopup? get() = if (continuous) scroll.popup else paged.popup

    suspend fun start() {
        reader.setViewport(IntSize(900, 700), TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr))
        page()
        if (continuous) { reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll); page() }
    }
    private suspend fun page(): ReaderPage = withTimeout(5_000) {
        while (reader.currentPage == null || reader.currentChapterPending) delay(1)
        assertNotNull(reader.currentPage)
    }
    suspend fun identity() = page().let { it.sourceText to (it.firstCfi to it.endCfi) }
    val links get() = reader.links

    suspend fun openPublic(id: String) {
        val result = if (continuous) {
            val visible = reader.scrollPages.first { it.chapterIndex == 0 && it.pageIndex == 0 }
            val hit = hit(visible.segment.content, id) { reader.hitTestScrollPage(0, 0, it) }
            links.openAt(hit.rect.center, visible)
        } else {
            links.openAt(hit(page(), id, reader::hitTestCurrentPage).rect.center)
        }
        assertEquals(EpubLinkResult.Footnote, result)
    }

    suspend fun open(id: String) {
        dismiss()
        val page = page()
        if (continuous) {
            val visible = reader.scrollPages.first { it.chapterIndex == 0 && it.pageIndex == 0 }
            val content = visible.segment.content
            val hit = hit(content, id) { reader.hitTestScrollPage(0, 0, it) }
            scroll.open(visible, content, hit, false) { error("注号不得打开菜单") }
        } else {
            val hit = hit(page, id, reader::hitTestCurrentPage)
            paged.tap(hit.rect.center, IntSize(900, 700), Offset.Zero, 1f,
                fullScreenNext = false, enabled = true, openMenu = { error("注号不得打开菜单") })
        }
        withTimeout(5_000) { while (popup == null) delay(1) }
        if (!continuous) loading = scope.launch { paged.loadPopupImages() }
    }
    suspend fun awaitPartial() = withTimeout(5_000) {
        while (popup?.images?.values?.size != 2 || gate.entered.isEmpty()) delay(1)
    }
    suspend fun awaitComplete() = withTimeout(5_000) {
        while (popup?.images?.pendingPaths?.isEmpty() != true) delay(1)
    }
    suspend fun awaitBlocked(count: Int) = withTimeout(5_000) { while (gate.entered.size < count) delay(1) }
    suspend fun awaitTasks() = withTimeout(5_000) { while (resources.imageUsage.tasks != 0) delay(1) }
    fun release() { gate.release() }
    suspend fun batch(): List<ReaderFootnoteImage> {
        val request = assertNotNull(popup)
        val lease = reader.footnoteImageLease()
        return try { reader.loadFootnoteImages(assertNotNull(request.resolved.footnote), request.page,
            request.chapterIndex, request.navigationVersion, lease) } finally { lease?.close() }
    }
    private fun hit(page: ReaderPage, id: String, hitTest: (Offset) -> ReaderPageHit?): ReaderPageHit {
        val path = chapter.links.single { it.href == id }.sourcePath
        for (line in page.lines) for (run in line.sourceRuns) {
            if (run.domPath.take(path.size) != path) continue
            for (offset in run.layoutStart until run.layoutEnd) {
                val box = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)
                if (!box.isEmpty) hitTest(box.center)?.takeIf { it.point.sourcePath.take(path.size) == path }?.let { return it }
            }
        }
        error("找不到正式可见注号：$id")
    }
    suspend fun dismiss() { paged.dismiss(); scroll.dismiss(); loading?.cancelAndJoin(); loading = null }
    suspend fun close() = withContext(NonCancellable) {
        release(); dismiss(); owner.cancelAndJoin(); resources.close(); resources.awaitClosed(); reader.closeFontResources()
        assertEquals(0, resources.imageUsage.tasks); assertEquals(0, resources.imageUsage.bitmapCount)
        assertEquals(0L, resources.encodedImageBytes); assertTrue(resources.imageUsage.owners.isEmpty())
        removeDisplayBoxCache(directory)
    }
}

@OptIn(InternalComposeUiApi::class)
private class StateDialog(private val fixture: StateFixture, context: CoroutineContext) {
    private val owners = mutableSetOf<SemanticsOwner>()
    private val size = IntSize(640, 420)
    private val scene = CanvasLayersComposeScene(size = size, coroutineContext = context,
        platformContext = statePlatform(owners, size))
    private val surface = Surface.makeRasterN32Premul(size.width, size.height)
    private var time = System.nanoTime()
    private val nodes get() = owners.flatMap { stateNodes(it.unmergedRootSemanticsNode) }
    init { scene.setContent { MaterialTheme {
        fixture.popup?.let { popup -> ReaderFootnoteDialog(assertNotNull(popup.resolved.footnote), popup.images,
            {}, popup.fonts, fixture.resolver) }
    } } }
    suspend fun render() {
        // 逐项pending含无限spinner；驱动三帧观察公开语义，不等待不存在的静止帧。
        repeat(3) { time += 16_666_667; surface.canvas.clear(0); scene.render(surface.canvas.asComposeCanvas(), time); yield() }
    }
    fun assertSlots(expected: List<String>, empty: Boolean = false) {
        val slots = nodes.mapNotNull { node ->
            when {
                node.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null -> node to "pending"
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull()?.startsWith("注释图片：") == true ->
                    node to assertNotNull(node.config.getOrNull(SemanticsProperties.ContentDescription)).single().substringAfter('：')
                node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "图片加载失败" -> node to "failed"
                else -> null
            }
        }
        assertEquals(expected, slots.map { it.second })
        assertTrue(slots.zipWithNext().all { (a, b) -> a.first.positionInWindow.y + a.first.size.height <= b.first.positionInWindow.y },
            "完成先后不能改变URL对应节点的实际上下顺序")
        val text = nodes.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
        assertEquals(empty, "这条注释暂无内容" in text)
        assertFalse(text.any { it.isBlank() || it.contains("此注释没有文字内容") || it.contains("正在载入注释图片") })
    }
    fun capture(name: String) {
        val directory = System.getenv("COMPOSE_EPUB_FOOTNOTE_IMAGE_STATE_OUTPUT") ?: return
        val file = File(directory, "$name.png"); file.parentFile.mkdirs()
        surface.makeImageSnapshot().use { image ->
            assertNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { file.writeBytes(it.bytes) }
        }
    }
    fun close() { scene.close(); surface.close() }
}

private fun stateNodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::stateNodes)

@OptIn(InternalComposeUiApi::class)
private fun statePlatform(owners: MutableSet<SemanticsOwner>, size: IntSize): PlatformContext =
    object : PlatformContext by PlatformContext.Empty {
        override val windowInfo = object : WindowInfo by PlatformContext.Empty.windowInfo { override val containerSize = size }
        override val semanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
            override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) { owners += semanticsOwner }
            override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) { owners -= semanticsOwner }
            override fun onSemanticsChange(semanticsOwner: SemanticsOwner) = Unit
            override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) = Unit
        }
    }

@OptIn(InternalComposeUiApi::class)
private suspend fun withStateDialog(fixture: StateFixture, test: suspend (StateDialog) -> Unit) {
    val dialog = StateDialog(fixture, currentCoroutineContext())
    try { dialog.render(); test(dialog) } finally { dialog.close() }
}

private fun withStateFixture(blockedWidths: Set<Int>, continuous: Boolean, test: suspend (StateFixture) -> Unit) = runBlocking {
    val file = File(checkNotNull(System.getenv("COMPOSE_EPUB_FOOTNOTE_IMAGE_STATE_INPUT")) { "需要已锁正式图片状态ZIP，不能缺省跳过" })
    val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    assertEquals("301783ffd0ac6e30268a1a0ccbe3f9b0986c475b1b55e972a83c6637d77d8717", digest)
    val book = EpubBook.open(file.absolutePath.toPath())
    val fixture = StateFixture(book, this, StateImageGate(blockedWidths), continuous)
    try { fixture.start(); test(fixture) } finally { fixture.close(); book.close() }
}
