package dev.composeepub.demo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.translate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toArgb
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.position.ReaderPageHit
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.coroutines.CoroutineContext
import kotlin.math.ceil
import kotlin.math.floor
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
import org.jetbrains.skia.ClipMode
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.RRect
import org.jetbrains.skia.Surface

/** 正式ZIP→同会话资源/两控制器→Dialog；native参考验证公开采样合同，不冒充新Flutter像素oracle。 */
class ReaderFootnoteImageFinishTest {
    @Test
    fun `原两像素图片满宽放大并在两种底色显出四逻辑像素圆角`() = withFinishFixture { f ->
        for (continuous in listOf(false, true)) {
            f.mode(continuous)
            val original = f.identity()
            val popup = f.open("#finish-small", continuous)
            for (density in finishDensities) for (background in finishBackgrounds) {
                withFinishDialog(popup, f.resolver, density, background) {
                    assertFinish(popup, checkStrictSamplingEquivalence = false)
                }
            }
            assertEquals(original, f.identity(), "弹层滚动不得改变正文及CFI")
        }
    }

    @Test
    fun `高频横竖图严格源矩形等Medium参考且Low等效并保留上下圆角`() = withFinishFixture { f ->
        for (continuous in listOf(false, true)) {
            f.mode(continuous)
            for (id in listOf("wide", "portrait")) {
                val original = f.identity()
                val popup = f.open("#finish-$id", continuous)
                for (density in finishDensities) {
                    withFinishDialog(popup, f.resolver, density, finishBackgrounds.first()) {
                        assertFinish(popup, checkStrictSamplingEquivalence = true)
                    }
                }
                assertEquals(original, f.identity())
            }
        }
    }
}

private val finishDensities = listOf(Density(1f), Density(2f))
private val finishBackgrounds = listOf(Color.White, Color(0xff204060))
private val SemanticsNode.finishBounds: Rect get() = Rect(positionInWindow, size.toSize())
private fun finishNodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::finishNodes)

@OptIn(InternalComposeUiApi::class)
private class FinishDialog(popup: ReaderFootnotePopup, resolver: FontFamily.Resolver, val density: Density,
    private val background: Color, context: CoroutineContext) {
    private val owners = mutableSetOf<SemanticsOwner>()
    private val size = IntSize((640 * density.density).roundToInt(), (420 * density.density).roundToInt())
    private val scene = CanvasLayersComposeScene(size = size, density = density,
        coroutineContext = context, platformContext = finishPlatform(owners, size))
    private val surface = Surface.makeRasterN32Premul(size.width, size.height)
    private var frameTime = System.nanoTime()
    private val tag = "${popup.resolved.footnote?.imagePaths?.firstOrNull()?.substringAfterLast('/')}-${popup.requestId}-${System.identityHashCode(popup)}"
    private val nodes get() = owners.flatMap { finishNodes(it.unmergedRootSemanticsNode) }
    private val body get() = nodes.single { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }
    private val picture get() = nodes.single {
        it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { s -> s.startsWith("注释图片：") } == true
    }

    init {
        scene.setContent { MaterialTheme(colorScheme = lightColorScheme(surface = background, surfaceTint = background)) {
            ReaderFootnoteDialog(assertNotNull(popup.resolved.footnote), popup.images, {}, popup.fonts, resolver)
        } }
    }

    suspend fun render() = withTimeout(5_000) {
        do {
            frameTime += 16_666_667
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), frameTime)
            yield()
        } while (scene.hasInvalidations())
    }

    suspend fun assertFinish(popup: ReaderFootnotePopup, checkStrictSamplingEquivalence: Boolean) {
        val bitmap = assertNotNull(assertNotNull(popup.images).values.single().bitmap)
        assertEquals(body.size.width, picture.size.width, "成功图片槽宽来自真实正文")
        if (checkStrictSamplingEquivalence) assertTrue(bitmap.width > picture.size.width, "真实解码图必须发生缩小采样")
        else assertEquals(2 to 2, bitmap.width to bitmap.height, "必须经过原2×2位图放大")
        assertEquals((body.size.width.toDouble() * bitmap.height / bitmap.width).roundToInt(), picture.size.height)
        for (bottom in listOf(false, true)) {
            val range = assertNotNull(body.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange))
            scrollBy(if (bottom) range.maxValue() - range.value() else -range.value())
            val slot = picture.finishBounds
            val visible = picture.boundsInWindow
            val region = finishRegion(visible)
            assertTrue(region.width > 8 * density.density && region.height > 8 * density.density)
            val actual = snapshot(surface)
            val expected = finishReference(bitmap, size, slot, density.density, background.toArgb(), medium = true)
            val low = finishReference(bitmap, size, slot, density.density, background.toArgb(), medium = false)
            finishOutput(actual, "$tag-${density.density}-${background.toArgb()}-$bottom-actual")
            finishOutput(expected, "$tag-${density.density}-${background.toArgb()}-$bottom-medium")
            assertTrue(finishPixels(actual, region).contentEquals(finishPixels(expected, region)), "实际成功Image必须消费4dp圆角及Medium采样")
            if (checkStrictSamplingEquivalence) assertTrue(finishPixels(expected, region).contentEquals(finishPixels(low, region)),
                "严格源矩形会清除mipmap，Low/Medium均LINEAR")
            assertFinishCorners(actual, slot, bottom, background.toArgb())
        }
    }

    private fun assertFinishCorners(actual: BufferedImage, slot: Rect, bottom: Boolean, background: Int) {
        val y = if (bottom) floor(slot.bottom).toInt() - 1 else ceil(slot.top).toInt()
        val left = ceil(slot.left).toInt()
        val right = floor(slot.right).toInt() - 1
        assertEquals(background, actual.getRGB(left, y), "clip应透出底色而非源图方角")
        assertEquals(background, actual.getRGB(right, y))
        val strip = (0 until ceil(4 * density.density).toInt()).map { actual.getRGB(left + it, y) }
        assertTrue(strip.any { it != background }, "4dp范围内应出现抗锯齿边界或图像，半径不得意外扩大")
    }

    private suspend fun scrollBy(delta: Float) = coroutineScope {
        val action = assertNotNull(body.config.getOrNull(SemanticsActions.ScrollByOffset))
        val result = async { scene.withMonotonicFrameClock { action(Offset(0f, delta)) } }
        withTimeout(5_000) { while (!result.isCompleted) { render(); yield() } }
        result.await()
        render()
    }

    fun close() { scene.close(); surface.close() }
}

private fun finishRegion(rect: Rect) = java.awt.Rectangle(ceil(rect.left).toInt(), ceil(rect.top).toInt(),
    floor(rect.right).toInt() - ceil(rect.left).toInt(), floor(rect.bottom).toInt() - ceil(rect.top).toInt())

private fun finishPixels(image: BufferedImage, rect: java.awt.Rectangle): IntArray =
    image.getRGB(rect.x, rect.y, rect.width, rect.height, null, 0, rect.width)

/** 显式Skia公开采样与物理RRect；不调用Compose clip/Image/产品尺寸helper。 */
private fun finishReference(bitmap: androidx.compose.ui.graphics.ImageBitmap, sceneSize: IntSize, slot: Rect,
    density: Float, background: Int, medium: Boolean): BufferedImage {
    return Surface.makeRasterN32Premul(sceneSize.width, sceneSize.height).use { target ->
        target.canvas.clear(background)
        val radius = 4 * density
        target.canvas.clipRRect(RRect.makeLTRB(slot.left, slot.top, slot.right, slot.bottom, radius), ClipMode.INTERSECT, true)
        Image.makeFromBitmap(bitmap.asSkiaBitmap()).use { image -> Paint().use { paint ->
            target.canvas.drawImageRect(image, org.jetbrains.skia.Rect.makeWH(bitmap.width.toFloat(), bitmap.height.toFloat()),
                org.jetbrains.skia.Rect.makeLTRB(slot.left, slot.top, slot.right, slot.bottom),
                FilterMipmap(FilterMode.LINEAR, if (medium) MipmapMode.NEAREST else MipmapMode.NONE), paint, true)
        } }
        snapshot(target)
    }
}

private fun snapshot(surface: Surface): BufferedImage = surface.makeImageSnapshot().use { image ->
    assertNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { data -> ImageIO.read(ByteArrayInputStream(data.bytes)) }
}

private fun finishOutput(image: BufferedImage, name: String) {
    System.getenv("COMPOSE_EPUB_FOOTNOTE_IMAGE_FINISH_OUTPUT")?.let { directory ->
        val file = File(directory, "$name.png")
        file.parentFile.mkdirs()
        ImageIO.write(image, "png", file)
    }
}

@OptIn(InternalComposeUiApi::class)
private suspend fun withFinishDialog(popup: ReaderFootnotePopup, resolver: FontFamily.Resolver,
    density: Density, background: Color, test: suspend FinishDialog.() -> Unit) {
    val dialog = FinishDialog(popup, resolver, density, background, currentCoroutineContext())
    try { dialog.render(); dialog.test() } finally { dialog.close() }
}

@OptIn(InternalComposeUiApi::class)
private fun finishPlatform(owners: MutableSet<SemanticsOwner>, size: IntSize): PlatformContext =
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

private class FinishFixture(private val book: EpubBook, scope: CoroutineScope) {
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

private fun withFinishFixture(test: suspend (FinishFixture) -> Unit) = runBlocking {
    val file = File(checkNotNull(System.getenv("COMPOSE_EPUB_FOOTNOTE_IMAGE_FINISH_INPUT")) {
        "需要已锁正式脚注图片ZIP，不能缺省跳过"
    })
    val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    assertEquals("bd9ac24ac2887edf40805e483a985a13226f6713a047cab762cc72c043027a2c", digest)
    val book = EpubBook.open(file.absolutePath.toPath())
    val fixture = FinishFixture(book, this)
    try { fixture.start(); test(fixture) } finally { fixture.close(); book.close() }
}
