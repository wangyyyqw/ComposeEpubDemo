package dev.composeepub.demo.capture

import android.annotation.TargetApi
import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.text.TextRunShaper
import android.os.Build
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

/** 只消费正式客户端工厂与 BookFonts，不另建 native 字体链。 */
internal fun productionBookFontsProbe(context: Context, faces: List<CaptureFace>): CaptureJson =
    if (Build.VERSION.SDK_INT >= 31) ProductionBookFontsProbe(context, faces).verify() else mapOf(
        "status" to "unsupported", "minimumSdk" to 31,
        "reason" to "最终字形文件检查需要 API 31，低版本不能据此报告正式字体链通过",
    )

@TargetApi(31)
private class ProductionBookFontsProbe(private val context: Context, private val faces: List<CaptureFace>) {
    private val platform = androidReaderFontPlatform(context)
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
                "variableFonts" to "not-tested-no-variable-asset", "releaseCheck" to "passed")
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

private fun cachedFonts(context: Context): Set<File> = context.cacheDir.listFiles().orEmpty()
    .filter { it.name.startsWith("reader-font-") && it.extension == "sfnt" }.toSet()
