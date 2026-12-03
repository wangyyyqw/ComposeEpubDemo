package dev.composeepub.demo.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontFaceStyle
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubFont
import dev.composeepub.demo.layout.composeFamily
import kotlinx.coroutines.CancellationException
import okio.ByteString.Companion.toByteString

internal class ReaderFontPlatform(
    val createResolver: () -> FontFamily.Resolver,
    private val createFont: (BookFontRequest) -> LoadedBookFont,
) {
    fun load(request: BookFontRequest, resolver: FontFamily.Resolver): LoadedBookFont? {
        var candidate: LoadedBookFont? = null
        try {
            val font = createFont(request)
            candidate = font
            val resolved = resolver.resolve(FontFamily(font.font), request.weight, request.style, FontSynthesis.None).value
            val fallback = resolver.resolve(null, request.weight, request.style, FontSynthesis.None).value
            if (resolved != fallback) {
                candidate = null
                return font
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // 平台解码失败时继续尝试同一声明中的后续来源。
        } finally {
            candidate?.release?.invoke()
        }
        return null
    }
}

@Composable
internal expect fun rememberReaderFontPlatform(): ReaderFontPlatform

internal class LoadedBookFont(val font: Font, val release: () -> Unit)

internal class BookFontRequest(val bytes: ByteArray, val weight: FontWeight, val style: FontStyle, val variable: Boolean) {
    val variations = if (variable) FontVariation.Settings(FontVariation.weight(weight.weight)) else FontVariation.Settings()

    fun inMemory(create: (String, () -> ByteArray, FontWeight, FontStyle, FontVariation.Settings) -> Font): LoadedBookFont {
        // Compose 缓存会比较字体标识。同一路径的不同书籍可以带不同字体。
        val identity = "epub:${bytes.toByteString().sha256().hex()}:$variable"
        var data: ByteArray? = bytes
        val font = create(identity, { checkNotNull(data) }, weight, style, variations)
        return LoadedBookFont(font) { data = null }
    }
}

private data class FontSourceKey(val path: String, val weight: FontWeight, val style: FontStyle, val variable: Boolean)

internal class BookFonts(private val loadFont: (BookFontRequest) -> LoadedBookFont?) {
    private val loaded = mutableMapOf<FontSourceKey, LoadedBookFont?>()

    fun chapterResolver(chapter: StyledChapter, readFont: (String) -> EpubFont?): (List<String>) -> FontFamily? {
        if (chapter.fontFaces.isEmpty()) return { null }
        val faces = chapter.fontFaces.groupBy { it.family.lowercase() }
        val weights = if (chapter.fontFaces.any { it.weight.first != it.weight.last }) chapter.root.fontWeights() else emptySet()
        val families = mutableMapOf<String, FontFamily?>()
        return { names ->
            names.firstNotNullOfOrNull { name ->
                val key = name.lowercase()
                val generic = listOf(key).composeFamily()
                if (generic != FontFamily.Default) generic else {
                    if (key !in families) families[key] = faces[key]?.let { family(it, weights, readFont) }
                    families[key]
                }
            }
        }
    }

    private fun family(faces: List<CssFontFace>, weights: Set<Int>, readFont: (String) -> EpubFont?): FontFamily? {
        val fonts = buildMap {
            for (face in faces.asReversed()) {
                val style = if (face.style == CssFontFaceStyle.Normal) FontStyle.Normal else FontStyle.Italic
                val variable = face.weight.first != face.weight.last
                val candidates = if (variable) weights.mapTo(hashSetOf()) { it.coerceIn(face.weight) } else setOf(face.weight.first)
                for (candidate in candidates) {
                    val weight = FontWeight(candidate)
                    val variant = weight to style
                    if (variant in this) continue
                    val font = face.sources.firstNotNullOfOrNull { source ->
                        (source as? CssFontSource.Resource)?.let {
                            resolve(FontSourceKey(it.path, weight, style, variable), readFont)
                        }
                    }
                    if (font != null) put(variant, font)
                }
            }
        }
        return if (fonts.isEmpty()) null else FontFamily(fonts.values.toList())
    }

    private fun resolve(key: FontSourceKey, readFont: (String) -> EpubFont?): Font? {
        if (key !in loaded) {
            val source = readFont(key.path)?.takeIf { it.mediaType in nativeBookFontTypes }
            loaded[key] = source?.let { loadFont(BookFontRequest(it.bytes, key.weight, key.style, key.variable)) }
        }
        return loaded[key]?.font
    }

    fun close() {
        loaded.values.forEach { it?.release?.invoke() }
        loaded.clear()
    }
}

private val nativeBookFontTypes = setOf("font/otf", "font/ttf", "font/collection")

private fun StyledElement.fontWeights(): Set<Int> = buildSet {
    fun visit(node: StyledElement) {
        if (node.style.display == CssDisplay.None) return
        add(node.style.fontWeight)
        node.children.filterIsInstance<StyledElement>().forEach(::visit)
    }
    visit(this@fontWeights)
}
