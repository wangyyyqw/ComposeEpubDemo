@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package dev.composeepub.demo.capture

import android.annotation.TargetApi
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.fonts.Font as NativeFont
import android.graphics.fonts.FontFamily as NativeFamily
import android.graphics.fonts.FontStyle as NativeStyle
import android.graphics.text.TextRunShaper
import android.os.Build
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

@TargetApi(29)
internal class NativeCaptureFonts(private val faces: List<CaptureFace>) {
    private val nativeFamilies = faces.groupBy(CaptureFace::family).mapValues { (_, faces) ->
        val fonts = faces.map { NativeFont.Builder(it.file).setWeight(it.weight.weight).setSlant(NativeStyle.FONT_SLANT_UPRIGHT).build() }
        NativeFamily.Builder(fonts.first()).apply { fonts.drop(1).forEach(::addFont) }.build()
    }
    private val resolved = mutableMapOf<List<String>, FontFamily>()

    fun family(chain: List<String>): FontFamily = resolved.getOrPut(chain.toList()) {
        val families = chain.map(nativeFamilies::getValue)
        FontFamily((100..900 step 100).flatMap { weight ->
            listOf(FontStyle.Normal, FontStyle.Italic).map { style -> OrderedFont(families, FontWeight(weight), style) }
        })
    }

    fun diagnostics(resolver: FontFamily.Resolver): CaptureJson = mapOf(
        "mode" to "android-custom-fallback", "orderedFallback" to true, "systemFallback" to "sans-serif",
        "descriptorWeights" to (100..900 step 100).toList(), "descriptorStyles" to listOf("normal", "italic"),
        "assetStyles" to listOf("normal"), "italicHandling" to "使用正体资产，由 native 进行样式匹配/合成",
        "nativeFamilies" to nativeFamilies.map { (name, family) ->
            mapOf("family" to name, "faces" to (0 until family.size).map { index ->
                val font = family.getFont(index)
                mapOf("file" to font.file?.name, "weight" to font.style.weight, "slant" to font.style.slant)
            })
        },
        "glyphProbe" to if (Build.VERSION.SDK_INT >= 31) glyphProbe(resolver) else mapOf(
            "status" to "unsupported", "minimumSdk" to 31,
            "reason" to "API 29–30 已建立 native 链，但无法使用 TextRunShaper 报告最终字形字体",
        ),
    )

    @TargetApi(31)
    private fun glyphProbe(resolver: FontFamily.Resolver): CaptureJson {
        val chain = listOf("builtin_song", "builtin_hei")
        val samples = listOf("甲" to "builtin_song", "炷" to "builtin_hei")
        val checks = listOf(FontWeight.Normal, FontWeight.Bold).flatMap { weight ->
            listOf(FontStyle.Normal, FontStyle.Italic).flatMap { style ->
                val typeface = resolver.resolve(family(chain), weight, style, FontSynthesis.None).value as Typeface
                check(typeface.weight == weight.weight && typeface.isItalic == (style == FontStyle.Italic)) {
                    "native 字体描述符丢失字重/样式：$weight/$style"
                }
                samples.map { (text, selected) -> checkGlyph(typeface, text, selected, weight, style) }
            }
        }
        return mapOf("status" to "passed", "via" to "Compose FontFamily.Resolver → TextRunShaper", "checks" to checks)
    }

    @TargetApi(31)
    private fun checkGlyph(typeface: Typeface, text: String, selected: String, weight: FontWeight, style: FontStyle): CaptureJson {
        val paint = Paint().apply { this.typeface = typeface; textSize = 18f }
        val glyphs = TextRunShaper.shapeTextRun(text, 0, text.length, 0, text.length, 0f, 0f, false, paint)
        val expected = faces.single { it.family == selected && it.weight == weight }.file.canonicalFile
        check(glyphs.glyphCount() > 0) { "native 回退未生成字形：$text" }
        val actual = (0 until glyphs.glyphCount()).map { index ->
            val font = glyphs.getFont(index)
            check(glyphs.getGlyphId(index) != 0 && font.file?.canonicalFile == expected && font.style.weight == weight.weight) {
                "native 回退实际选择 ${font.file}/${font.style}，预期 $expected：$text/$weight/$style"
            }
            mapOf("id" to glyphs.getGlyphId(index), "file" to font.file?.name, "weight" to font.style.weight, "slant" to font.style.slant)
        }
        return mapOf("text" to text, "requestedWeight" to weight.weight, "requestedStyle" to if (style == FontStyle.Italic) "italic" else "normal",
            "expectedFamily" to selected, "typefaceWeight" to typeface.weight, "typefaceItalic" to typeface.isItalic, "glyphs" to actual)
    }
}

@TargetApi(29)
private class OrderedFont(
    private val families: List<NativeFamily>,
    override val weight: FontWeight,
    override val style: FontStyle,
) : AndroidFont(FontLoadingStrategy.Blocking, Loader, FontVariation.Settings()) {
    val typeface: Typeface by lazy {
        Typeface.CustomFallbackBuilder(families.first()).apply {
            families.drop(1).forEach(::addCustomFallback)
            setSystemFallback("sans-serif")
            setStyle(NativeStyle(weight.weight, if (style == FontStyle.Italic) NativeStyle.FONT_SLANT_ITALIC else NativeStyle.FONT_SLANT_UPRIGHT))
        }.build()
    }

    private object Loader : AndroidFont.TypefaceLoader {
        override fun loadBlocking(context: Context, font: AndroidFont): Typeface = (font as OrderedFont).typeface
        override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface = loadBlocking(context, font)
    }
}
