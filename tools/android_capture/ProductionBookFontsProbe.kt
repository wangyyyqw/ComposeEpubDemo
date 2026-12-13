package dev.composeepub.demo.capture

import android.annotation.TargetApi
import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.text.TextRunShaper
import android.os.Build
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubFont
import dev.composeepub.demo.ui.BookFonts
import dev.composeepub.demo.ui.androidReaderFontPlatform
import java.io.File
import kotlinx.coroutines.CancellationException

/** 只消费正式客户端工厂与 BookFonts，不另建 native 字体链。 */
internal fun productionBookFontsProbe(context: Context, faces: List<CaptureFace>): CaptureJson =
    if (Build.VERSION.SDK_INT >= 31) ProductionBookFontsProbe(context, faces).verify() else mapOf(
        "status" to "unsupported", "minimumSdk" to 31,
        "reason" to "最终字形文件检查需要 API 31，低版本不能据此报告正式字体链通过",
    )

@TargetApi(31)
private class ProductionBookFontsProbe(private val context: Context, private val faces: List<CaptureFace>) {
    private val platform = androidReaderFontPlatform(context, useBundledFonts = true)
    private val resolver = platform.createResolver()
    private val fonts = BookFonts(platform.buildChain) { platform.load(it, resolver) }
    private val adjustment = context.resources.configuration.fontWeightAdjustment.takeUnless {
        it == Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED
    } ?: 0
    private val styles = listOf(400, 523, 700).flatMap { weight ->
        listOf(FontStyle.Normal, FontStyle.Italic).map { FontWeight(weight) to it }
    }

    fun verify(): CaptureJson {
        val before = cachedFonts(context)
        return try {
            val familyFor = fonts.chapterResolver(chapter()) { path ->
                faces.firstOrNull { it.file.name == path }?.let { EpubFont(path, "font/otf", it.file.readBytes()) }
            }
            val checks = listOf(listOf("builtin_song", "builtin_hei"), listOf("builtin_hei", "builtin_song")).flatMap { names ->
                val family = checkNotNull(familyFor(names + "serif")) { "正式 BookFonts 未解析书内族" }
                styles.flatMap { (weight, style) ->
                    val typeface = resolver.resolve(family, weight, style, FontSynthesis.None).value as Typeface
                    check(typeface.weight == (weight.weight + adjustment).coerceIn(1, 1000) &&
                        typeface.isItalic == (style == FontStyle.Italic)) { "正式字体链丢失实际字重/样式" }
                    val request = ProductionFontRequest(names, weight, style)
                    listOf("甲" to names.first(), "炷" to "builtin_hei").map { (text, selected) ->
                        glyphCheck(typeface, text, selected, request)
                    }
                }
            }
            val created = cachedFonts(context) - before
            check(created.size == faces.size) { "正式字体文件缓存未按 face 复用：${created.size}/${faces.size}" }
            mapOf("status" to "passed", "via" to "androidReaderFontPlatform → BookFonts.chapterResolver → Compose resolver → TextRunShaper",
                "fontWeightAdjustment" to adjustment, "checks" to checks, "createdFiles" to created.size,
                "variableFonts" to "not-tested-no-variable-asset", "releaseCheck" to "passed",
                "singleFamilyGenericProbe" to singleFamilyGenericProbe(context, faces))
        } finally {
            fonts.close()
            check((cachedFonts(context) - before).isEmpty()) { "正式字体探针关闭后仍留有书内字体文件" }
        }
    }

    private fun chapter(): StyledChapter = StyledChapter(
        StyledElement("body", emptyMap(), CssStyle(), styles.map { (weight, style) ->
            StyledElement("span", emptyMap(), CssStyle(fontWeight = weight.weight, italic = style == FontStyle.Italic), emptyList())
        }),
        faces.map { CssFontFace(it.family, listOf(CssFontSource.Resource(it.file.name)), it.weight.weight..it.weight.weight) },
    )

    private fun glyphCheck(typeface: Typeface, text: String, selected: String, request: ProductionFontRequest): CaptureJson {
        val paint = Paint().apply { this.typeface = typeface; textSize = 18f }
        val glyphs = TextRunShaper.shapeTextRun(text, 0, text.length, 0, text.length, 0f, 0f, false, paint)
        check(glyphs.glyphCount() > 0) { "正式字体链未生成字形：$text" }
        val expected = faces.filter { it.family == selected &&
            (adjustment != 0 || request.weight.weight !in listOf(400, 700) || it.weight == request.weight) }.associateBy { it.file.sha256() }
        val actual = (0 until glyphs.glyphCount()).map { index ->
            val font = glyphs.getFont(index)
            val digest = font.file?.sha256()
            val face = expected[digest]
            check(glyphs.getGlyphId(index) != 0 && face != null && font.style.weight == face.weight.weight) {
                "正式字体链选择错误：$text/${request.weight}/${request.style} → ${font.file}/${font.style}"
            }
            mapOf("id" to glyphs.getGlyphId(index), "asset" to face.file.name, "sha256" to digest,
                "weight" to font.style.weight, "slant" to font.style.slant)
        }
        return mapOf("declared" to request.names, "text" to text, "expectedFamily" to selected,
            "requestedWeight" to request.weight.weight, "requestedStyle" to if (request.style == FontStyle.Italic) "italic" else "normal",
            "typefaceWeight" to typeface.weight, "typefaceItalic" to typeface.isItalic, "glyphs" to actual)
    }
}

private class ProductionFontRequest(val names: List<String>, val weight: FontWeight, val style: FontStyle)

/** 旧实现不匹配时只记录失败，使同次 S15 正式采集仍能完成。 */
@TargetApi(31)
private fun singleFamilyGenericProbe(context: Context, faces: List<CaptureFace>): CaptureJson = try {
    SingleFamilyGenericProbe(context, faces.filter { it.family == "builtin_song" }).verify()
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    mapOf("status" to "error", "errorType" to error.javaClass.name, "error" to error.message)
}

@TargetApi(31)
private class SingleFamilyGenericProbe(private val context: Context, private val faces: List<CaptureFace>) {
    private val platform = androidReaderFontPlatform(context, useBundledFonts = true)
    private val resolver = platform.createResolver()
    private val fonts = BookFonts(platform.buildChain) { platform.load(it, resolver) }
    private val digests = mutableMapOf<File, String>()
    private val sourceDigests = faces.map { it.file.sha256() }.toSet()
    private val candidates = listOf("é", "ñ", "ø", "æ", "ß", "Ω", "Ж", "€", "−", "∑")
    private val styles = listOf(400, 523, 700).flatMap { weight ->
        listOf(FontStyle.Normal, FontStyle.Italic).map { FontWeight(weight) to it }
    }
    private val adjustment = context.resources.configuration.fontWeightAdjustment.takeUnless {
        it == Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED
    } ?: 0

    fun verify(): CaptureJson {
        val before = cachedFonts(context)
        val lease = fonts.chapterLease(chapter()) { path ->
            faces.firstOrNull { it.file.name == path }?.let { EpubFont(path, "font/otf", it.file.readBytes()) }
        }
        val reports = try {
            styles.map { (weight, style) -> styleReport(lease.resolve, weight, style) }
        } finally {
            lease.close()
            fonts.close()
        }
        val released = (cachedFonts(context) - before).isEmpty()
        val status = when {
            reports.any { it["distinguishableCandidates"] == 0 } -> "inconclusive"
            released && reports.all { it["passed"] == true } -> "passed"
            else -> "failed"
        }
        return mapOf("status" to status,
            "via" to "androidReaderFontPlatform → BookFonts.chapterLease → Compose resolver → TextRunShaper",
            "declaredFamilies" to listOf("builtin_song"), "fontWeightAdjustment" to adjustment,
            "candidateText" to candidates, "styles" to reports, "releaseCheck" to if (released) "passed" else "failed")
    }

    private fun chapter(): StyledChapter = StyledChapter(
        StyledElement("body", emptyMap(), CssStyle(), styles.map { (weight, style) ->
            StyledElement("span", emptyMap(), CssStyle(fontWeight = weight.weight, italic = style == FontStyle.Italic), emptyList())
        }),
        faces.map { CssFontFace(it.family, listOf(CssFontSource.Resource(it.file.name)), it.weight.weight..it.weight.weight) },
    )

    private fun styleReport(resolve: (List<String>) -> FontFamily?, weight: FontWeight, style: FontStyle): CaptureJson {
        val references = listOf("serif" to FontFamily.Serif, "sans-serif" to FontFamily.SansSerif).associate { (name, family) ->
            val typeface = resolver.resolve(family, weight, style, FontSynthesis.None).value as Typeface
            name to candidates.associateWith { glyphs(typeface, it) }
        }
        val selected = candidates.filter { text ->
            val serif = references.getValue("serif").getValue(text)
            val sans = references.getValue("sans-serif").getValue(text)
            serif.isValid() && sans.isValid() && serif != sans
        }
        val checks = references.map { (generic, samples) ->
            val family = checkNotNull(resolve(listOf("builtin_song", generic))) { "正式 BookFonts 未解析单书内族" }
            val typeface = resolver.resolve(family, weight, style, FontSynthesis.None).value as Typeface
            genericReport(typeface, samples, selected, ProductionFontRequest(listOf("builtin_song", generic), weight, style))
        }
        return mapOf("requestedWeight" to weight.weight, "requestedStyle" to if (style == FontStyle.Italic) "italic" else "normal",
            "distinguishableCandidates" to selected.size, "selectedText" to selected,
            "references" to references.mapValues { (_, samples) -> samples.mapValues { (_, glyphs) -> glyphs.map(ProbeGlyph::record) } },
            "checks" to checks, "passed" to (selected.isNotEmpty() && checks.all { it["passed"] == true }))
    }

    private fun genericReport(
        typeface: Typeface, samples: Map<String, List<ProbeGlyph>>, selected: List<String>, request: ProductionFontRequest,
    ): CaptureJson {
        val primary = glyphs(typeface, "甲")
        val primaryPassed = primary.isValid() && primary.all { it.sha256 in sourceDigests }
        val checks = selected.map { text ->
            val actual = glyphs(typeface, text)
            mapOf("text" to text, "actual" to actual.map(ProbeGlyph::record),
                "expected" to samples.getValue(text).map(ProbeGlyph::record), "passed" to (actual == samples.getValue(text)))
        }
        val stylePassed = typeface.weight == (request.weight.weight + adjustment).coerceIn(1, 1000) &&
            typeface.isItalic == (request.style == FontStyle.Italic)
        return mapOf("generic" to request.names.last(), "typefaceWeight" to typeface.weight, "typefaceItalic" to typeface.isItalic,
            "primaryGlyphs" to primary.map(ProbeGlyph::record), "primaryPassed" to primaryPassed,
            "stylePassed" to stylePassed, "glyphChecks" to checks,
            "passed" to (primaryPassed && stylePassed && checks.all { it["passed"] == true }))
    }

    private fun glyphs(typeface: Typeface, text: String): List<ProbeGlyph> {
        val paint = Paint().apply { this.typeface = typeface; textSize = 18f }
        val shaped = TextRunShaper.shapeTextRun(text, 0, text.length, 0, text.length, 0f, 0f, false, paint)
        return (0 until shaped.glyphCount()).map { index ->
            val font = shaped.getFont(index)
            ProbeGlyph(shaped.getGlyphId(index), font.file?.let { digests.getOrPut(it) { it.sha256() } },
                font.ttcIndex, font.style.weight, font.style.slant)
        }
    }
}

private data class ProbeGlyph(val id: Int, val sha256: String?, val ttcIndex: Int, val weight: Int, val slant: Int) {
    fun record(): CaptureJson = mapOf("id" to id, "sha256" to sha256, "ttcIndex" to ttcIndex,
        "weight" to weight, "slant" to slant)
}

private fun List<ProbeGlyph>.isValid(): Boolean = isNotEmpty() && all { it.id != 0 && it.sha256 != null }

private fun cachedFonts(context: Context): Set<File> = context.cacheDir.listFiles().orEmpty()
    .filter { it.name.startsWith("reader-font-") && it.extension == "sfnt" }.toSet()
