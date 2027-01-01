@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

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
import androidx.compose.ui.text.platform.SystemFont
import androidx.compose.ui.text.platform.Typeface
import dev.composeepub.demo.layout.composeFamily
import java.io.ByteArrayOutputStream
import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontSlant
import org.jetbrains.skia.FontVariation
import org.jetbrains.skia.FontWidth

/** 组链与排版必须共用同一 Skia 字体集合，避免别名落回另一个 resolver 的系统字体。 */
internal fun desktopReaderFontPlatform(applicationFonts: ApplicationFontSupply? = null): ReaderFontPlatform {
    val backend = DesktopBookFontBackend()
    return ReaderFontPlatform(
        { backend.resolver }, backend::buildChain, applicationFonts, backend::systemFont,
        backend::loadBundledFont, backend::loadFont,
    )
}

@Composable
actual fun rememberReaderFontPlatform(useBundledFonts: Boolean): ReaderFontPlatform = remember(useBundledFonts) {
    val supply = if (useBundledFonts && System.getProperty("os.name").startsWith("Mac", ignoreCase = true)) desktopApplicationFontSupply() else null
    desktopReaderFontPlatform(supply)
}

/** 构建任务按固定清单打包；运行时继续校验许可和实际请求到的字节身份。 */
internal fun desktopApplicationFontSupply(
    loader: ClassLoader = DesktopBookFontBackend::class.java.classLoader,
): ApplicationFontSupply {
    fun read(path: String) = loader.getResourceAsStream("reader-fonts/$path")?.use { input ->
        // available 只估算初始容量。资源流读到末尾后，恰好填满时直接交出缓冲区。
        val output = object : ByteArrayOutputStream(input.available()) {
            fun finish() = if (count == buf.size) buf else toByteArray()
        }
        input.copyTo(output)
        output.finish()
    }
    val manifest = checkNotNull(read("manifest.tsv")) { "桌面正式字体清单缺失" }.decodeToString()
    return applicationFontSupply(manifest, ::read).also { it.assetsPool = AssetFontPool() }
}

/** Compose 1.9.3 的文件族只选一个 face；在平台边界为每个实际样式缓存完整 Skia 别名链。 */
private class DesktopBookFontBackend {
    private val fonts = FontCache()
    private val loader = SkiaFontLoader(fonts)
    private val typefaces = AsyncTypefaceCache()
    private val stretched = mutableMapOf<DesktopStretchKey, FontLoadResult>()
    val resolver: FontFamily.Resolver = FontFamilyResolverImpl(
        loader, fontListFontFamilyTypefaceAdapter = FontListFontFamilyTypefaceAdapter(typefaces),
    )

    fun loadBundledFont(request: BookFontRequest, supply: ApplicationFontSupply?): LoadedBookFont {
        val assetPath = checkNotNull(request.assetPath) { "应用字体池来源缺少固定资源路径" }
        val applicationFonts = checkNotNull(supply) { "应用字体资源供给未设置" }
        val identity = "epub:${request.sha256}:${request.variable}"
        val weight = request.weight
        val style = request.style
        val variations = request.variations
        val expectedSha256 = request.sha256
        var sessionBytes: ByteArray? = request.bytes
        val font = Font(identity, {
            sessionBytes ?: checkNotNull(applicationFonts.readFont(assetPath)) {
                "桌面正式字体资源缺失或校验失败：$assetPath"
            }.let { resource ->
                check(resource.sha256 == expectedSha256) { "桌面正式字体摘要不匹配：$assetPath" }
                resource.bytes
            }
        }, weight, style, variations)
        val typeface = checkNotNull(fonts.load(font).typeface) { "Skia 无法解码桌面正式字体：$assetPath" }
        return LoadedBookFont(font) { sessionBytes = null }.also { loaded ->
            loaded.covers = { point -> typeface.getUTF32Glyph(point).toInt() != 0 }
        }
    }

    fun loadFont(request: BookFontRequest): LoadedBookFont {
        // 拒绝 Compose 将损坏文件伪装成系统字体；公共冻结路径保留已选来源并终止该 src。
        val typeface = Data.makeFromBytes(request.bytes).use { data ->
            checkNotNull(FontMgr.default.makeFromData(data)) { "Skia 无法解码书内字体" }
        }
        val loaded = request.inMemory(::Font)
        return LoadedBookFont(loaded.font) { loaded.release(); typeface.close() }.also {
            it.covers = { point -> typeface.getUTF32Glyph(point).toInt() != 0 }
        }
    }

    fun systemFont(name: String, weight: FontWeight, style: FontStyle): ResolvedBookSystemFont? {
        // 通用等宽族没有对应的同名文件，直接沿用 Compose 的平台字体及别名顺序。
        if (name.equals("monospace", ignoreCase = true)) {
            val face = fonts.loadPlatformTypes(FontFamily.Monospace, weight, style)
            return ResolvedBookSystemFont(DesktopMonospaceFont(weight, style, face), face.typeface?.familyName ?: name)
        }
        val requested = org.jetbrains.skia.FontStyle(weight.weight, FontWidth.NORMAL,
            if (style == FontStyle.Italic) FontSlant.ITALIC else FontSlant.UPRIGHT)
        val matched = FontMgr.default.matchFamilyStyle(name, requested) ?: return null
        return matched.use {
            val font = SystemFont(name, weight, style)
            val registered = fonts.load(font)
            ResolvedBookSystemFont(font, checkNotNull(registered.typeface).familyName)
        }
    }

    fun buildChain(chain: BookFontChain): FontFamily? {
        val faces = chain.styles.map { (weight, style) ->
            val selected = chain.facesFor(weight, style).flatMap { font ->
                if (font is DesktopMonospaceFont) listOf(font.face)
                else if (font is LocalBookFont) {
                    if (font.selection.alias == "builtin_hei") listOf(fonts.loadPlatformTypes(FontFamily.SansSerif, weight, style))
                    else BookFontChain(listOf(font.fonts), null, emptySet()).facesFor(weight, style)
                        .map { fonts.load(it as PlatformFont) }
                } else listOf(fonts.load(font as PlatformFont))
            }
            val tail = chain.systemFallback?.let { fonts.loadPlatformTypes(listOf(it).composeFamily(), weight, style) }
            val registered = (selected + listOfNotNull(tail)).ifEmpty {
                listOf(fonts.loadPlatformTypes(FontFamily.Default, weight, style))
            }.map { stretch(it, weight, style, chain.stretch) }
            val aliases = registered.flatMap { it.aliases }.distinct()
            val face = DesktopChainFont(weight, style)
            // 原生集合本就保留已注册字体到 resolver 释放；链也随该 resolver 存活，不能被 16 项 LRU 淘汰成首族。
            typefaces.put(face, loader, FontLoadResult(registered.first().typeface, aliases), forever = true)
            face
        }
        return faces.takeIf { it.isNotEmpty() }?.let(::FontFamily)
    }

    private fun stretch(source: FontLoadResult, weight: FontWeight, style: FontStyle, width: Float): FontLoadResult {
        if (width == 100f) return source
        val requested = org.jetbrains.skia.FontStyle(weight.weight, FontWidth.NORMAL,
            if (style == FontStyle.Italic) FontSlant.ITALIC else FontSlant.UPRIGHT)
        val variants = source.aliases.map { alias ->
            val key = DesktopStretchKey(alias, weight, style, width)
            stretched.getOrPut(key) {
                val original = fonts.fonts.findTypefaces(arrayOf(alias), requested).firstOrNull()
                    ?: return@getOrPut FontLoadResult(null, listOf(alias))
                original.use { native ->
                    val coordinates = native.variations.orEmpty().filterNot { it.tag == "wdth" } + FontVariation("wdth", width)
                    native.makeClone(coordinates.toTypedArray()).use { varied ->
                        // Compose 的原生缓存键不含 variation；每个宽度必须注册独立别名。
                        val identity = "epub:wdth:$width:${weight.weight}:$style:${alias.length}:$alias"
                        fonts.loadPlatformTypes(FontFamily(Typeface(varied, identity)), weight, style)
                    }
                }
            }
        }
        return FontLoadResult(variants.firstNotNullOfOrNull { it.typeface } ?: source.typeface,
            variants.flatMap { it.aliases })
    }
}

private class DesktopMonospaceFont(
    override val weight: FontWeight, override val style: FontStyle, val face: FontLoadResult,
) : Font

private data class DesktopStretchKey(val alias: String, val weight: FontWeight, val style: FontStyle, val width: Float)

/** 每条链独立身份，防止相同主字体、不同回退顺序相互污染 Compose 字体缓存。 */
private class DesktopChainFont(override val weight: FontWeight, override val style: FontStyle) : Font
