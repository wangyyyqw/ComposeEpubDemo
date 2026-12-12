package dev.composeepub.demo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.translate
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.position.ReaderPageHit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import java.io.File
import java.security.MessageDigest
import okio.Path.Companion.toPath
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 正式ZIP→会话→控制器→Dialog；只验已解码图片顺序和间距，不变更尺寸合同。 */
class ReaderFootnoteImageArrangementTest {
    @Test
    fun `分页文字先图后且所有图片前距为十八dp并保留十四dp段距`() = withImageArrangement { f ->
        val page = f.page()
        val original = page.sourceText to (page.firstCfi to page.endCfi)
        val popup = f.open("#s95-mixed", loaded = true)
        for (density in imageArrangementDensities) withImageArrangementDialog(popup, f.resolver, density) { nodes ->
            val paragraphs = imageArrangementParagraphs(nodes, listOf("甲文字A", "甲文字B"))
            val pictures = imageArrangementPictures(nodes)
            assertEquals(2, paragraphs.size)
            assertEquals(2, pictures.size)
            assertEquals(listOf("注释图片：s95-a.png", "注释图片：s95-b.png"), pictures.map {
                assertNotNull(it.config.getOrNull(SemanticsProperties.ContentDescription)).single()
            })
            assertEquals(14f * density.density, paragraphs[1].imageArrangementBounds.top - paragraphs[0].imageArrangementBounds.bottom, .01f)
            assertEquals(18f * density.density, pictures[0].imageArrangementBounds.top - paragraphs[1].imageArrangementBounds.bottom, .01f)
            assertEquals(18f * density.density, pictures[1].imageArrangementBounds.top - pictures[0].imageArrangementBounds.bottom, .01f)
            paragraphs.forEach { assertSame(f.resolver, imageArrangementLayout(it).layoutInput.fontFamilyResolver) }
        }
        val current = f.page()
        assertEquals(original, current.sourceText to (current.firstCfi to current.endCfi))
    }

    @Test
    fun `分页与滚动纯图片脚注解码成功后从首图开始且不显示空文字提示`() = withImageArrangement { f ->
        for (scroll in listOf(false, true)) {
            if (scroll) f.setScroll()
            val popup = f.open("#s95-images", loaded = true, scroll = scroll)
            val note = assertNotNull(popup.resolved.footnote)
            assertTrue(note.text.isBlank())
            assertNull(note.displayText)
            assertNull(note.displayContent, "正式ZIP纯图片入口不生成空段落投影")
            assertNull(popup.fonts, "无displayContent不会构造空AnnotatedString字体holder")
            assertTrue(assertNotNull(popup.images).values.all { it.bitmap != null })
            for (density in imageArrangementDensities) withImageArrangementDialog(popup, f.resolver, density) { nodes ->
                val pictures = imageArrangementPictures(nodes)
                val body = nodes.single { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }
                assertEquals(2, pictures.size)
                assertEquals(body.imageArrangementBounds.top, pictures.first().imageArrangementBounds.top, .01f)
                assertEquals(18f * density.density, pictures[1].imageArrangementBounds.top - pictures[0].imageArrangementBounds.bottom, .01f)
                assertFalse(imageArrangementText(nodes).any { it.contains("此注释没有文字内容") })
            }
            f.dismiss()
        }
    }

    @Test
    fun `图片未加载解码失败和真正空脚注均保留可见状态`() = withImageArrangementFailures { f ->
        val waiting = f.open("#note-images", loaded = false)
        withImageArrangementDialog(waiting, f.resolver, cssDensity) { nodes ->
            assertEquals(2, nodes.count { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null })
            assertFalse(imageArrangementText(nodes).any { it.contains("这条注释暂无内容") })
        }
        val failed = f.open("#note-missing", loaded = true)
        assertTrue(assertNotNull(failed.images).values.all { it.bitmap == null })
        withImageArrangementDialog(failed, f.resolver, cssDensity) { nodes ->
            assertTrue("图片加载失败" in imageArrangementText(nodes))
            assertFalse(imageArrangementText(nodes).any { it.contains("这条注释暂无内容") })
        }
        val empty = f.open("#note-empty", loaded = true)
        withImageArrangementDialog(empty, f.resolver, cssDensity) { nodes ->
            assertTrue("这条注释暂无内容" in imageArrangementText(nodes))
            assertTrue(imageArrangementPictures(nodes).isEmpty())
        }
    }
}

private val imageArrangementDensities = listOf(Density(1f, 1f), Density(1f, 2f), Density(2f, 1f), Density(2f, 2f))
private fun imageArrangementText(nodes: List<SemanticsNode>): List<String> = nodes.mapNotNull {
    it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text
}
private fun imageArrangementParagraphs(nodes: List<SemanticsNode>, expected: List<String>): List<SemanticsNode> =
    nodes.filter { it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text in expected }
private fun imageArrangementPictures(nodes: List<SemanticsNode>): List<SemanticsNode> = nodes.filter {
    it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { value -> value.startsWith("注释图片：") } == true
}
// 官方SemanticsNode推荐positionInRoot+size读取未裁剪布局；长图可滚动，本断言量完整节点几何。
private val SemanticsNode.imageArrangementBounds: Rect get() = Rect(positionInRoot, size.toSize())
private fun imageArrangementLayout(node: SemanticsNode): TextLayoutResult {
    val layouts = mutableListOf<TextLayoutResult>()
    assertNotNull(node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action).invoke(layouts)
    return layouts.single()
}

@OptIn(InternalComposeUiApi::class)
private suspend fun withImageArrangementDialog(popup: ReaderFootnotePopup, resolver: FontFamily.Resolver,
    density: Density, test: (List<SemanticsNode>) -> Unit) {
    val owners = mutableSetOf<SemanticsOwner>()
    val size = IntSize((640 * density.density).toInt(), (1200 * density.density).toInt())
    val scene = CanvasLayersComposeScene(size = size, density = density,
        coroutineContext = currentCoroutineContext(), platformContext = imageArrangementPlatform(owners, size))
    try {
        Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
            scene.setContent { MaterialTheme {
                ReaderFootnoteDialog(assertNotNull(popup.resolved.footnote), popup.images, {}, popup.fonts, resolver)
            } }
            val pending = popup.resolved.footnote?.imagePaths.orEmpty().isNotEmpty() &&
                (popup.images == null || popup.images.pendingPaths.isNotEmpty())
            withTimeout(5_000) {
                if (pending) {
                    // indeterminate动画没有静止帧；宿主仅驱动两帧后读取真实等待语义。
                    repeat(2) { scene.render(surface.canvas.asComposeCanvas(), System.nanoTime()); yield() }
                } else do { scene.render(surface.canvas.asComposeCanvas(), System.nanoTime()); yield() }
                while (!pending && scene.hasInvalidations())
            }
            test(owners.flatMap { imageArrangementNodes(it.unmergedRootSemanticsNode) })
        }
    } finally { scene.close() }
}

@OptIn(InternalComposeUiApi::class)
private fun imageArrangementPlatform(owners: MutableSet<SemanticsOwner>, size: IntSize): PlatformContext =
    object : PlatformContext by PlatformContext.Empty {
        override val windowInfo = object : WindowInfo by PlatformContext.Empty.windowInfo {
            override val containerSize: IntSize = size
        }
        override val semanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
            override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) { owners += semanticsOwner }
            override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) { owners -= semanticsOwner }
            override fun onSemanticsChange(semanticsOwner: SemanticsOwner) = Unit
            override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) = Unit
        }
    }
private fun imageArrangementNodes(node: SemanticsNode): List<SemanticsNode> =
    listOf(node) + node.children.flatMap(::imageArrangementNodes)

private class ImageArrangementFixture(val book: EpubBook, scope: CoroutineScope) {
    private val platform = desktopReaderFontPlatform()
    val resolver = platform.createResolver()
    private val owner = Job(scope.coroutineContext[Job])
    private val sessionScope = CoroutineScope(scope.coroutineContext + owner)
    val reader = ReaderSession(book, { Image.makeFromEncoded(it).toComposeImageBitmap() }, platform.bookFonts(lazyOf(resolver)),
        lazyOf(resolver), sessionScope)
    private val paged = ReaderFootnoteController(reader, PageTurn(reader, sessionScope), sessionScope)
    private val scroll = ScrollFootnoteController(reader, sessionScope)
    private val chapter = book.loadChapter(0)

    suspend fun start() {
        reader.setViewport(IntSize(900, 700), TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr))
        page()
    }
    suspend fun setScroll() { dismiss(); reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll); page() }
    suspend fun page(): ReaderPage = withTimeout(5_000) {
        while (reader.currentPage == null || reader.currentChapterPending) delay(1)
        assertNotNull(reader.currentPage)
    }
    suspend fun open(id: String, loaded: Boolean, scroll: Boolean = false): ReaderFootnotePopup {
        dismiss()
        val page = page()
        if (scroll) {
            val visible = reader.scrollPages.first { it.chapterIndex == 0 && it.pageIndex == 0 }
            val content = visible.segment.content
            val hit = hit(content, id) { reader.hitTestScrollPage(0, 0, it) }
            this.scroll.open(visible, content, hit, centerTap = false, onOpenMenu = { error("注号不应打开菜单") })
        } else {
            val hit = hit(page, id, reader::hitTestCurrentPage)
            paged.tap(hit.rect.center, IntSize(900, 700), Offset.Zero, 1f,
                fullScreenNext = false, enabled = true, openMenu = { error("注号不应打开菜单") })
        }
        withTimeout(5_000) { while (popup(scroll) == null) delay(1) }
        if (loaded) {
            if (scroll) withTimeout(5_000) { while (popup(true)?.images?.let { it.pendingPaths.isEmpty() } != true) delay(1) }
            else paged.loadPopupImages()
        }
        return assertNotNull(popup(scroll))
    }
    private fun popup(scroll: Boolean): ReaderFootnotePopup? = if (scroll) this.scroll.popup else paged.popup
    private fun hit(page: ReaderPage, id: String, hitTest: (Offset) -> ReaderPageHit?): ReaderPageHit {
        val path = chapter.links.single { it.href == id }.sourcePath
        for (line in page.lines) for (run in line.sourceRuns) {
            if (run.domPath.take(path.size) != path) continue
            for (offset in run.layoutStart until run.layoutEnd) {
                val box = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)
                if (!box.isEmpty) hitTest(box.center)?.takeIf { it.point.sourcePath.take(path.size) == path }?.let { return it }
            }
        }
        error("没有可见注号：$id")
    }
    fun dismiss() { paged.dismiss(); scroll.dismiss() }
    suspend fun close() { dismiss(); owner.cancelAndJoin(); reader.closeFontResources() }
}

private fun withImageArrangement(test: suspend (ImageArrangementFixture) -> Unit) {
    val path = checkNotNull(System.getenv("COMPOSE_EPUB_FOOTNOTE_IMAGE_INPUT")) {
        "需要阶段95已锁原始派生ZIP，不允许缺省跳过"
    }
    val file = File(path)
    val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    assertEquals("079c9684f41ee8fb0e40c1e1e7654aea5414c1d3d5962d6ee550b9d2fee60389", digest)
    val book = EpubBook.open(file.absolutePath.toPath())
    try { withImageArrangementBook(book, test) } finally { book.close() }
}
private fun withImageArrangementFailures(test: suspend (ImageArrangementFixture) -> Unit) =
    withEpubBook(imageArrangementEntries()) { book -> withImageArrangementBook(book, test) }
private fun withImageArrangementBook(book: EpubBook, test: suspend (ImageArrangementFixture) -> Unit) = runBlocking {
    val fixture = ImageArrangementFixture(book, this)
    try { fixture.start(); test(fixture) } finally { fixture.close() }
}

private fun imageArrangementEntries(): Map<String, ByteArray> {
    val references = listOf("images" to "[2]", "missing" to "[3]", "empty" to "[4]").joinToString(" ") { (id, label) ->
        "<a id='$id' epub:type='noteref' href='#note-$id'>$label</a>"
    }
    val notes = "<aside id='note-images' epub:type='footnote'><img src='a.png'/><img src='b.png'/></aside>" +
        "<aside id='note-missing' epub:type='footnote'><img src='missing.png'/></aside>" +
        "<aside id='note-empty' epub:type='footnote'><p>[4]</p></aside>"
    val opf = "<package><metadata><title>脚注图片排列</title></metadata><manifest>" +
        "<item id='c' href='chapter.xhtml' media-type='application/xhtml+xml'/>" +
        "<item id='a' href='a.png' media-type='image/png'/><item id='b' href='b.png' media-type='image/png'/>" +
        "</manifest><spine><itemref idref='c'/></spine></package>"
    return mapOf("mimetype" to "application/epub+zip".encodeToByteArray(),
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray(),
        "OPS/book.opf" to opf.encodeToByteArray(),
        "OPS/chapter.xhtml" to ("<html xmlns:epub='http://www.idpf.org/2007/ops'><head><style>" +
            "p{margin:0;padding:0}aside{display:none;font-size:20px;line-height:24px}" +
            "</style></head><body><p>$references</p>$notes</body></html>").encodeToByteArray(),
        // 横图使四尺度所有相邻节点均在正式弹窗可见区内；本测试不验520/280尺寸差。
        "OPS/a.png" to displayBoxPng(8, 1), "OPS/b.png" to displayBoxPng(8, 1))
}
