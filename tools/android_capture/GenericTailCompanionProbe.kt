package dev.composeepub.demo.capture

import android.annotation.TargetApi
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.fonts.Font as NativeFont
import android.graphics.fonts.FontFamily as NativeFamily
import android.graphics.fonts.FontStyle as NativeStyle
import android.graphics.fonts.FontVariationAxis
import android.graphics.text.TextRunShaper
import android.os.Build
import android.os.LocaleList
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

/** 独立诊断系统尾族的选字机制，不替代 ProductionBookFontsProbe 的原验收。 */
internal fun genericTailCompanionProbe(context: Context, faces: List<CaptureFace>): CaptureJson =
    if (Build.VERSION.SDK_INT >= 31) GenericTailCompanionProbe(context, faces.filter { it.family == "builtin_song" }).record()
    else mapOf("status" to "unsupported", "diagnosticOnly" to true, "minimumSdk" to 31,
        "reason" to "实际 Font 的观测依赖 API 31；不能据此宣称低版本字形通过")

@TargetApi(31)
private class GenericTailCompanionProbe(private val context: Context, private val faces: List<CaptureFace>) {
    private val platform = androidReaderFontPlatform(context, useBundledFonts = true)
    private val resolver = platform.createResolver()
    private val fonts = BookFonts(platform.buildChain) { platform.load(it, resolver) }
    private val digests = mutableMapOf<File, String>()
    private val fontRecords = mutableMapOf<NativeFont, CaptureJson>()
    private val sourceDigests = faces.map { it.file.sha256() }.toSet()
    private val candidates = listOf("é", "ñ", "ø", "æ", "ß", "Ω", "Ж", "€", "−", "∑")
    private val styles = listOf(400, 523, 700).flatMap { weight ->
        listOf(FontStyle.Normal, FontStyle.Italic).map { FontWeight(weight) to it }
    }
    private val adjustment = context.resources.configuration.fontWeightAdjustment.takeUnless {
        it == Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED
    } ?: 0

    fun record(): CaptureJson {
        val before = cachedFiles()
        val captureDefault = LocaleList.getDefault()
        val reports = matrix(captureDefault)
        val remaining = cachedFiles() - before
        return mapOf("status" to if (remaining.isEmpty()) "recorded" else "release-failed", "diagnosticOnly" to true,
            "replacesProductionAcceptance" to false, "fontWeightAdjustment" to adjustment,
            "localeSnapshots" to localeSnapshots(captureDefault), "candidateText" to candidates,
            "pathsMeaning" to mapOf("G" to "直接独立 generic", "C" to "直接 native custom 链",
                "Q" to "正式 chapterLease 与 Compose", "P" to "本行唯一实际 Font 升为 custom 尾族的机制正对照"),
            "matrixRows" to reports.size, "rows" to reports,
            "glyphComparisonIdentity" to listOf("id", "sha256", "ttcIndex", "weight", "slant", "axes", "fontLocales"),
            "promotedFontUniqueness" to "十个候选全部有效且实际 Font.equals 唯一；不代表完整命名族",
            "releaseCheck" to if (remaining.isEmpty()) "passed" else "failed",
            "beforeCacheFileCount" to before.size, "remainingFiles" to remaining.map(File::getAbsolutePath))
    }

    private fun localeSnapshots(captureDefault: LocaleList): CaptureJson {
        // onStart 已覆盖进程默认语言；只称采集默认，资源列表也仅为当前只读快照。
        return mapOf("captureDefault" to captureDefault.toLanguageTags(),
            "contextResources" to context.resources.configuration.locales.toLanguageTags(),
            "systemResources" to Resources.getSystem().configuration.locales.toLanguageTags(),
            "defaultMeaning" to "采集入口覆盖后的进程默认；不是覆盖前的真实系统默认")
    }

    private fun matrix(captureDefault: LocaleList): List<CaptureJson> {
        val locales = listOf("capture-default" to captureDefault,
            "zh-Hans-CN" to LocaleList.forLanguageTags("zh-Hans-CN"), "en-US" to LocaleList.forLanguageTags("en-US"))
        return try {
            val lease = fonts.chapterLease(chapter()) { path ->
                faces.firstOrNull { it.file.name == path }?.let { EpubFont(path, "font/otf", it.file.readBytes()) }
            }
            try {
                val bookFamily = bookFamily()
                locales.flatMap { (label, locale) -> styles.flatMap { (weight, style) ->
                    listOf("serif", "sans-serif").map { generic ->
                        row(lease.resolve, bookFamily, CompanionRequest(label, locale, generic, weight, style))
                    }
                } }
            } finally {
                lease.close()
            }
        } finally {
            fonts.close()
        }
    }

    private fun chapter(): StyledChapter = StyledChapter(
        StyledElement("body", emptyMap(), CssStyle(), styles.map { (weight, style) ->
            StyledElement("span", emptyMap(), CssStyle(fontWeight = weight.weight, italic = style == FontStyle.Italic), emptyList())
        }),
        faces.map { CssFontFace(it.family, listOf(CssFontSource.Resource(it.file.name)), it.weight.weight..it.weight.weight) },
    )

    private fun bookFamily(): NativeFamily {
        // 与正式静态 face 路径相同：声明顺序逆序入族；adjustment 的 wght 轴基值为 400。
        val native = faces.asReversed().map { face ->
            NativeFont.Builder(face.file).setWeight(face.weight.weight).setSlant(NativeStyle.FONT_SLANT_UPRIGHT)
                .setFontVariationSettings(if (adjustment == 0) emptyArray() else arrayOf(
                    FontVariationAxis("wght", (400 + adjustment).coerceIn(1, 1000).toFloat()),
                )).build()
        }
        return NativeFamily.Builder(native.first()).apply { native.drop(1).forEach(::addFont) }.build()
    }

    private fun row(resolve: (List<String>) -> FontFamily?, bookFamily: NativeFamily, request: CompanionRequest): CaptureJson {
        val effectiveWeight = (request.weight.weight + adjustment).coerceIn(1, 1000)
        val generic = shape(Typeface.create(Typeface.create(request.generic, Typeface.NORMAL),
            effectiveWeight, request.style == FontStyle.Italic), request.locales)
        val direct = shape(custom(bookFamily, request), request.locales)
        val family = checkNotNull(resolve(listOf("builtin_song", request.generic))) { "正式 BookFonts 未解析诊断字体链" }
        // Q 交原请求给正式 resolver，由其拦截器加一次 adjustment；G/C/P 用已调整的值。
        val production = shape(resolver.resolve(family, request.weight, request.style, FontSynthesis.None).value as Typeface, request.locales)
        val samples = candidates.map { generic.glyphs.getValue(it) }
        val uniqueFonts = samples.flatten().map(CompanionGlyph::font).distinct()
        val eligible = samples.all { it.valid() } && uniqueFonts.size == 1
        val promoted = if (eligible) shape(custom(bookFamily, request, uniqueFonts.single()), request.locales) else null
        return mapOf("localeLabel" to request.localeLabel, "textLocales" to request.locales.toLanguageTags(),
            "generic" to request.generic, "requestedWeight" to request.weight.weight,
            "requestedStyle" to if (request.style == FontStyle.Italic) "italic" else "normal", "effectiveWeight" to effectiveWeight,
            "paths" to mapOf("G" to pathRecord(generic), "C" to pathRecord(direct), "Q" to pathRecord(production),
                "P" to promoted?.let(::pathRecord)),
            "promotion" to mapOf("status" to if (eligible) "recorded" else "inconclusive", "uniqueFontCount" to uniqueFonts.size,
                "reason" to if (eligible) "仅提升本行十个候选实际共同使用的 Font，不推断整个系统族"
                    else "候选存在无效字形或实际 Font 不唯一，未构建 P",
                "actualFonts" to uniqueFonts.map(::fontRecord)),
            "comparisons" to candidates.map { text ->
                mapOf("text" to text, "C_equals_G" to equalGlyphs(direct, generic, text),
                    "Q_equals_C" to equalGlyphs(production, direct, text), "Q_equals_G" to equalGlyphs(production, generic, text),
                    "P_equals_G" to promoted?.let { equalGlyphs(it, generic, text) })
            })
    }

    private fun custom(bookFamily: NativeFamily, request: CompanionRequest, promoted: NativeFont? = null): Typeface =
        Typeface.CustomFallbackBuilder(bookFamily).apply {
            promoted?.let { addCustomFallback(NativeFamily.Builder(it).build()) }
            setSystemFallback(request.generic)
            setStyle(NativeStyle((request.weight.weight + adjustment).coerceIn(1, 1000),
                if (request.style == FontStyle.Italic) NativeStyle.FONT_SLANT_ITALIC else NativeStyle.FONT_SLANT_UPRIGHT))
        }.build()

    private fun shape(typeface: Typeface, locales: LocaleList): CompanionPath {
        val paint = Paint().apply {
            flags = 0
            this.typeface = typeface
            textLocales = locales
            textSize = 18f
            textScaleX = 1f
            textSkewX = 0f
            textAlign = Paint.Align.LEFT
            letterSpacing = 0f
            wordSpacing = 0f
            fontFeatureSettings = null
            fontVariationSettings = null
            hinting = Paint.HINTING_ON
        }
        val glyphs = (candidates + "甲").associateWith { text ->
            val shaped = TextRunShaper.shapeTextRun(text, 0, text.length, 0, text.length, 0f, 0f, false, paint)
            (0 until shaped.glyphCount()).map { index ->
                val font = shaped.getFont(index)
                CompanionGlyph(shaped.getGlyphId(index), font, fontRecord(font))
            }
        }
        return CompanionPath(typeface, mapOf("textLocales" to paint.textLocales.toLanguageTags(), "flags" to paint.flags,
            "textSize" to paint.textSize, "textScaleX" to paint.textScaleX, "textSkewX" to paint.textSkewX,
            "textAlign" to paint.textAlign.name,
            "letterSpacing" to paint.letterSpacing, "wordSpacing" to paint.wordSpacing, "fontFeatureSettings" to paint.fontFeatureSettings,
            "fontVariationSettings" to paint.fontVariationSettings, "hinting" to paint.hinting,
            "isRtl" to false, "offsetX" to 0f, "offsetY" to 0f, "context" to "每个样本完整字符串",
            "typeface" to typefaceRecord(checkNotNull(paint.typeface))), glyphs)
    }

    private fun fontRecord(font: NativeFont): CaptureJson = fontRecords.getOrPut(font) {
        mapOf("file" to font.file?.absolutePath, "sha256" to font.file?.let { digests.getOrPut(it) { it.sha256() } },
            "sourceIdentifier" to font.sourceIdentifier, "ttcIndex" to font.ttcIndex,
            "weight" to font.style.weight, "slant" to font.style.slant,
            "axes" to font.axes.orEmpty().sortedBy { it.tag }.map { mapOf("tag" to it.tag, "value" to it.styleValue) },
            "fontLocales" to font.localeList.toLanguageTags(), "fontEqualsHash" to font.hashCode())
    }

    private fun pathRecord(path: CompanionPath): CaptureJson {
        val primary = path.glyphs.getValue("甲")
        return mapOf("status" to "recorded", "typeface" to typefaceRecord(path.typeface), "paint" to path.paint,
            "primaryText" to "甲", "primaryUsesBookFont" to (primary.valid() && primary.all { it.identity["sha256"] in sourceDigests }),
            "primaryGlyphs" to primary.map(CompanionGlyph::record),
            "samples" to candidates.map { text -> mapOf("text" to text, "valid" to path.glyphs.getValue(text).valid(),
                "glyphs" to path.glyphs.getValue(text).map(CompanionGlyph::record)) })
    }

    private fun cachedFiles(): Set<File> = context.cacheDir.listFiles().orEmpty()
        .filter { it.name.startsWith("reader-font-") && it.extension == "sfnt" }.toSet()
}

private class CompanionRequest(
    val localeLabel: String,
    val locales: LocaleList,
    val generic: String,
    val weight: FontWeight,
    val style: FontStyle,
)

private class CompanionPath(val typeface: Typeface, val paint: CaptureJson, val glyphs: Map<String, List<CompanionGlyph>>)

private class CompanionGlyph(val id: Int, val font: NativeFont, val identity: CaptureJson) {
    // 路径和 sourceIdentifier 仅取证；按内容比较，避免正式缓存临时路径造成假差异。
    val signature = listOf(id, identity["sha256"], identity["ttcIndex"], identity["weight"], identity["slant"],
        identity["axes"], identity["fontLocales"])

    fun record(): CaptureJson = mapOf("id" to id, "font" to identity)
}

private fun List<CompanionGlyph>.valid(): Boolean = isNotEmpty() && all { it.id != 0 && it.identity["sha256"] != null }

private fun equalGlyphs(first: CompanionPath, second: CompanionPath, text: String): Boolean {
    val a = first.glyphs.getValue(text)
    val b = second.glyphs.getValue(text)
    return a.valid() && b.valid() && a.map(CompanionGlyph::signature) == b.map(CompanionGlyph::signature)
}

private fun typefaceRecord(typeface: Typeface): CaptureJson = mapOf("objectIdentity" to System.identityHashCode(typeface),
    "valueHash" to typeface.hashCode(), "weight" to typeface.weight, "italic" to typeface.isItalic, "style" to typeface.style)
