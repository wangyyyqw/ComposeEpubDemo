package dev.composeepub.demo.capture

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.CssViewport
import dev.composeepub.demo.css.prepareStyledChapter
import dev.composeepub.demo.layout.ChapterLayoutContract
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.drawReaderPage
import dev.composeepub.demo.layout.drawAuthorPageBackground
import dev.composeepub.demo.layout.paginateChapterWithImageMetadata
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.ui.ReaderImageResources
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
        val resolver = createFontFamilyResolver(targetContext)
        val fonts = CaptureFonts(root, targetContext, resolver)
        val fontAdapter = fonts.diagnostics(targetContext, resolver)
        val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
        val naturalMetrics = naturalMetricsProbe(measurer)
        val input = File(root, "input.epub")
        val book = EpubBook.open(input.absolutePath.toPath())
        return try {
            val chapters = targetContext.captureChapters(book, root, viewport, fonts, measurer)
            mapOf(
                "schemaVersion" to 1,
                "sourceCoordinates" to "chapter-anchor-utf16",
                "engine" to (engineRecord(request) + mapOf(
                    "fontRequests" to fonts.requests.values.toList(), "fontAdapter" to fontAdapter,
                    "naturalMetricsProbe" to naturalMetrics,
                    "productionParagraphGenericProbe" to productionParagraphGenericProbe(targetContext, root),
                )),
                "input" to mapOf("name" to request.getString("name"), "sha256" to input.sha256()),
                "config" to viewport.record(fonts),
                "book" to mapOf("spineCount" to book.chapters.size, "tocSource" to book.tocSource.name.lowercase(Locale.ROOT)),
                "chapters" to chapters,
            )
        } finally {
            fonts.close()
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

    fun record(fonts: CaptureFonts): CaptureJson = mapOf(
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
        "fonts" to fonts.records,
        "defaultFallback" to fonts.defaultFallback,
        "sansFallback" to fonts.sansFallback,
        "paperArgb" to 4294967295L,
    )
}

private fun android.content.Context.captureChapters(
    book: EpubBook,
    root: File,
    viewport: Viewport,
    fonts: CaptureFonts,
    measurer: TextMeasurer,
): List<CaptureJson> = runBlocking {
    val resources = ReaderImageResources(File(root, "reader-image-cache").absolutePath.toPath(), { bytes ->
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    })
    try {
        var sessionTarget: VerticalSessionTarget? = null
        val records = book.chapters.indices.map { index ->
            val chapter = book.loadChapter(index)
            val context = currentCoroutineContext()
            val size = IntSize(viewport.width, viewport.height)
            val styled = prepareStyledChapter(chapter, BASE_SIZE, null, viewport.readerStyle, book::readResource,
                null, { context.ensureActive() }, CssViewport(size))
            val images = resources.prepareWithMetadata(chapter, styled, size,
                probeArchive = { path -> book.probeImageResource(path) { context.ensureActive() } }) { path ->
                context.ensureActive()
                book.readResource(path)
            }
            fonts.withChapter(styled, book::readFont) { resolve ->
                val pages = paginateChapterWithImageMetadata(
                    chapter, styled.root, viewport.width, viewport.height, measurer,
                    fontFamilyFor = resolve, trimTextEdges = TRIM_EDGES,
                    checkCancellation = { context.ensureActive() }, imageMetadataFor = images.metadata::get,
                    fullscreenVariant = images.fullscreenVariant, imageFor = images.bitmaps::get,
                    layoutContract = ChapterLayoutContract.FrozenPublication,
                    paperBounds = Rect(-INSET.toFloat(), -INSET.toFloat(),
                        viewport.width + INSET.toFloat(), viewport.height + INSET.toFloat()),
                )
                val candidate = verticalSessionTarget(chapter, pages, styled.fontFaces.size)
                if (candidate != null && candidate.sourceLength > (sessionTarget?.sourceLength ?: -1)) sessionTarget = candidate
                captureChapter(chapter, pages) { page, name -> paintPng(page, viewport.size, File(root, name)) } + mapOf(
                    "positionProbe" to captureVerticalPositionProbe(chapter, pages, ChapterTextCoordinates(chapter, styled.root).text),
                )
            }
        }
        attachVerticalReaderSession(book, sessionTarget, records,
            IntSize(viewport.width, viewport.height) to viewport.readerStyle, this@captureChapters)
    } finally {
        resources.close()
    }
}

private fun paintPng(page: ReaderPage, size: Size, output: File) {
    val bitmap = Bitmap.createBitmap(size.width.toInt() * DPR, size.height.toInt() * DPR, Bitmap.Config.ARGB_8888)
    try {
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, Canvas(bitmap.asImageBitmap()), size) {
            scale(DPR.toFloat(), pivot = Offset.Zero) {
                drawRect(Color.White)
                drawAuthorPageBackground(
                    page.authorPageBackground, page.authorPageGradient, page.authorPageBackgroundImage,
                    page.authorPageOpacity,
                )
                translate(INSET.toFloat(), INSET.toFloat()) { drawReaderPage(page, null, paintAuthorBackground = false) }
            }
        }
        output.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    } finally {
        bitmap.recycle()
    }
}

internal fun File.sha256(): String {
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
