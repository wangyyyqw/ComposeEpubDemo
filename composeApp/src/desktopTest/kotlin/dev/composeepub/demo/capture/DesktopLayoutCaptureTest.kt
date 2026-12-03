package dev.composeepub.demo.capture

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.drawReaderPage
import dev.composeepub.demo.layout.paginateChapter
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

private const val WIDTH = 358
private const val HEIGHT = 812
private const val INSET = 16
private const val DPR = 3
private const val FONT_SIZE = 18f
private const val LINE_HEIGHT = 1.6f
private val cssDensity = Density(1f, 1f)

class DesktopLayoutCaptureTest {
    @Test
    fun capture() {
        val inputs = System.getenv("COMPOSE_EPUB_CAPTURE_INPUTS") ?: return
        val output = File(checkNotNull(System.getenv("COMPOSE_EPUB_CAPTURE_OUT")))
        val fonts = CaptureFonts(File(checkNotNull(System.getenv("COMPOSE_EPUB_CAPTURE_FONTS"))))
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
            val resolver = createFontFamilyResolver()
            runBlocking { fonts.families.values.forEach { resolver.preload(it) } }
            val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
            for (input in inputs.lineSequence()) {
                val file = File(input)
                captureBook(file, File(output, file.nameWithoutExtension), fonts, measurer)
            }
        } finally {
            Locale.setDefault(originalLocale)
        }
    }
}

private fun captureBook(input: File, output: File, fonts: CaptureFonts, measurer: TextMeasurer) {
    check(output.mkdir()) { "无法创建采集目录 $output" }
    val book = EpubBook.open(input.absolutePath.toPath())
    val chapters = try {
        book.chapters.indices.map { index ->
            val chapter = book.loadChapter(index)
            val styled = styleChapter(chapter, FONT_SIZE, LINE_HEIGHT, book::readResource)
            val pages = paginateChapter(chapter, styled, WIDTH, HEIGHT, measurer, fonts::resolve) { path ->
                book.readResource(path)?.let { bytes ->
                    runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
                }
            }
            captureChapter(chapter, pages) { page, name -> paintPng(page, File(output, name)) }
        }
    } finally {
        book.close()
    }
    val layout = mapOf(
        "schemaVersion" to 1,
        "sourceCoordinates" to "chapter-anchor-utf16",
        "engine" to mapOf(
            "runner" to "compose-desktop-skia",
            "checkoutHead" to System.getenv("COMPOSE_EPUB_CAPTURE_HEAD"),
            "productionSourceSha256" to System.getenv("COMPOSE_EPUB_CAPTURE_SOURCE_SHA256"),
            "javaRuntime" to System.getProperty("java.runtime.version"),
            "os" to System.getProperty("os.name"),
            "osVersion" to System.getProperty("os.version"),
            "arch" to System.getProperty("os.arch"),
        ),
        "input" to mapOf("name" to input.name, "sha256" to input.sha256()),
        "config" to captureConfig(fonts.records),
        "chapters" to chapters,
    )
    File(output, "layout.json").writeText(encodeJson(layout) + "\n")
}

private fun captureConfig(fonts: List<CaptureJson>): CaptureJson = mapOf(
    "pageWidth" to WIDTH + INSET * 2,
    "pageHeight" to HEIGHT + INSET * 2,
    "contentWidth" to WIDTH,
    "contentHeight" to HEIGHT,
    "insets" to List(4) { INSET },
    "dpr" to DPR,
    "textScale" to 1,
    "locale" to "zh-CN",
    "orientation" to "portrait",
    "trimTextEdges" to false,
    "baseFontSize" to FONT_SIZE,
    "baseFontFamilies" to emptyList<String>(),
    "baseLineHeight" to LINE_HEIGHT,
    "overrides" to emptyMap<String, Float>(),
    "fonts" to fonts,
    "defaultFallback" to listOf("builtin_song", "platform"),
    "sansFallback" to listOf("builtin_hei", "platform"),
    "paperArgb" to 0xffffffffL,
)

private class CaptureFonts(directory: File) {
    private val faces = listOf("builtin_song" to "SourceHanSerifSC", "builtin_hei" to "SourceHanSansSC")
        .flatMap { (family, stem) ->
            listOf(FontWeight.Normal to "Regular", FontWeight.Bold to "Bold").map { (weight, face) ->
                Face(family, weight, File(directory, "$stem-$face.otf"))
            }
        }

    val families = faces.groupBy(Face::family).mapValues { (_, faces) ->
        FontFamily(*faces.map { Font(it.file, it.weight) }.toTypedArray())
    }

    val records = faces.map { face ->
        mapOf("family" to face.family, "weight" to face.weight.weight, "file" to face.file.name, "sha256" to face.file.sha256())
    }

    fun resolve(names: List<String>): FontFamily? {
        val family = names.firstOrNull()?.lowercase(Locale.ROOT)
        return when (family) {
            null, "serif", "builtin_song", "source han serif sc", "sourcehanserifsc" -> families.getValue("builtin_song")
            "sans-serif", "system-ui", "builtin_hei", "source han sans sc", "sourcehansanssc" -> families.getValue("builtin_hei")
            else -> null
        }
    }

    private data class Face(val family: String, val weight: FontWeight, val file: File)
}

private fun paintPng(page: ReaderPage, output: File) {
    val size = Size((WIDTH + INSET * 2).toFloat(), (HEIGHT + INSET * 2).toFloat())
    Surface.makeRasterN32Premul(size.width.toInt() * DPR, size.height.toInt() * DPR).use { surface ->
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), size) {
            scale(DPR.toFloat(), pivot = Offset.Zero) {
                drawRect(Color.White)
                translate(INSET.toFloat(), INSET.toFloat()) { drawReaderPage(page) }
            }
        }
        surface.makeImageSnapshot().use { image ->
            checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { output.writeBytes(it.bytes) }
        }
    }
}

private fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        var count = input.read(buffer)
        while (count != -1) {
            digest.update(buffer, 0, count)
            count = input.read(buffer)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
