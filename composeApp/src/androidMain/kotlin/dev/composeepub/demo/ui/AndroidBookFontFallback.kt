@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package dev.composeepub.demo.ui

import android.annotation.TargetApi
import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.fonts.Font as NativeFont
import android.graphics.fonts.FontFamily as NativeFamily
import android.graphics.fonts.FontStyle as NativeStyle
import android.graphics.fonts.FontVariationAxis
import android.os.Build
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import java.io.File
import kotlinx.coroutines.CancellationException

/** 单族无尾部 generic 时沿用 Compose 文件加载器，其余有序回退请求读取 native 字体。 */
@TargetApi(29)
internal class AndroidBookFont(private val file: File, request: BookFontRequest) :
    AndroidFont(FontLoadingStrategy.Blocking, Loader, request.variations) {
    override val weight = request.weight
    override val style = request.style
    private val delegate = Font(file, weight, style, variationSettings) as AndroidFont

    fun native(density: Density, adjustment: Int): NativeFont = NativeFont.Builder(file)
        .setWeight(weight.weight)
        .setSlant(style.nativeSlant())
        .setFontVariationSettings(variationSettings.nativeAxes(density, adjustment))
        .build()

    private object Loader : AndroidFont.TypefaceLoader {
        override fun loadBlocking(context: Context, font: AndroidFont): Typeface? {
            val delegate = (font as AndroidBookFont).delegate
            return delegate.typefaceLoader.loadBlocking(context, delegate)
        }

        override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface? = loadBlocking(context, font)
    }
}

@TargetApi(29)
internal fun androidBookFontChainBuilder(context: Context): BookFontChainBuilder = { chain ->
    buildAndroidBookFontChain(context, chain)
}

@TargetApi(29)
private fun buildAndroidBookFontChain(context: Context, chain: BookFontChain): FontFamily? {
    if (chain.families.size > Typeface.CustomFallbackBuilder.getMaxCustomFallbackCount()) return null
    val adjustment = fontWeightAdjustment(context)
    val density = Density(context)
    return try {
        val families = chain.families.map { faces ->
            val fonts = faces.map { (it as? AndroidBookFont)?.native(density, adjustment) ?: return null }
            NativeFamily.Builder(fonts.first()).apply { fonts.drop(1).forEach(::addFont) }.build()
        }
        val fallback = if (chain.systemFallback == "system-ui") "sans-serif" else chain.systemFallback
        val styles = chain.styles.map { (weight, style) ->
            FontWeight((weight.weight + adjustment).coerceIn(1, 1000)) to style
        }.distinct()
        FontFamily(styles.map { (weight, style) -> OrderedBookFont(families, fallback, weight, style) })
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        // 不截断、重排或 flatten；native 无法表达时保留首个可解析族。
        null
    }
}

@TargetApi(29)
private class OrderedBookFont(
    families: List<NativeFamily>,
    systemFallback: String?,
    override val weight: FontWeight,
    override val style: FontStyle,
) : AndroidFont(FontLoadingStrategy.Blocking, Loader, FontVariation.Settings()) {
    val typeface: Typeface = Typeface.CustomFallbackBuilder(families.first()).apply {
        families.drop(1).forEach(::addCustomFallback)
        systemFallback?.let(::setSystemFallback)
        setStyle(NativeStyle(weight.weight, style.nativeSlant()))
    }.build()

    private object Loader : AndroidFont.TypefaceLoader {
        override fun loadBlocking(context: Context, font: AndroidFont): Typeface = (font as OrderedBookFont).typeface
        override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface = loadBlocking(context, font)
    }
}

@TargetApi(29)
private fun FontStyle.nativeSlant(): Int =
    if (this == FontStyle.Italic) NativeStyle.FONT_SLANT_ITALIC else NativeStyle.FONT_SLANT_UPRIGHT

@TargetApi(29)
private fun FontVariation.Settings.nativeAxes(density: Density, adjustment: Int): Array<FontVariationAxis> {
    val axes = settings.associate { it.axisName to it.toVariationValue(density) }.toMutableMap()
    // 与 Compose 文件字体一致，辅助功能字重同时作用于已有 wght 轴或默认 400 轴。
    if (adjustment != 0) axes["wght"] = ((axes["wght"] ?: 400f) + adjustment).coerceIn(1f, 1000f)
    return axes.map { (name, value) -> FontVariationAxis(name, value) }.toTypedArray()
}

private fun fontWeightAdjustment(context: Context): Int = if (Build.VERSION.SDK_INT >= 31) {
    context.resources.configuration.fontWeightAdjustment.takeUnless {
        it == Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED
    } ?: 0
} else 0
