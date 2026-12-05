package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderImage
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.drawReaderPage
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import javax.imageio.ImageIO
import kotlin.math.roundToInt

/** 只引用基线已有 API，也供 baseline-red 单独注入旧生产使用。 */
internal data class DisplayBoxBookSpec(
    val body: String,
    val picture: ByteArray = displayBoxPng(),
    val bodyStyle: String = "",
    val flags: String = "",
    val layout: String? = null,
)

internal fun displayBoxEntries(spec: DisplayBoxBookSpec): Map<String, ByteArray> = buildMap {
    put("META-INF/container.xml", "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray())
    put("OPS/book.opf", """<package><manifest><item id="c" href="chapter.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c" properties="${spec.flags}"/></spine></package>""".encodeToByteArray())
    put("OPS/chapter.xhtml", """<html><head><style>body{margin:0;font-size:16px;line-height:20px}p{margin:0}</style></head><body style="${spec.bodyStyle}">${spec.body}</body></html>""".encodeToByteArray())
    put("OPS/picture.png", spec.picture)
    spec.layout?.let { layout ->
        put("META-INF/duokan-extension.xml", """<duokan-extension><display-options><layout value="$layout"/><option name="page-width" value="300"/><option name="page-height" value="200"/></display-options></duokan-extension>""".encodeToByteArray())
    }
}

internal fun withDisplayBoxBook(spec: DisplayBoxBookSpec, test: suspend CoroutineScope.(EpubBook) -> Unit) =
    withEpubBook(displayBoxEntries(spec)) { book -> runBlocking { test(book) } }

internal suspend fun CoroutineScope.withDisplayBoxSession(
    book: EpubBook,
    resources: ReaderImageResources,
    onPositionChanged: (String) -> Unit = {},
    test: suspend (ReaderSession, TextMeasurer) -> Unit,
) {
    val resolver = createFontFamilyResolver()
    val job = Job(coroutineContext[Job])
    val fonts = BookFonts { null }
    val reader = ReaderSession(book, { error("正文必须使用正式资源准备器") }, fonts, lazyOf(resolver),
        CoroutineScope(coroutineContext + job), onPositionChanged = onPositionChanged, imageResources = resources)
    try { test(reader, TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)) }
    finally { job.cancelAndJoin(); fonts.close() }
}

internal suspend fun awaitDisplayBoxChapter(reader: ReaderSession): List<ReaderPage> = withTimeout(5_000) {
    while (reader.pageAt(PageTarget(0, null)) == null) {
        check(!reader.currentChapterFailed) { "测试章节准备失败" }
        delay(1)
    }
    generateSequence(0) { it + 1 }.map { reader.pageAt(PageTarget(0, it)) }.takeWhile { it != null }.map { it!! }.toList()
}

internal fun displayBoxImages(pages: List<ReaderPage>): List<ReaderImage> = buildList {
    fun visit(page: ReaderPage) {
        addAll(page.images)
        for (gallery in page.galleries) for (frame in gallery.frames) frame.pages.forEach(::visit)
    }
    pages.forEach(::visit)
}

internal fun displayBoxCacheDirectory(): Path = Files.createTempDirectory("s73-display-box-").toString().toPath()

internal fun removeDisplayBoxCache(directory: Path) = FileSystem.SYSTEM.deleteRecursively(directory)

internal fun decodeDisplayBoxOriginal(bytes: ByteArray): ImageBitmap? =
    runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()

/** Desktop 仅验证目标接线与像素消费者，不作为 Android decode 验收。 */
internal fun sampleDisplayBoxBitmap(bytes: ByteArray, width: Int): ImageBitmap? {
    val source = runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull() ?: return null
    val height = (source.height.toDouble() * width / source.width).roundToInt().coerceAtLeast(1)
    val result = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    val graphics = result.createGraphics()
    try { graphics.drawImage(source, 0, 0, width, height, null) } finally { graphics.dispose() }
    return decodeDisplayBoxOriginal(encodeDisplayBoxImage(result, "png"))
}

internal fun displayBoxPng(width: Int = 120, height: Int = 80): ByteArray =
    encodeDisplayBoxImage(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).apply {
        for (y in 0 until height) for (x in 0 until width) {
            setRGB(x, y, if (x < width / 2) 0xff386641.toInt() else 0xff7353a5.toInt())
        }
    }, "png")

internal fun displayBoxLateHeaderJpeg(): ByteArray = ByteArrayOutputStream().also { output ->
    val source = ImageIO.read(ByteArrayInputStream(displayBoxPng()))
    val jpeg = encodeDisplayBoxImage(source, "jpeg")
    output.write(jpeg, 0, 2)
    repeat(5) {
        output.write(byteArrayOf(0xff.toByte(), 0xef.toByte(), 0xff.toByte(), 0xff.toByte()))
        output.write(ByteArray(65533))
    }
    output.write(jpeg, 2, jpeg.size - 2)
}.toByteArray()

private fun encodeDisplayBoxImage(image: BufferedImage, format: String): ByteArray = ByteArrayOutputStream().also {
    check(ImageIO.write(image, format, it))
}.toByteArray()

internal fun paintDisplayBoxPage(page: ReaderPage): BufferedImage =
    Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
            Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
            drawRect(Color.White)
            drawReaderPage(page)
        }
        surface.makeImageSnapshot().use { image ->
            checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
        }
    }
