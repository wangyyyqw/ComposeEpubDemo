package dev.composeepub.demo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.translate
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.position.ReaderPageHit
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.coroutines.CoroutineContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okio.Path.Companion.toPath
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

/** 正式ZIP→同会话资源准备器→两种控制器→正式Dialog；极长图裁高只验有限退化。 */
class ReaderFootnoteImageRatioTest {
    @Test
    fun `原两像素方图在两控制器四尺度按正文宽放大且首末像素可见`() = withRatioFixture(original = true) { f ->
        for (scroll in listOf(false, true)) {
            f.mode(scroll)
            val original = f.identity()
            val popup = f.open("#s95-images", scroll)
            assertTrue(assertNotNull(popup.images).values.all { it.bitmap?.let { b -> b.width == 2 && b.height == 2 } == true })
            for (density in ratioDensities) withRatioDialog(popup, f.resolver, density, "$scroll") {
                assertGeometry(popup, limited = false)
                assertSourceEdges(popup)
                assertEndReachable()
            }
            assertEquals(original, f.identity(), "弹层内滚动不得改变正文和CFI")
        }
    }

    @Test
    fun `横图和竖图由实际正文宽及解码比例定高并能滚到末图`() = withRatioFixture { f ->
        for (scroll in listOf(false, true)) {
            f.mode(scroll)
            for (id in listOf("wide", "portrait")) {
                val original = f.identity()
                val popup = f.open("#ratio-$id", scroll)
                for (density in ratioDensities) withRatioDialog(popup, f.resolver, density, "$scroll") {
                    assertGeometry(popup, limited = false)
                    assertSourceEdges(popup)
                    assertEndReachable()
                }
                assertEquals(original, f.identity())
            }
        }
    }

    @Test
    fun `百倍长图保持比例而千倍长图有限降级且真实滚动仍达首末像素和末图`() = withRatioFixture { f ->
        for (scroll in listOf(false, true)) {
            f.mode(scroll)
            for (id in listOf("tall", "long")) {
                val original = f.identity()
                val popup = f.open("#ratio-$id", scroll)
                for (density in listOf(Density(1f), Density(2f))) withRatioDialog(popup, f.resolver, density, "$scroll") {
                    assertGeometry(popup, limited = id == "long")
                    assertSourceEdges(popup)
                    assertEndReachable()
                }
                assertEquals(original, f.identity())
            }
        }
    }
}

private val ratioDensities = listOf(Density(1f, 1f), Density(1f, 2f), Density(2f, 1f), Density(2f, 2f))
private val SemanticsNode.ratioBounds: Rect get() = Rect(positionInWindow, size.toSize())
private fun ratioNodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::ratioNodes)

@OptIn(InternalComposeUiApi::class)
private class RatioDialog(popup: ReaderFootnotePopup, resolver: FontFamily.Resolver, val density: Density,
    context: CoroutineContext, tag: String) {
    private val owners = mutableSetOf<SemanticsOwner>()
    private val size = IntSize((640 * density.density).roundToInt(), (420 * density.density).roundToInt())
    private val scene = CanvasLayersComposeScene(size = size, density = density,
        coroutineContext = context, platformContext = ratioPlatform(owners, size))
    private val surface = Surface.makeRasterN32Premul(size.width, size.height)
    private var frameTime = System.nanoTime()
    private val label = "$tag-${popup.resolved.footnote?.imagePaths?.firstOrNull()?.substringAfterLast('/')}" +
        "-${popup.requestId}-${density.density}-${density.fontScale}"
    private val nodes get() = owners.flatMap { ratioNodes(it.unmergedRootSemanticsNode) }
    private val body get() = nodes.single { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }
    private val pictures get() = nodes.filter {
        it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { s -> s.startsWith("注释图片：") } == true
    }

    init {
        scene.setContent { MaterialTheme {
            ReaderFootnoteDialog(assertNotNull(popup.resolved.footnote), popup.images, {}, popup.fonts, resolver)
        } }
    }

    suspend fun render() = withTimeout(5_000) {
        do {
            frameTime += 16_666_667
            scene.render(surface.canvas.asComposeCanvas(), frameTime)
            yield()
        } while (scene.hasInvalidations())
    }

    fun assertGeometry(popup: ReaderFootnotePopup, limited: Boolean) {
        val images = assertNotNull(popup.images).values
        assertEquals(images.size, pictures.size)
        images.zip(pictures).forEachIndexed { index, (image, node) ->
            val bitmap = assertNotNull(image.bitmap)
            val width = body.size.width
            val expected = (width.toDouble() * bitmap.height / bitmap.width).roundToInt()
            assertEquals(width, node.size.width, "图片槽宽必须来自正文真实宽度")
            if (limited && index == 0) {
                // 公开API的可表示范围是退化参考；另以真实像素和滚动验证实际消费者。
                val safe = Constraints.fitPrioritizingWidth(width, width, expected, expected).maxHeight
                assertTrue(safe in 1 until expected, "极长图应触及约束打包上界")
                assertEquals(safe, node.size.height)
            } else assertEquals(expected, node.size.height, "正常图片不得被旧280dp限高截断")
        }
        assertEquals(18f * density.density, pictures[1].ratioBounds.top - pictures[0].ratioBounds.bottom, .01f)
    }

    suspend fun assertSourceEdges(popup: ReaderFootnotePopup) {
        assertNotNull(popup.images).values.forEachIndexed { index, image ->
            val bitmap = assertNotNull(image.bitmap)
            val pixels = bitmap.toPixelMap()
            for (bottom in listOf(false, true)) {
                val before = fitBounds(pictures[index].ratioBounds, bitmap)
                val viewport = body.boundsInWindow
                val delta = if (bottom) before.bottom - viewport.bottom + 3 else before.top - viewport.top - 3
                scrollBy(delta)
                val draw = fitBounds(pictures[index].ratioBounds, bitmap)
                val x = floor(draw.center.x).toInt()
                val y = if (bottom) floor(draw.bottom).toInt() - 1 else ceil(draw.top).toInt()
                assertTrue(body.boundsInWindow.contains(Offset(x + .5f, y + .5f)), "源首末像素必须实际滚入可见区")
                val expected = pixels[bitmap.width / 2, if (bottom) bitmap.height - 1 else 0].toArgb()
                assertEquals(expected, pixel(x, y, "$index-$bottom"), "应绘出源首末像素，不只是布局槽")
            }
        }
    }

    suspend fun assertEndReachable() {
        val range = assertNotNull(body.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange))
        assertTrue(range.maxValue() > 0, "短视窗应产生真实滚动范围")
        scrollBy(range.maxValue() - range.value())
        val end = assertNotNull(body.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange))
        assertEquals(end.maxValue(), end.value(), .01f, "必须调用正式ScrollByOffset到达末端")
        assertTrue(pictures.last().boundsInWindow.height > 0)
        assertEquals(body.boundsInWindow.bottom, pictures.last().ratioBounds.bottom, .01f)
    }

    private suspend fun scrollBy(delta: Float) = coroutineScope {
        val action = assertNotNull(body.config.getOrNull(SemanticsActions.ScrollByOffset))
        val result = async {
            scene.withMonotonicFrameClock { action(Offset(0f, delta)) }
        }
        withTimeout(5_000) { while (!result.isCompleted) { render(); yield() } }
        result.await()
        render()
    }

    private fun pixel(x: Int, y: Int, suffix: String): Int {
        surface.makeImageSnapshot().use { image ->
            assertNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { data ->
                System.getenv("COMPOSE_EPUB_FOOTNOTE_IMAGE_RATIO_OUTPUT")?.let { directory ->
                    val file = File(directory, "$label-$suffix.png")
                    file.parentFile.mkdirs()
                    file.writeBytes(data.bytes)
                }
                return ImageIO.read(ByteArrayInputStream(data.bytes)).getRGB(x, y)
            }
        }
    }

    fun close() { scene.close(); surface.close() }
}

private fun fitBounds(slot: Rect, bitmap: ImageBitmap): Rect {
    val scale = min(slot.width / bitmap.width, slot.height / bitmap.height)
    val size = Size(bitmap.width * scale, bitmap.height * scale)
    return Rect(Offset(slot.left + (slot.width - size.width) / 2, slot.top + (slot.height - size.height) / 2), size)
}

@OptIn(InternalComposeUiApi::class)
private suspend fun withRatioDialog(popup: ReaderFootnotePopup, resolver: FontFamily.Resolver,
    density: Density, tag: String, test: suspend RatioDialog.() -> Unit) {
    val dialog = RatioDialog(popup, resolver, density, currentCoroutineContext(), tag)
    try { dialog.render(); dialog.test() } finally { dialog.close() }
}

@OptIn(InternalComposeUiApi::class)
private fun ratioPlatform(owners: MutableSet<SemanticsOwner>, size: IntSize): PlatformContext =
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

private class RatioFixture(private val book: EpubBook, scope: CoroutineScope) {
    private val platform = desktopReaderFontPlatform()
    val resolver = platform.createResolver()
    private val directory = displayBoxCacheDirectory()
    private val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal)
    private val owner = Job(scope.coroutineContext[Job])
    private val sessionScope = CoroutineScope(scope.coroutineContext + owner)
    private val reader = ReaderSession(book, ::decodeDisplayBoxOriginal, platform.bookFonts(lazyOf(resolver)),
        lazyOf(resolver), sessionScope, imageResources = resources)
    private val paged = ReaderFootnoteController(reader, PageTurn(reader, sessionScope), sessionScope)
    private val scroll = ScrollFootnoteController(reader, sessionScope)
    private val chapter = book.loadChapter(0)

    suspend fun start() { reader.setViewport(IntSize(900, 700), TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)); page() }
    suspend fun mode(scroll: Boolean) {
        dismiss()
        reader.setReadingLayoutMode(if (scroll) ReadingLayoutMode.ContinuousScroll else ReadingLayoutMode.Paged)
        page()
    }
    private suspend fun page(): ReaderPage = withTimeout(5_000) {
        while (reader.currentPage == null || reader.currentChapterPending) delay(1)
        assertNotNull(reader.currentPage)
    }
    suspend fun identity(): Pair<String, Pair<String?, String?>> = page().let { it.sourceText to (it.firstCfi to it.endCfi) }

    suspend fun open(id: String, continuous: Boolean): ReaderFootnotePopup {
        dismiss()
        val page = page()
        if (continuous) {
            val visible = reader.scrollPages.first { it.chapterIndex == 0 && it.pageIndex == 0 }
            val hit = hit(visible.segment.content, id) { reader.hitTestScrollPage(0, 0, it) }
            scroll.open(visible, visible.segment.content, hit, false, { error("注号不能打开菜单") })
        } else {
            val hit = hit(page, id, reader::hitTestCurrentPage)
            paged.tap(hit.rect.center, IntSize(900, 700), Offset.Zero, 1f,
                fullScreenNext = false, enabled = true, openMenu = { error("注号不能打开菜单") })
        }
        withTimeout(5_000) { while (popup(continuous) == null) delay(1) }
        if (continuous) withTimeout(5_000) { while (popup(true)?.images?.let { it.pendingPaths.isEmpty() } != true) delay(1) }
        else paged.loadPopupImages()
        return assertNotNull(popup(continuous)).also { assertTrue(assertNotNull(it.images).values.all { image -> image.bitmap != null }) }
    }

    private fun popup(continuous: Boolean) = if (continuous) scroll.popup else paged.popup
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
    private fun dismiss() { paged.dismiss(); scroll.dismiss() }
    suspend fun close() {
        dismiss(); owner.cancelAndJoin(); resources.close(); resources.awaitClosed(); reader.closeFontResources()
        removeDisplayBoxCache(directory)
    }
}

private fun withRatioFixture(original: Boolean = false, test: suspend (RatioFixture) -> Unit) = runBlocking {
    val key = if (original) "COMPOSE_EPUB_FOOTNOTE_IMAGE_INPUT" else "COMPOSE_EPUB_FOOTNOTE_IMAGE_RATIO_INPUT"
    val file = File(checkNotNull(System.getenv(key)) { "需要已锁正式脚注图片ZIP：$key；不能缺省跳过" })
    val expected = if (original) "079c9684f41ee8fb0e40c1e1e7654aea5414c1d3d5962d6ee550b9d2fee60389"
        else "106b3c96e411c7d72a48e1e0ec86a7dcf7bd4f6a44cd4e67a16f1aec2c054ef5"
    val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    assertEquals(expected, digest)
    val book = EpubBook.open(file.absolutePath.toPath())
    val fixture = RatioFixture(book, this)
    try { fixture.start(); test(fixture) } finally { fixture.close(); book.close() }
}
