@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package dev.composeepub.demo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.AsyncTypefaceCache
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontFamilyResolverImpl
import androidx.compose.ui.text.font.FontListFontFamilyTypefaceAdapter
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.SkiaFontLoader
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.text.platform.FontCache
import androidx.compose.ui.text.platform.FontLoadResult
import androidx.compose.ui.text.platform.PlatformFont
import dev.composeepub.demo.layout.composeFamily
import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr

/** 组链与排版必须共用同一 Skia 字体集合，避免别名落回另一个 resolver 的系统字体。 */
internal fun desktopReaderFontPlatform(applicationFonts: ApplicationFontSupply? = null): ReaderFontPlatform {
    val backend = DesktopBookFontBackend()
    return ReaderFontPlatform({ backend.resolver }, backend::buildChain, applicationFonts, backend::loadFont)
}

@Composable
internal actual fun rememberReaderFontPlatform(): ReaderFontPlatform = remember { desktopReaderFontPlatform() }

/** Compose 1.9.3 的文件族只选一个 face；在平台边界为每个实际样式缓存完整 Skia 别名链。 */
private class DesktopBookFontBackend {
    private val fonts = FontCache()
    private val loader = SkiaFontLoader(fonts)
    private val typefaces = AsyncTypefaceCache()
    val resolver: FontFamily.Resolver = FontFamilyResolverImpl(
        loader, fontListFontFamilyTypefaceAdapter = FontListFontFamilyTypefaceAdapter(typefaces),
    )

    fun loadFont(request: BookFontRequest): LoadedBookFont {
        // Compose 文件加载器会把解码失败替成系统字体；先验证真实字节，src 才能继续尝试下一来源。
        Data.makeFromBytes(request.bytes).use { data ->
            checkNotNull(FontMgr.default.makeFromData(data)) { "Skia 无法解码书内字体" }.close()
        }
        return request.inMemory(::Font)
    }

    fun buildChain(chain: BookFontChain): FontFamily? {
        val faces = chain.styles.map { (weight, style) ->
            val selected = chain.facesFor(weight, style).flatMap { font ->
                if (font is LocalBookFont) {
                    if (font.selection.alias == "builtin_hei") listOf(fonts.loadPlatformTypes(FontFamily.SansSerif, weight, style))
                    else BookFontChain(listOf(font.fonts), null, emptySet()).facesFor(weight, style)
                        .map { fonts.load(it as PlatformFont) }
                } else listOf(fonts.load(font as PlatformFont))
            }
            val tail = chain.systemFallback?.let { fonts.loadPlatformTypes(listOf(it).composeFamily(), weight, style) }
            val aliases = (selected + listOfNotNull(tail)).flatMap { it.aliases }.distinct()
            if (aliases.isEmpty()) return chain.reject("桌面字体链没有可注册的字体来源")
            val face = DesktopChainFont(weight, style)
            // 原生集合本就保留已注册字体到 resolver 释放；链也随该 resolver 存活，不能被 16 项 LRU 淘汰成首族。
            typefaces.put(face, loader, FontLoadResult(selected.firstOrNull()?.typeface ?: tail?.typeface, aliases), forever = true)
            face
        }
        return faces.takeIf { it.isNotEmpty() }?.let(::FontFamily)
    }
}

/** 每条链独立身份，防止相同主字体、不同回退顺序相互污染 Compose 字体缓存。 */
private class DesktopChainFont(override val weight: FontWeight, override val style: FontStyle) : Font
