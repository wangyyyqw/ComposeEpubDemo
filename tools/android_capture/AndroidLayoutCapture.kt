package dev.composeepub.demo.capture

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.drawReaderPage
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.layout.composeFamily
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath
import org.json.JSONObject

private const val INSET = 16
private const val DPR = 3
private const val BASE_SIZE = 16f
private const val LINE_HEIGHT = 1.6f
private const val TRIM_EDGES = true
private val cssDensity = Density(1f, 1f)

class AndroidLayoutCapture : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val originalLocale = LocaleList.getDefault()
        try {
            LocaleList.setDefault(LocaleList(Locale.SIMPLIFIED_CHINESE))
            val root = File(targetContext.cacheDir, "epub-capture")
            val request = JSONObject(File(root, "request.json").readText())
            val layout = capture(root, request)
            File(root, "layout.json").writeText(encodeJson(layout) + "\n")
            finish(Activity.RESULT_OK, Bundle())
        } catch (error: Exception) {
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("stream", error.stackTraceToString()) })
        } finally {
            LocaleList.setDefault(originalLocale)
        }
    }

    private fun capture(root: File, request: JSONObject): CaptureJson {
        val viewport = Viewport(request)
        val fonts = CaptureFonts(root)
        val resolver = createFontFamilyResolver(targetContext)
        runBlocking { fonts.families.values.forEach { resolver.preload(it) } }
        val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
        val input = File(root, "input.epub")
        val book = EpubBook.open(input.absolutePath.toPath())
        return try {
            val chapters = captureChapters(book, root, viewport, fonts, measurer)
            mapOf(
                "schemaVersion" to 1,
                "sourceCoordinates" to "chapter-anchor-utf16",
                "engine" to (engineRecord(request) + ("fontRequests" to fonts.requests.values.toList())),
                "input" to mapOf("name" to request.getString("name"), "sha256" to input.sha256()),
                "config" to viewport.record(fonts.records),
                "book" to mapOf("spineCount" to book.chapters.size, "tocSource" to book.tocSource.name.lowercase(Locale.ROOT)),
                "chapters" to chapters,
            )
        } finally {
            book.close()
        }
    }

    private fun engineRecord(request: JSONObject): CaptureJson = mapOf(
        "runner" to "compose-android-instrumentation",
        "checkoutHead" to request.getString("checkoutHead"),
        "productionSourceSha256" to request.getString("productionSourceSha256"),
        "captureSourceSha256" to request.getString("captureSourceSha256"),
        "deviceModel" to Build.MODEL,
        "androidSdk" to Build.VERSION.SDK_INT,
        "androidRelease" to Build.VERSION.RELEASE,
        "deviceDensity" to targetContext.resources.displayMetrics.density,
        "deviceFontScale" to targetContext.resources.configuration.fontScale,
    )
}

private class Viewport(request: JSONObject) {
    val width = request.getInt("width")
    val height = request.getInt("height")
    val size = Size((width + 2 * INSET).toFloat(), (height + 2 * INSET).toFloat())
    val readerStyle = CssReaderStyle(fontSize = request.getDouble("fontSize").toFloat(), lineHeightMultiplier = LINE_HEIGHT)

    fun record(fonts: List<CaptureJson>): CaptureJson = mapOf(
        "pageWidth" to size.width, "pageHeight" to size.height,
        "contentWidth" to width, "contentHeight" to height,
        "insets" to List(4) { INSET }, "dpr" to DPR, "textScale" to cssDensity.fontScale,
        "locale" to Locale.getDefault().toLanguageTag(),
        "orientation" to if (width > height) "landscape" else "portrait",
        "trimTextEdges" to TRIM_EDGES,
        "baseFontSize" to BASE_SIZE,
        "baseFontFamilies" to readerStyle.defaultFontFamilies,
        "baseLineHeight" to null,
        "overrides" to mapOf(
            "fontSize" to readerStyle.fontSize,
            "lineHeight" to readerStyle.lineHeightMultiplier,
            "justifyUnspecifiedProse" to readerStyle.justifyUnspecifiedProse,
        ),
        "fonts" to fonts,
        "defaultFallback" to listOf("builtin_song", "platform"),
        "sansFallback" to listOf("builtin_hei", "platform"),
        "paperArgb" to 4294967295L,
    )
}

private fun captureChapters(
    book: EpubBook,
    root: File,
    viewport: Viewport,
    fonts: CaptureFonts,
    measurer: TextMeasurer,
): List<CaptureJson> = book.chapters.indices.map { index ->
    val chapter = book.loadChapter(index)
    val styled = styleChapter(chapter, viewport.readerStyle, BASE_SIZE, null, book::readResource)
    val pages = paginateChapter(
        chapter, styled, viewport.width, viewport.height, measurer,
        fontFamilyFor = fonts::resolve, trimTextEdges = TRIM_EDGES,
    ) { path -> book.readResource(path)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    captureChapter(chapter, pages) { page, name -> paintPng(page, viewport.size, File(root, name)) }
}

private class CaptureFonts(directory: File) {
    val requests = linkedMapOf<List<String>, CaptureJson>()
    private data class Face(val family: String, val weight: FontWeight, val file: File)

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
        val registered = when (names.firstOrNull()?.lowercase(Locale.ROOT)) {
            null, "serif", "builtin_song", "source han serif sc", "sourcehanserifsc" -> "builtin_song"
            "sans-serif", "system-ui", "builtin_hei", "source han sans sc", "sourcehansanssc" -> "builtin_hei"
            else -> null
        }
        val resolved = registered?.let(families::getValue) ?: names.composeFamily()
        requests[names.toList()] = mapOf(
            "declared" to names, "primary" to (registered ?: resolved.toString()),
            "fallback" to listOf("platform"),
        )
        return resolved
    }
}

private fun paintPng(page: ReaderPage, size: Size, output: File) {
    val bitmap = Bitmap.createBitmap(size.width.toInt() * DPR, size.height.toInt() * DPR, Bitmap.Config.ARGB_8888)
    try {
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, Canvas(bitmap.asImageBitmap()), size) {
            scale(DPR.toFloat(), pivot = Offset.Zero) {
                drawRect(Color.White)
                translate(INSET.toFloat(), INSET.toFloat()) { drawReaderPage(page) }
            }
        }
        output.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    } finally {
        bitmap.recycle()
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
