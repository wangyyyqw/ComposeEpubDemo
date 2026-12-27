@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package dev.composeepub.demo.ui

import android.annotation.TargetApi
import android.content.Context
import android.content.res.AssetManager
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
internal class AndroidBookFont private constructor(
    request: BookFontRequest, private val delegate: AndroidFont, private val builder: () -> NativeFont.Builder,
) : AndroidFont(FontLoadingStrategy.Blocking, Loader, request.variations) {
    constructor(file: File, request: BookFontRequest) : this(request,
        Font(file, request.weight, request.style, request.variations) as AndroidFont, { NativeFont.Builder(file) })

    constructor(assets: AssetManager, path: String, request: BookFontRequest) : this(request,
        Font(path, assets, request.weight, request.style, request.variations) as AndroidFont,
        { NativeFont.Builder(assets, path) })

    override val weight = request.weight
    override val style = request.style

    private val fixed by lazy { nativeBuilder().build() }

    private fun nativeBuilder() = builder().setWeight(weight.weight).setSlant(style.nativeSlant())

    fun native(density: Density, adjustment: Int): NativeFont {
        if (adjustment == 0 && variationSettings.settings.isEmpty()) return fixed
        return nativeBuilder().setFontVariationSettings(variationSettings.nativeAxes(density, adjustment)).build()
    }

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
    if (chain.families.any { family -> family.any { it is LocalBookFont } }) return buildAndroidLocalBookFontChain(context, chain)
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
private fun buildAndroidLocalBookFontChain(context: Context, chain: BookFontChain): FontFamily? {
    val adjustment = fontWeightAdjustment(context)
    val density = Density(context)
    return try {
        buildAndroidLocalBookFontChain(chain, adjustment) { plan, weight, style ->
            val families = plan.families.map { faces ->
                val fonts = faces.map {
                    (it as? AndroidBookFont)?.native(density, adjustment)
                        ?: error("local 链中存在不能转成 native 文件 face 的字体")
                }
                NativeFamily.Builder(fonts.first()).apply { fonts.drop(1).forEach(::addFont) }.build()
            }
            require(families.size <= Typeface.CustomFallbackBuilder.getMaxCustomFallbackCount()) { "local 链超过 Android native 回退族数量上限" }
            OrderedBookFont(families, plan.systemFallback, weight, style)
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        chain.reject("Android native 拒绝混合 local/文件字体链")
    }
}

/** 生产路径与 host 回归共用逐请求构造，仅以回调替换 native 对象创建。 */
internal fun buildAndroidLocalBookFontChain(
    chain: BookFontChain, adjustment: Int,
    createFont: (AndroidLocalFontChain, FontWeight, FontStyle) -> Font,
): FontFamily = FontFamily(chain.styles.map { (weight, style) ->
    val plan = androidLocalFontChain(chain, weight, style)
    val adjusted = FontWeight((weight.weight + adjustment).coerceIn(1, 1000))
    try {
        createFont(plan, adjusted, style).also { plan.limitation?.let { chain.degrade(weight, style, it) } }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        // 晚于来源选择的 native 拒绝只降级本变体，不能回读 src 或撤掉其余变体。
        chain.degrade(weight, style, "Android native 拒绝本变体；实际降级为系统 sans，未计为冻结等价")
        createFont(AndroidLocalFontChain(emptyList(), "sans-serif"), adjusted, style)
    }
})

internal class AndroidLocalFontChain(
    val families: List<List<Font>>, val systemFallback: String?, val limitation: String? = null,
)

/** 先完成可验证的保序选择，再触及 Android native 对象；系统族仅能位于尾部。 */
internal fun androidLocalFontChain(chain: BookFontChain, weight: FontWeight, style: FontStyle): AndroidLocalFontChain {
    val selected = chain.facesFor(weight, style)
    val systemIndex = selected.indexOfFirst { it is LocalBookFont && it.selection.alias == "builtin_hei" }
    val afterSystem = if (systemIndex < 0) emptyList() else selected.drop(systemIndex + 1).filterNot {
        it is LocalBookFont && it.selection.alias == "builtin_hei"
    }
    val conflictingTail = systemIndex >= 0 && chain.systemFallback != null && chain.systemFallback !in setOf("sans-serif", "system-ui")
    val fallback = if (systemIndex >= 0 || chain.systemFallback == "system-ui") "sans-serif" else chain.systemFallback
    val prefix = if (systemIndex >= 0) selected.take(systemIndex) else selected
    val families = prefix.map { face ->
        if (face is LocalBookFont) face.fonts else listOf(face)
    }
    val limitation = if (afterSystem.isNotEmpty() || conflictingTail) {
        "Android 系统 sans 只能作为尾链；实际保留${families.size}个前置文件族及 sans，" +
            "舍弃${afterSystem.size}个后续文件族" + (if (conflictingTail) "及不同系统尾链 ${chain.systemFallback}" else "") + "，未计为冻结等价"
    } else null
    return AndroidLocalFontChain(families, fallback, limitation)
}

@TargetApi(29)
private class OrderedBookFont(
    families: List<NativeFamily>,
    systemFallback: String?,
    override val weight: FontWeight,
    override val style: FontStyle,
) : AndroidFont(FontLoadingStrategy.Blocking, Loader, FontVariation.Settings()) {
    val typeface: Typeface = if (families.isEmpty()) Typeface.create(Typeface.create(systemFallback, Typeface.NORMAL), weight.weight, style == FontStyle.Italic)
    else Typeface.CustomFallbackBuilder(families.first()).apply {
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

internal fun fontWeightAdjustment(context: Context): Int = if (Build.VERSION.SDK_INT >= 31) {
    context.resources.configuration.fontWeightAdjustment.takeUnless {
        it == Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED
    } ?: 0
} else 0
