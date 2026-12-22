package dev.composeepub.demo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.translate
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.PlatformContext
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
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.position.ReaderPageHit
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okio.Path.Companion.toPath
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 正式ZIP、会话、控制器和弹窗共同核对作者指定尺寸的注内图片位置。 */
class ReaderFootnoteInlineImageTest {
    @Test
    fun `作者指定高度和垂直居中的注号在原文字前按em尺寸绘制`() = withInlineFootnoteFixture { f ->
        val page = f.page()
        val original = page.firstCfi to page.endCfi
        val popup = f.open("#note-inline")
        val note = assertNotNull(popup.resolved.footnote)
        assertEquals("胥：古代的小官。", note.displayText)
        assertEquals("胥：古代的小官。", assertNotNull(note.displayContent).paragraphs.single().runs.joinToString("") { it.text })
        assertEquals("\uFFFC胥：古代的小官。", assertNotNull(popup.fonts).text.text)
        for (density in listOf(Density(1f, 1f), Density(2f, 1f), Density(1f, 2f), Density(2f, 2f))) {
            withInlineDialog(popup, f.resolver, density) { nodes ->
                val (textNode, layout) = nodes.mapNotNull { node ->
                    val layouts = mutableListOf<TextLayoutResult>()
                    node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                    layouts.singleOrNull()?.takeIf { it.layoutInput.placeholders.isNotEmpty() }?.let { node to it }
                }.single()
                assertEquals("\uFFFC胥：古代的小官。", layout.layoutInput.text.text)
                val placeholder = layout.layoutInput.placeholders.single().item
                assertEquals(20f, placeholder.width.value, .01f)
                assertEquals(20f, placeholder.height.value, .01f)
                val scale = density.density * density.fontScale
                val imageBox = layout.getBoundingBox(0)
                val textBox = layout.getBoundingBox(1)
                assertEquals(20f * scale, imageBox.width, .5f)
                assertEquals(20f * scale, imageBox.height, .5f)
                assertTrue(imageBox.right <= textBox.left + .5f, "注号必须位于注释文字之前")
                assertEquals(imageBox.center.y, textBox.center.y, 3f * scale, "vertical-align:middle 应使注号与文字垂直居中")
                val picture = nodes.single {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { value -> value == "注释图片：icon.png" } == true
                }
                assertEquals(20f * scale, picture.size.width.toFloat(), .5f)
                assertEquals(20f * scale, picture.size.height.toFloat(), .5f)
                assertEquals(0f, picture.boundsInRoot.left - textNode.boundsInRoot.left, 1f * scale)
                assertTrue(picture.boundsInRoot.top >= textNode.boundsInRoot.top - 1f)
                assertTrue(picture.boundsInRoot.bottom <= textNode.boundsInRoot.bottom + 1f)
            }
        }
        assertEquals(original, f.page().let { it.firstCfi to it.endCfi })
    }

    @Test
    fun `没有作者尺寸的纯图片注释仍按正文全宽显示`() = withInlineFootnoteFixture { f ->
        val popup = f.open("#note-legacy")
        val note = assertNotNull(popup.resolved.footnote)
        assertNull(note.displayText)
        assertNull(note.displayContent)
        assertNull(popup.fonts)
        assertTrue(assertNotNull(popup.images).values.all { it.bitmap != null })
        withInlineDialog(popup, f.resolver, Density(1f, 1f)) { nodes ->
            val body = nodes.single { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }
            val picture = nodes.single {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { value -> value == "注释图片：wide.png" } == true
            }
            assertEquals(body.size.width, picture.size.width)
            assertEquals((body.size.width / 8f).roundToInt(), picture.size.height)
        }
    }
}

@OptIn(InternalComposeUiApi::class)
private suspend fun withInlineDialog(
    popup: ReaderFootnotePopup, resolver: FontFamily.Resolver, density: Density,
    test: (List<SemanticsNode>) -> Unit,
) {
    val owners = mutableSetOf<SemanticsOwner>()
    val size = IntSize((640 * density.density).toInt(), (1200 * density.density).toInt())
    val platform = object : PlatformContext by PlatformContext.Empty {
        override val semanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
            override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) { owners += semanticsOwner }
            override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) { owners -= semanticsOwner }
            override fun onSemanticsChange(semanticsOwner: SemanticsOwner) = Unit
            override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) = Unit
        }
    }
    val scene = CanvasLayersComposeScene(size = size, density = density,
        coroutineContext = currentCoroutineContext(), platformContext = platform)
    try {
        Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
            scene.setContent { MaterialTheme {
                ReaderFootnoteDialog(assertNotNull(popup.resolved.footnote), popup.images, {}, popup.fonts, resolver)
            } }
            withTimeout(5_000) {
                do { scene.render(surface.canvas.asComposeCanvas(), System.nanoTime()); yield() }
                while (scene.hasInvalidations())
            }
            test(owners.flatMap { inlineNodes(it.unmergedRootSemanticsNode) })
        }
    } finally { scene.close() }
}

private fun inlineNodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::inlineNodes)

private class InlineFootnoteFixture(val book: EpubBook, scope: CoroutineScope) {
    private val platform = desktopReaderFontPlatform()
    val resolver = platform.createResolver()
    private val owner = Job(scope.coroutineContext[Job])
    private val sessionScope = CoroutineScope(scope.coroutineContext + owner)
    val reader = ReaderSession(book, { Image.makeFromEncoded(it).toComposeImageBitmap() }, platform.bookFonts(lazyOf(resolver)),
        lazyOf(resolver), sessionScope)
    private val paged = ReaderFootnoteController(reader, PageTurn(reader, sessionScope), sessionScope)
    private val chapter = book.loadChapter(0)

    suspend fun start() {
        reader.setViewport(IntSize(900, 700), TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr))
        page()
    }

    suspend fun page(): ReaderPage = withTimeout(5_000) {
        while (reader.currentPage == null || reader.currentChapterPending) delay(1)
        assertNotNull(reader.currentPage)
    }

    suspend fun open(id: String): ReaderFootnotePopup {
        paged.dismiss()
        val page = page()
        val hit = hit(page, id, reader::hitTestCurrentPage)
        paged.tap(hit.rect.center, IntSize(900, 700), Offset.Zero, 1f,
            fullScreenNext = false, enabled = true, openMenu = { error("注号不应打开菜单") })
        withTimeout(5_000) { while (paged.popup == null) delay(1) }
        paged.loadPopupImages()
        withTimeout(5_000) { while (paged.popup?.images?.pendingPaths?.isNotEmpty() != false) delay(1) }
        return assertNotNull(paged.popup)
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
        error("没有可见注号：$id")
    }

    suspend fun close() {
        paged.dismiss()
        owner.cancelAndJoin()
        reader.closeFontResources()
    }
}

private fun withInlineFootnoteFixture(test: suspend (InlineFootnoteFixture) -> Unit) {
    withEpubBook(inlineFootnoteEntries()) { book ->
        runBlocking {
            val fixture = InlineFootnoteFixture(book, this)
            try { fixture.start(); test(fixture) } finally { fixture.close() }
        }
    }
}

private fun inlineFootnoteEntries(): Map<String, ByteArray> {
    val opf = "<package><metadata><title>行内注图</title></metadata><manifest>" +
        "<item id='c' href='chapter.xhtml' media-type='application/xhtml+xml'/>" +
        "<item id='icon' href='icon.png' media-type='image/png'/>" +
        "<item id='wide' href='wide.png' media-type='image/png'/>" +
        "</manifest><spine><itemref idref='c'/></spine></package>"
    val chapter = "<html xmlns:epub='http://www.idpf.org/2007/ops'><head><style>" +
        "p{margin:0;padding:0}" +
        "aside{display:none}" +
        "p.duokan-footnote-item{font-size:20px;line-height:1.5;text-align:justify;text-indent:2em;font-family:'仿宋';}" +
        "img.cn_rarefont{height:1em;vertical-align:middle;}" +
        "</style></head><body>" +
        "<p><a id='ref-inline' epub:type='noteref' href='#note-inline'>[1]</a> " +
        "<a id='ref-legacy' epub:type='noteref' href='#note-legacy'>[2]</a></p>" +
        "<aside id='note-inline' epub:type='footnote'><p class='duokan-footnote-item'>" +
        "<a href='#ref-inline'><img class='cn_rarefont' alt='note1' src='icon.png'/></a> 胥：古代的小官。</p></aside>" +
        "<aside id='note-legacy' epub:type='footnote'><img src='wide.png'/></aside>" +
        "</body></html>"
    return mapOf(
        "mimetype" to "application/epub+zip".encodeToByteArray(),
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray(),
        "OPS/book.opf" to opf.encodeToByteArray(),
        "OPS/chapter.xhtml" to chapter.encodeToByteArray(),
        "OPS/icon.png" to displayBoxPng(96, 96),
        "OPS/wide.png" to displayBoxPng(8, 1),
    )
}
