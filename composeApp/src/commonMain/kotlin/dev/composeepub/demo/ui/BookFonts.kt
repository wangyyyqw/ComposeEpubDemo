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
    val buildChain: BookFontChainBuilder? = null,
    val applicationFonts: ApplicationFontSupply? = null,
    private val createFont: (BookFontRequest) -> LoadedBookFont,
) {
    fun bookFonts(resolver: Lazy<FontFamily.Resolver>) = BookFonts(applicationFonts, buildChain) { load(it, resolver.value) }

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

/** 保留逐族 faces；平台仅在能表达原有顺序时组装缺字回退链。 */
internal class BookFontChain(
    val families: List<List<Font>>,
    val systemFallback: String?,
    val styles: Set<Pair<FontWeight, FontStyle>>,
)

internal typealias BookFontChainBuilder = (BookFontChain) -> FontFamily?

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

internal enum class FontSourceDomain { Book, Application }

internal data class FontSourceKey(
    val path: String, val weight: FontWeight, val style: FontStyle, val variable: Boolean,
    val domain: FontSourceDomain = FontSourceDomain.Book,
)

private data class RequestedFontFamily(val name: String, val domain: FontSourceDomain, val generic: FontFamily?)

private class FontSource(val loaded: LoadedBookFont?, val bytes: Long, var references: Int = 0)

internal class BookFonts(
    private val applicationFonts: ApplicationFontSupply? = null,
    private val buildChain: BookFontChainBuilder? = null,
    private val loadFont: (BookFontRequest) -> LoadedBookFont?,
) {
    constructor(chain: BookFontChainBuilder?, load: (BookFontRequest) -> LoadedBookFont?) : this(null, chain, load)

    private val loaded = mutableMapOf<FontSourceKey, FontSource>()
    private val legacySources = mutableSetOf<FontSourceKey>()

    /** 兼容独立探针；此入口的字体保持到 close，正式会话使用可释放的章节 lease。 */
    fun chapterResolver(chapter: StyledChapter, readFont: (String) -> EpubFont?): (List<String>) -> FontFamily? =
        resolver(chapter) { acquire(it, legacySources, readFont) }

    fun chapterLease(chapter: StyledChapter, readFont: (String) -> EpubFont?): ChapterLease = ChapterLease(chapter, readFont)

    /** 与解析同在会话 worker 上调用；只登记实际请求过的完整来源 key。 */
    inner class ChapterLease internal constructor(chapter: StyledChapter, readFont: (String) -> EpubFont?) {
        private val sources = mutableSetOf<FontSourceKey>()
        private var closed = false
        private val records = linkedMapOf<List<String>, BookFontResolution>()
        val resolutions: List<BookFontResolution> get() = records.values.toList()
        private val resolveFamily = resolver(chapter, { records[it.declared] = it }) {
            check(!closed) { "章节字体已释放" }
            acquire(it, sources, readFont)
        }
        val resolve: (List<String>) -> FontFamily? = { names ->
            check(!closed) { "章节字体已释放" }
            resolveFamily(names)
        }
        val sourceBytes: Map<FontSourceKey, Long>
            get() = sources.mapNotNull { key -> loaded[key]?.takeIf { it.loaded != null }?.let { key to it.bytes } }.toMap()

        fun close() {
            if (closed) return
            closed = true
            for (key in sources) {
                val source = loaded[key] ?: continue
                if (--source.references == 0) {
                    loaded.remove(key)
                    source.loaded?.release?.invoke()
                }
            }
            sources.clear()
        }
    }

    private fun resolver(
        chapter: StyledChapter, record: (BookFontResolution) -> Unit = {}, resolve: (FontSourceKey) -> Font?,
    ): (List<String>) -> FontFamily? {
        if (chapter.fontFaces.isEmpty() && applicationFonts == null) return { null }
        val faces = chapter.fontFaces.groupBy { it.family.lowercase() }
        val applicationFaces = applicationFonts?.faces.orEmpty().groupBy { it.family.lowercase() }
        val styles = chapter.root.fontStyles()
        val weights = styles.mapTo(hashSetOf()) { it.first.weight }
        val families = mutableMapOf<RequestedFontFamily, List<Font>?>()
        val resolved = mutableMapOf<List<String>, FontFamily?>()
        return { names ->
            val keys = names.map(String::lowercase)
            if (keys !in resolved) {
                val plan = applicationFonts?.let { FrozenFontRequest(names, faces.keys) }
                val candidates = (plan?.sequence ?: keys).mapIndexed { index, name ->
                    val book = applicationFonts == null || (index < names.size && names[index].lowercase() in faces)
                    RequestedFontFamily(name.lowercase(), if (book) FontSourceDomain.Book else FontSourceDomain.Application,
                        if (applicationFonts != null && book) null else name.lowercase().genericFamily())
                }
                val sources = candidates.associateWith { if (it.domain == FontSourceDomain.Book) faces[it.name] else applicationFaces[it.name] }
                val visited = mutableMapOf<RequestedFontFamily, Boolean>()
                resolved[keys] = resolveFamily(candidates, styles) { key ->
                    if (key !in families) families[key] = sources[key]?.let { family(it, weights, key.domain, resolve) }
                    families[key].also { visited[key] = it != null }
                } ?: if (plan?.primary == "builtin_hei") FontFamily.SansSerif else null
                if (plan != null) record(BookFontResolution(names.toList(), plan.sequence,
                    candidates.filter { visited[it] == true }.map { it.name },
                    candidates.filter { it.generic == null && (sources[it] == null || visited[it] == false) }.map { it.name },
                    candidates.filter { sources[it] != null && it !in visited }.map { it.name }))
            }
            resolved[keys]
        }
    }

    private fun resolveFamily(
        names: List<RequestedFontFamily>,
        styles: Set<Pair<FontWeight, FontStyle>>,
        fonts: (RequestedFontFamily) -> List<Font>?,
    ): FontFamily? {
        val genericIndex = names.indexOfFirst { it.generic != null }
        // native 系统回退只能放在尾部，不能将中间 generic 越过后续书内族。
        if (buildChain == null || genericIndex in 0 until names.lastIndex) {
            return names.firstNotNullOfOrNull { name -> name.generic ?: fonts(name)?.let(::FontFamily) }
        }
        val families = names.mapNotNull { name -> if (name.generic == null) fonts(name) else null }
        val generic = names.getOrNull(genericIndex)
        val first = families.firstOrNull()?.let(::FontFamily) ?: generic?.generic
        if (families.isEmpty() || (families.distinct().size < 2 && generic == null)) return first
        return buildChain.invoke(BookFontChain(families, generic?.name, styles)) ?: first
    }

    private fun family(
        faces: List<CssFontFace>, weights: Set<Int>, domain: FontSourceDomain, resolve: (FontSourceKey) -> Font?,
    ): List<Font>? {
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
                            resolve(FontSourceKey(it.path, weight, style, variable, domain))
                        }
                    }
                    if (font != null) put(variant, font)
                }
            }
        }
        return fonts.values.toList().takeIf { it.isNotEmpty() }
    }

    private fun acquire(key: FontSourceKey, owner: MutableSet<FontSourceKey>, readFont: (String) -> EpubFont?): Font? {
        if (owner.add(key)) {
            val source = loaded.getOrPut(key) {
                val resource = (if (key.domain == FontSourceDomain.Application) applicationFonts?.readFont(key.path) else readFont(key.path))
                    ?.takeIf { it.mediaType in nativeBookFontTypes }
                val font = resource?.let { loadFont(BookFontRequest(it.bytes, key.weight, key.style, key.variable)) }
                FontSource(font, if (font == null) 0 else checkNotNull(resource).bytes.size.toLong())
            }
            source.references++
        }
        return loaded[key]?.loaded?.font
    }

    fun close() {
        loaded.values.forEach { it.loaded?.release?.invoke() }
        loaded.clear()
        legacySources.clear()
    }
}

private val nativeBookFontTypes = setOf("font/otf", "font/ttf", "font/collection")

private fun String.genericFamily(): FontFamily? = listOf(this).composeFamily().takeUnless { it == FontFamily.Default }

private fun StyledElement.fontStyles(): Set<Pair<FontWeight, FontStyle>> = buildSet {
    fun visit(node: StyledElement) {
        if (node.style.display == CssDisplay.None) return
        add(FontWeight(node.style.fontWeight) to if (node.style.italic) FontStyle.Italic else FontStyle.Normal)
        node.children.filterIsInstance<StyledElement>().forEach(::visit)
    }
    visit(this@fontStyles)
}
