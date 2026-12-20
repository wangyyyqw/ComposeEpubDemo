@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package dev.composeepub.demo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubFootnote
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.position.ReaderPageHit
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okio.Path.Companion.toPath
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Typeface
import org.jetbrains.skia.paragraph.Direction
import org.jetbrains.skia.paragraph.Paragraph
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 保留原始书包、字体及两种阅读模式，比较装饰输入与纯文字的弹窗像素。 */
class ReaderFootnoteOverlinePaintTest {
    @Test
    fun `分页忽略上划线且保留书内字体`() = checkNoteDecoration(overlineInputSha, overlineText, false)

    @Test
    fun `连续滚动忽略上划线且保留书内字体`() = checkNoteDecoration(overlineInputSha, overlineText, true)
}

private const val overlineInputSha = "501c51a6d9db8a9876a502cdb2410b407312396e5310ca07e493b4d419b681ab"
private const val overlineFontSha = "76b935340fec14c95acd4ceada6e9cb21573984ca47f8410be979b6d7792da52"
private const val overlineText = "甲alpha OVERLINE 甲beta"
private data class OverlineCapture(val layout: TextLayoutResult, val body: ByteArray)

internal fun checkNoteDecoration(
    sha: String, expected: String, scroll: Boolean, environment: String = "COMPOSE_EPUB_FOOTNOTE_OVERLINE_INPUT",
) {
    val file = File(checkNotNull(System.getenv(environment)) { "请提供原始验证书包 $environment" })
    assertEquals(sha, overlineDigest(file.readBytes()))
    val book = EpubBook.open(file.absolutePath.toPath())
    try {
        runBlocking {
            val fixture = OverlineFixture(book, this)
            try {
                fixture.start()
                if (scroll) fixture.setScroll()
                val popup = fixture.open(scroll)
                val text = assertNotNull(popup.fonts).text
                assertEquals(expected, text.text)
                assertTrue(text.spanStyles.any { it.item.fontFamily != null })
                assertTrue(text.getStringAnnotations(ReaderFootnoteOverlineTag, 0, text.length).isEmpty())
                compareDialogDecoration(popup, fixture.resolver, text)
            } finally { fixture.close() }
        }
    } finally { book.close() }
}

private suspend fun compareDialogDecoration(
    popup: ReaderFootnotePopup, resolver: FontFamily.Resolver, text: AnnotatedString,
) {
    val decorated = AnnotatedString.Builder(text).apply {
        addStringAnnotation(ReaderFootnoteOverlineTag, "", 0, text.length)
        addStyle(androidx.compose.ui.text.SpanStyle(background = Color.Red,
            textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline), 0, text.length)
    }.toAnnotatedString()
    val control = ReaderFootnoteFonts(decorated) {}
    try {
        for (dpr in listOf(1f, 2f)) for (scale in listOf(1f, 2f)) {
            val density = Density(dpr, scale)
            val actual = captureOverlineDialog(popup, resolver, density)
            val extra = captureOverlineDialog(popup.copy(fonts = control), resolver, density)
            assertEquals(text.text, actual.layout.layoutInput.text.text)
            assertTrue(actual.layout.layoutInput.text.spanStyles.all {
                it.item.background == Color.Unspecified && it.item.textDecoration == null
            })
            assertContentEquals(actual.body, extra.body)
        }
    } finally { control.close() }
}

@OptIn(InternalComposeUiApi::class)
private suspend fun captureOverlineDialog(popup: ReaderFootnotePopup, resolver: FontFamily.Resolver, density: Density): OverlineCapture {
    val owners = mutableSetOf<SemanticsOwner>()
    val size = IntSize((640 * density.density).toInt(), (3000 * density.density).toInt())
    val scene = CanvasLayersComposeScene(size = size, density = density,
        coroutineContext = currentCoroutineContext(), platformContext = overlinePlatform(owners, size))
    try {
        Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
            scene.setContent { MaterialTheme { ReaderFootnoteDialog(assertNotNull(popup.resolved.footnote), popup.images,
                {}, popup.fonts, resolver) } }
            withTimeout(5_000) {
                do { scene.render(surface.canvas.asComposeCanvas(), System.nanoTime()); yield() }
                while (scene.hasInvalidations())
            }
            val node = owners.flatMap { overlineNodes(it.unmergedRootSemanticsNode) }.single { candidate ->
                candidate.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == popup.fonts?.text?.text
            }
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(assertNotNull(node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action).invoke(layouts))
            val bounds = node.boundsInWindow
            assertEquals(node.size.width.toFloat(), bounds.width, .001f, "正式Dialog正文必须完整可见，不得使用被窗口裁短的宽")
            assertEquals(node.size.height.toFloat(), bounds.height, .001f)
            assertTrue(bounds.left >= 0f && bounds.top >= 0f && bounds.right <= size.width && bounds.bottom <= size.height)
            val png = surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes }
            }
            assertEquals(layouts.single().size, node.size)
            return OverlineCapture(layouts.single(), cropOverlineBody(png, bounds))
        }
    } finally { scene.close() }
}

@OptIn(InternalComposeUiApi::class)
private fun overlinePlatform(owners: MutableSet<SemanticsOwner>, size: IntSize): PlatformContext = object : PlatformContext by PlatformContext.Empty {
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

private fun overlineNodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::overlineNodes)

private fun cropOverlineBody(png: ByteArray, bounds: Rect): ByteArray {
    val coordinates = listOf(bounds.left, bounds.top, bounds.right, bounds.bottom)
    coordinates.forEach { assertEquals(it.roundToInt().toFloat(), it, .001f, "真实scene crop不得丢失分数坐标") }
    val image = ImageIO.read(ByteArrayInputStream(png))
    assertTrue(bounds.left >= 0f && bounds.top >= 0f && bounds.right <= image.width && bounds.bottom <= image.height)
    val cropped = image.getSubimage(bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt())
    assertTrue(cropped.getRGB(0, 0, cropped.width, cropped.height, null, 0, cropped.width).all { it ushr 24 == 255 },
        "弹窗正文对照必须完全不透明")
    return ByteArrayOutputStream().use { stream -> ImageIO.write(cropped, "PNG", stream); stream.toByteArray() }
}

private class OverlineFixture(val book: EpubBook, scope: CoroutineScope) {
    private val platform = desktopReaderFontPlatform()
    val resolver = platform.createResolver()
    private val owner = Job(scope.coroutineContext[Job])
    private val sessionScope = CoroutineScope(scope.coroutineContext + owner)
    val reader = ReaderSession(book, { Image.makeFromEncoded(it).toComposeImageBitmap() }, platform.bookFonts(lazyOf(resolver)),
        lazyOf(resolver), sessionScope)
    private val paged = ReaderFootnoteController(reader, PageTurn(reader, sessionScope), sessionScope)
    private val continuous = ScrollFootnoteController(reader, sessionScope)
    private val chapter = book.loadChapter(0)

    suspend fun start() {
        assertEquals(overlineFontSha, overlineDigest(assertNotNull(book.readResource("OPS/fonts/regular.otf"))))
        reader.setViewport(IntSize(900, 1400), TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr))
        page()
    }

    suspend fun setScroll() { reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll); page() }

    private suspend fun page(): ReaderPage = withTimeout(5_000) {
        while (reader.currentPage == null || reader.currentChapterPending) delay(1)
        assertNotNull(reader.currentPage)
    }

    suspend fun open(scroll: Boolean): ReaderFootnotePopup {
        val page = page()
        val path = chapter.links.single { it.href == "#overline" }.sourcePath
        if (scroll) {
            val visible = reader.scrollPages.first { it.chapterIndex == 0 && it.pageIndex == 0 }
            val content = visible.segment.content
            val hit = hit(content, path) { reader.hitTestScrollPage(0, 0, it) }
            continuous.open(visible, content, hit, centerTap = false, onOpenMenu = { error("注号不应打开菜单") })
        } else {
            val hit = hit(page, path, reader::hitTestCurrentPage)
            paged.tap(hit.rect.center, IntSize(900, 1400), Offset.Zero, 1f,
                fullScreenNext = false, enabled = true, openMenu = { error("注号不应打开菜单") })
        }
        return withTimeout(5_000) {
            while ((if (scroll) continuous.popup else paged.popup) == null) delay(1)
            assertNotNull(if (scroll) continuous.popup else paged.popup)
        }
    }

    private fun hit(page: ReaderPage, path: List<Int>, hitTest: (Offset) -> ReaderPageHit?): ReaderPageHit {
        for (line in page.lines) for (run in line.sourceRuns) {
            if (run.domPath.take(path.size) != path) continue
            for (offset in run.layoutStart until run.layoutEnd) {
                val box = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)
                if (!box.isEmpty) hitTest(box.center)?.takeIf { it.point.sourcePath.take(path.size) == path }?.let { return it }
            }
        }
        error("正式页面找不到注号路径：$path")
    }

    suspend fun close() {
        paged.dismiss(); continuous.dismiss()
        owner.cancelAndJoin()
        reader.closeFontResources()
    }
}

private fun overlineDigest(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
