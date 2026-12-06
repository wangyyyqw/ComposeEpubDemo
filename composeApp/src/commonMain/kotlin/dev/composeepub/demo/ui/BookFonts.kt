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
    val explicitFamilyCount: Int = families.size,
) {
    var limitation: String? = null
        private set
    private val degraded = linkedMapOf<Pair<FontWeight, FontStyle>, String>()

    fun reject(reason: String): FontFamily? { limitation = reason; return null }

    fun degrade(weight: FontWeight, style: FontStyle, reason: String) {
        degraded[weight to style] = reason
        limitation = degraded.entries.joinToString("；") { (request, detail) -> "${request.first.weight}/${request.second}：$detail" }
    }

    /** local face 先参与声明的样式/字重选择，再展开其真实文件或固定系统族。 */
    fun facesFor(weight: FontWeight, style: FontStyle): List<Font> {
        val selected = families.mapIndexedNotNull { index, faces ->
            val styled = faces.filter { it.style == style }.ifEmpty { faces }
            styled.minByOrNull { fontWeightOrder(it.weight.weight, weight.weight) }
                ?.takeUnless { it is LocalBookFont && !it.available }?.let { index to it }
        }
        // 隐式默认链由本次选中的真实主族决定，显式声明的后续族继续保留。
        val sans = (selected.firstOrNull()?.second as? LocalBookFont)?.selection?.alias == "builtin_hei"
        return selected.filter { !sans || it.first < explicitFamilyCount }.map { it.second }
    }
}

/** 仅用于现有平台组链边界；不能直接交给 Compose 文件字体加载器。 */
internal class LocalBookFont(
    val selection: BookFontLocalResolution, val fonts: List<Font>,
    override val weight: FontWeight, override val style: FontStyle,
) : Font {
    val available get() = selection.defaultCovered && (selection.alias == "builtin_hei" || fonts.isNotEmpty())
}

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

private data class RequestedFontFamily(
    val name: String, val domain: FontSourceDomain, val generic: FontFamily?, val implicit: Boolean = false,
)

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
        fun fonts(key: RequestedFontFamily): List<Font>? {
            if (key !in families) families[key] = (if (key.domain == FontSourceDomain.Book) faces else applicationFaces)[key.name]
                ?.let { family(it, weights, key.domain, applicationFaces, resolve) }
            return families[key]
        }
        return { names ->
            val keys = names.map(String::lowercase)
            if (keys !in resolved) {
                val primary = keys.firstOrNull()?.takeIf { it in faces }?.let { fonts(RequestedFontFamily(it, FontSourceDomain.Book, null)) }
                val localPrimary = "builtin_hei".takeIf { primary?.isNotEmpty() == true && primary.all { it is LocalBookFont && it.selection.alias == "builtin_hei" } }
                val plan = applicationFonts?.let { FrozenFontRequest(names, faces.keys, localPrimary) }
                val candidates = requestedFamilies(names, plan?.sequence ?: keys, faces.keys)
                val visited = mutableMapOf<RequestedFontFamily, Boolean>()
                var limitation: String? = null
                resolved[keys] = resolveFamily(candidates, styles, { limitation = it }) { key ->
                    fonts(key).also { visited[key] = it?.any { font -> font !is LocalBookFont || font.available } == true }
                } ?: if (plan?.primary == "builtin_hei") FontFamily.SansSerif else null
                record(BookFontResolution(names.toList(), plan?.sequence ?: names.toList(),
                    candidates.filter { visited[it] == true }.map { it.name },
                    candidates.filter { it.generic == null && (it.name !in (if (it.domain == FontSourceDomain.Book) faces else applicationFaces) || visited[it] == false) }.map { it.name },
                    candidates.filter { it.name in (if (it.domain == FontSourceDomain.Book) faces else applicationFaces) && it !in visited }.map { it.name },
                    candidates.filter { it in visited }.flatMap { families[it].orEmpty().filterIsInstance<LocalBookFont>().map { it.selection } }.distinct(), limitation))
            }
            resolved[keys]
        }
    }

    private fun requestedFamilies(names: List<String>, sequence: List<String>, bookFamilies: Set<String>) =
        sequence.mapIndexed { index, name ->
            val book = applicationFonts == null || (index < names.size && names[index].lowercase() in bookFamilies)
            RequestedFontFamily(name.lowercase(), if (book) FontSourceDomain.Book else FontSourceDomain.Application,
                if (book && name.lowercase() in bookFamilies) null else name.lowercase().genericFamily(),
                applicationFonts != null && index >= names.size)
        }

    private fun resolveFamily(
        names: List<RequestedFontFamily>,
        styles: Set<Pair<FontWeight, FontStyle>>,
        limitation: (String) -> Unit,
        fonts: (RequestedFontFamily) -> List<Font>?,
    ): FontFamily? {
        val genericIndex = names.indexOfFirst { it.generic != null }
        if (buildChain == null) {
            return names.firstNotNullOfOrNull { name -> name.generic ?: fonts(name)?.asFamily(limitation) }
        }
        // 首个 generic 是屏障；其前缀可组链，屏障之后的书内族和应用追加项均不读取。
        val prefix = if (genericIndex >= 0) names.take(genericIndex) else names
        val entries = prefix.mapNotNull { name -> fonts(name)?.takeIf { family ->
            family.any { it !is LocalBookFont || it.available }
        }?.let { name to it } }
        val families = entries.map { it.second }
        val generic = names.getOrNull(genericIndex)
        val first = families.firstNotNullOfOrNull { it.asFamily {} } ?: generic?.generic
        val mixedLocal = families.any { family -> family.any { it is LocalBookFont } && family.asFamily {} == null }
        if (families.isEmpty() || (families.distinct().size < 2 && generic == null && !mixedLocal)) return first
        val chain = BookFontChain(families, generic?.name, styles, entries.count { !it.first.implicit })
        val built = buildChain.invoke(chain)
        chain.limitation?.let(limitation)
        if (built == null && chain.limitation == null && families.any { family -> family.any { it is LocalBookFont } })
            limitation("平台未能保留 local 与文件 face 的样式及族顺序")
        return built ?: first
    }

    private fun family(
        faces: List<CssFontFace>, weights: Set<Int>, domain: FontSourceDomain,
        applicationFaces: Map<String, List<CssFontFace>>, resolve: (FontSourceKey) -> Font?,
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
                    val font = source(face, FontSourceKey("", weight, style, variable, domain), applicationFaces, resolve)
                    if (font != null) put(variant, font)
                }
            }
        }
        return fonts.values.toList().takeIf { it.isNotEmpty() }
    }

    private fun source(
        face: CssFontFace, request: FontSourceKey,
        applicationFaces: Map<String, List<CssFontFace>>, resolve: (FontSourceKey) -> Font?,
    ): Font? {
        for (source in face.sources) when (source) {
            is CssFontSource.Resource -> resolve(request.copy(path = source.path))?.let { return it }
            is CssFontSource.Local -> {
                val alias = FrozenFontRequest.localAlias(source.name) ?: continue
                val sources = linkedMapOf<FontSourceKey, Font>()
                if (alias == "builtin_song") for (asset in applicationFaces[alias].orEmpty()) {
                    val assetStyle = if (asset.style == CssFontFaceStyle.Normal) FontStyle.Normal else FontStyle.Italic
                    for (resource in asset.sources.filterIsInstance<CssFontSource.Resource>()) {
                        val key = FontSourceKey(resource.path, FontWeight(asset.weight.first), assetStyle, false, FontSourceDomain.Application)
                        resolve(key)?.let { sources[key] = it; break }
                    }
                }
                return LocalBookFont(BookFontLocalResolution(face.family, alias, face.weight, face.style,
                    sources.keys.toList(), alias != "builtin_kai"), sources.values.toList(), request.weight, request.style)
            }
        }
        return null
    }

    private fun acquire(key: FontSourceKey, owner: MutableSet<FontSourceKey>, readFont: (String) -> EpubFont?): Font? {
        if (owner.add(key)) {
            val source = loaded.getOrPut(key) {
                val resource = try {
                    if (key.domain == FontSourceDomain.Application) applicationFonts?.readFont(key.path) else readFont(key.path)
                } catch (error: CancellationException) { throw error } catch (_: Exception) { null }
                val supported = resource?.takeIf { it.bytes.isNotEmpty() && it.mediaType in nativeBookFontTypes }
                val font = supported?.let { loadFont(BookFontRequest(it.bytes, key.weight, key.style, key.variable)) }
                FontSource(font, if (font == null) 0 else checkNotNull(supported).bytes.size.toLong())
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

private fun List<Font>.asFamily(limitation: (String) -> Unit): FontFamily? {
    val locals = filterIsInstance<LocalBookFont>()
    if (locals.isEmpty()) return FontFamily(this)
    if (locals.size == size && locals.map { it.selection.alias to it.fonts }.distinct().size == 1) return when (locals.first().selection.alias) {
        "builtin_hei" -> FontFamily.SansSerif
        "builtin_kai" -> null
        else -> locals.first().fonts.takeIf { it.isNotEmpty() }?.let(::FontFamily)
    }
    limitation("当前平台需要按请求样式组装混合 local/文件 face，不能直接展开为文件族")
    return null
}

private fun fontWeightOrder(candidate: Int, requested: Int): Int = when {
    requested in 400..500 && candidate in requested..500 -> candidate - requested
    requested in 400..500 && candidate < requested -> 1000 + requested - candidate
    requested in 400..500 -> 2000 + candidate - requested
    requested < 400 && candidate <= requested || requested > 500 && candidate >= requested -> kotlin.math.abs(candidate - requested)
    else -> 1000 + kotlin.math.abs(candidate - requested)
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
