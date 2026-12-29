package dev.composeepub.demo.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import dev.composeepub.demo.concurrent.ReaderLock
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontFaceStyle
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.css.firstLine
import dev.composeepub.demo.css.unicodeRanges
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.epub.EpubFont
import dev.composeepub.demo.epub.detectEpubFontMediaType
import dev.composeepub.demo.layout.composeFamily
import dev.composeepub.demo.layout.FontSubsetResolver
import dev.composeepub.demo.layout.FontVariant
import dev.composeepub.demo.layout.SubsetFont
import dev.composeepub.demo.layout.fontCoverage
import dev.composeepub.demo.layout.fontWeightOrder
import dev.composeepub.demo.layout.graphemeClusterEnds
import dev.composeepub.demo.layout.FontRunFace
import dev.composeepub.demo.layout.FontRunResolver
import dev.composeepub.demo.layout.PunctuationFontFace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import okio.ByteString.Companion.toByteString
import okio.HashingSink
import okio.blackholeSink
import okio.buffer
import okio.use

class ReaderFontPlatform internal constructor(
    internal val createResolver: () -> FontFamily.Resolver,
    internal val buildChain: BookFontChainBuilder? = null,
    internal val applicationFonts: ApplicationFontSupply? = null,
    internal val systemFont: BookSystemFontResolver? = null,
    private val createAssetFont: ((BookFontRequest, ApplicationFontSupply?) -> LoadedBookFont)? = null,
    private val createFont: (BookFontRequest) -> LoadedBookFont,
) {
    private val inspections = FontInspections()
    /** 所有平台共用同一字簇结束偏移语义，避免仅桌面启用逐簇字体投影。 */
    internal var fontRunClusters: ((String) -> List<Int>)? = { text -> graphemeClusterEnds(text) }

    internal fun withApplicationFonts(supply: ApplicationFontSupply?) =
        ReaderFontPlatform(createResolver, buildChain, supply, systemFont, createAssetFont, createFont).also {
            it.fontRunClusters = fontRunClusters
        }

    internal fun bookFonts(resolver: Lazy<FontFamily.Resolver>) = BookFonts(applicationFonts, buildChain, systemFont) { load(it, resolver.value) }
        .also {
            it.fontRunClusters = fontRunClusters
            it.inspections = inspections
        }

    internal fun load(request: BookFontRequest, resolver: FontFamily.Resolver): LoadedBookFont? {
        var candidate: LoadedBookFont? = null
        try {
            val font = if (request.assetPath != null && createAssetFont != null) createAssetFont(request, applicationFonts)
            else createFont(request)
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
            // 平台解码失败不算加载成功；是否终止已选中的 src 由章节能力路径决定。
        } finally {
            candidate?.release?.invoke()
        }
        return null
    }
}

@Composable
expect fun rememberReaderFontPlatform(useBundledFonts: Boolean = false): ReaderFontPlatform

internal class LoadedBookFont(val font: Font, val release: () -> Unit) {
    var covers: ((Int) -> Boolean)? = null
}

/** 保留逐族 faces；平台仅在能表达原有顺序时组装缺字回退链。 */
internal class BookFontChain(
    val families: List<List<Font>>,
    val systemFallback: String?,
    val styles: Set<Pair<FontWeight, FontStyle>>,
    val explicitFamilyCount: Int = families.size,
    private val variantFaces: Map<Pair<FontWeight, FontStyle>, List<Font>>? = null,
    val stretch: Float = 100f,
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
        variantFaces?.let { return it[weight to style].orEmpty() }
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

internal class ResolvedBookSystemFont(val font: Font, val family: String)
internal typealias BookSystemFontResolver = (String, FontWeight, FontStyle) -> ResolvedBookSystemFont?

/** 冻结注册器保留首个非空来源的声明；原生解码失败不能改选同一 src 或同变体的早期声明。 */
private class UnloadedBookFont(override val weight: FontWeight, override val style: FontStyle) : Font

/** 摘要只随本次读取的字节复用，释放后重读仍须重新校验。 */
internal class FontResourceData(val bytes: ByteArray, val mediaType: String? = bytes.detectEpubFontMediaType()) {
    val sha256: String

    init {
        // 分块送入摘要，避免为大字体额外复制一份完整的 ByteString。
        val digest = HashingSink.sha256(blackholeSink())
        digest.buffer().use { sink ->
            var offset = 0
            while (offset < bytes.size) {
                val count = minOf(8192, bytes.size - offset)
                sink.write(bytes, offset, count)
                offset += count
            }
        }
        sha256 = digest.hash.hex()
    }
}

internal class BookFontRequest(
    private val resource: FontResourceData, val weight: FontWeight, val style: FontStyle, val variable: Boolean,
    val assetPath: String? = null,
) {
    val bytes get() = resource.bytes
    val sha256 get() = resource.sha256
    val variations = if (variable) FontVariation.Settings(FontVariation.weight(weight.weight)) else FontVariation.Settings()

    fun inMemory(create: (String, () -> ByteArray, FontWeight, FontStyle, FontVariation.Settings) -> Font): LoadedBookFont {
        // Compose 缓存会比较字体标识。同一路径的不同书籍可以带不同字体。
        val identity = "epub:$sha256:$variable"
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

private data class FontFamilyRequest(val names: List<String>, val stretch: Float)

/** 同一平台的阅读会话按实际内容共享检查。惰性值只在首次计算期间持有输入，完成后仅保留数值与轮廓指标。 */
internal class FontInspections {
    private val entries = MutableStateFlow<Map<String, Lazy<ParsedFontMetrics>>>(emptyMap())

    fun inspect(resource: FontResourceData): ParsedFontMetrics {
        val digest = resource.sha256
        entries.value[digest]?.let { return it.value }
        val parsed = lazy { ParsedFontMetrics(resource) }
        while (true) {
            val current = entries.value
            current[digest]?.let { return it.value }
            val next = current.toMutableMap()
            if (next.size >= 16) next.remove(next.keys.first())
            next[digest] = parsed
            if (entries.compareAndSet(current, next)) return parsed.value
        }
    }
}

internal class ParsedFontMetrics(resource: FontResourceData) {
    val xHeight = BookFontMetrics.xHeightRatio(resource.bytes)
    val punctuation = PunctuationFontFace.parse(resource.bytes)
}

/** 同一本书的不同字重、样式继续独立登记原生字体，仅合并读取及字形覆盖检查。 */
private class ActiveFontResource(resource: FontResourceData?) {
    val readable = resource?.bytes?.isNotEmpty() == true
    val digest = resource?.sha256
    val supported = resource?.takeIf { readable && it.mediaType in nativeBookFontTypes }
    val coverage by lazy(LazyThreadSafetyMode.NONE) { supported?.let { fontCoverage(it.bytes) } }
    var variants = 0
}

/** 已通过清单摘要及平台解码检查的应用资产。缓存不持有读取回调、字节或书籍。 */
internal class AssetFontPool {
    private val entries = MutableStateFlow<Map<FontSourceKey, FontSource>>(emptyMap())

    fun source(key: FontSourceKey, load: () -> FontSource): FontSource {
        entries.value[key]?.let { return it.fresh() }
        val source = load()
        if (source.loaded == null) return source
        val asset = source.fresh()
        while (true) {
            val current = entries.value
            if (key in current || current.size >= 8) break
            if (entries.compareAndSet(current, current + (key to asset))) break
        }
        return source
    }
}

internal class FontSource(
    val loaded: LoadedBookFont?, val bytes: Long, val readable: Boolean, val sha256: String?,
    val xHeightRatio: Float?, val punctuationFace: PunctuationFontFace?, var references: Int = 0,
) {
    fun fresh() = FontSource(loaded?.let { source ->
        LoadedBookFont(source.font) {}.also { it.covers = source.covers }
    }, bytes, readable, sha256, xHeightRatio, punctuationFace)
}

internal class BookFonts(
    private val applicationFonts: ApplicationFontSupply? = null,
    private val buildChain: BookFontChainBuilder? = null,
    private val systemFont: BookSystemFontResolver? = null,
    private val loadFont: (BookFontRequest) -> LoadedBookFont?,
) {
    constructor(chain: BookFontChainBuilder?, load: (BookFontRequest) -> LoadedBookFont?) : this(null, chain, null, load)

    private val gate = ReaderLock()
    private val hostFamilies = applicationFonts?.hostFamilies.orEmpty()
    private val loaded = mutableMapOf<FontSourceKey, FontSource>()
    private val bookResources = mutableMapOf<String, ActiveFontResource>()
    private val coverages = linkedMapOf<String, ((Int) -> Boolean)?>()
    var inspections = FontInspections()
    private val legacySources = mutableSetOf<FontSourceKey>()
    private var closed = false
    var fontRunClusters: ((String) -> List<Int>)? = null

    /** 兼容独立探针；此入口的字体保持到 close，正式会话使用可释放的章节 lease。 */
    fun chapterResolver(chapter: StyledChapter, readFont: (String) -> EpubFont?): (List<String>) -> FontFamily? = gate.withLock {
        checkOpen()
        val resolve = { key: FontSourceKey -> acquire(key, legacySources, readFont) }
        val raw = withSubsets(chapter, resolver(chapter, resolve = resolve), ::checkOpen, resolve)
        if (raw is FontSubsetResolver) raw else lockedResolver(raw)
    }

    fun chapterLease(chapter: StyledChapter, readFont: (String) -> EpubFont?): ChapterLease = gate.withLock {
        checkOpen()
        ChapterLease(chapter, readFont)
    }

    private fun lockedResolver(raw: (List<String>) -> FontFamily?): (List<String>) -> FontFamily? {
        val delegate = raw as? FontRunResolver ?: return { names -> gate.withLock { raw(names) } }
        return object : FontRunResolver {
            override val supportsFontRuns get() = gate.withLock { delegate.supportsFontRuns }
            override fun clusterEnds(text: String) = gate.withLock { delegate.clusterEnds(text) }
            override fun invoke(names: List<String>) = gate.withLock { delegate(names) }
            override fun resolve(names: List<String>, stretch: Float) = gate.withLock { delegate.resolve(names, stretch) }
            override fun facesFor(family: FontFamily, weight: FontWeight, style: FontStyle) = gate.withLock {
                delegate.facesFor(family, weight, style).map { face ->
                    FontRunFace({ gate.withLock { face.family() } }, { point -> gate.withLock { face.covers(point) } })
                }
            }
            override fun xHeightRatio(families: List<String>, weight: FontWeight, style: FontStyle) =
                gate.withLock { delegate.xHeightRatio(families, weight, style) }
            override fun primaryFace(families: List<String>, weight: FontWeight, style: FontStyle) =
                gate.withLock { delegate.primaryFace(families, weight, style) }
        }
    }

    private fun checkOpen() { check(!closed) { "书籍字体已关闭" } }

    /** 通过同一租约保护解析和回调；只登记实际请求过的完整来源 key。 */
    inner class ChapterLease internal constructor(chapter: StyledChapter, readFont: (String) -> EpubFont?) {
        private val sources = mutableSetOf<FontSourceKey>()
        private var closed = false
        private val records = linkedMapOf<FontFamilyRequest, BookFontResolution>()
        private var cachedDependency: String? = null
        val resolutions: List<BookFontResolution> get() = gate.withLock { records.values.toList() }
        private val acquireFont = { key: FontSourceKey ->
            check(!closed) { "章节字体已释放" }
            val previous = sources.size
            acquire(key, sources, readFont).also { if (sources.size != previous) cachedDependency = null }
        }
        private val resolveFamily = resolver(chapter, { result, stretch ->
            records[FontFamilyRequest(result.declared, stretch)] = result
            cachedDependency = null
        }, acquireFont)
        private val rawResolve: (List<String>) -> FontFamily? = withSubsets(chapter, resolveFamily, {
            check(!closed) { "章节字体已释放" }
            checkOpen()
        }, acquireFont)
        // 分片解析器在内部持有同一把锁，保留其类型供排版逐簇查询。
        val resolve: (List<String>) -> FontFamily? = if (rawResolve is FontSubsetResolver) rawResolve else lockedResolver(rawResolve)
        /** 只读回查已交给排版的族及宽度对应的请求，不触发新的字体解析。 */
        fun resolutionFor(family: FontFamily): BookFontResolution? = gate.withLock {
            check(!closed) { "章节字体已释放" }
            checkOpen()
            val request = (resolveFamily as? FrozenChapterFonts)?.requestFor(family) ?: return@withLock null
            records[request]
        }

        /** 登记身份取自当前租约实际读取的非空书内资源，原生解码结果另由 sourceBytes 表示。 */
        internal fun bookSourceDigest(key: FontSourceKey): String? = gate.withLock {
            check(!closed) { "章节字体已释放" }
            if (key.domain != FontSourceDomain.Book || key !in sources) return@withLock null
            loaded[key]?.takeIf { it.readable }?.sha256
        }

        val sourceBytes: Map<FontSourceKey, Long>
            get() = gate.withLock { sources.mapNotNull { key -> loaded[key]?.takeIf { it.loaded != null }?.let { key to it.bytes } }.toMap() }

        /** 在原读取中取得的内容身份与实际解析结果；不重读字体，也不保留原字节。 */
        val layoutDependency: String
            get() = gate.withLock {
                cachedDependency ?: computeDependency().also { cachedDependency = it }
            }

        private fun computeDependency(): String =
            buildString {
                append(sources.size).append(':')
                for (key in sources.sortedWith(compareBy({ it.domain.name }, { it.path }, { it.weight.weight },
                    { if (it.style == FontStyle.Normal) 0 else 1 }, { it.variable }))) {
                    dependencyPart(key.domain.name)
                    dependencyPart(key.path)
                    append(key.weight.weight).append(':').append(if (key.style == FontStyle.Normal) 'n' else 'i')
                    append(':').append(key.variable).append(':')
                    val source = loaded.getValue(key)
                    dependencyPart(source.sha256 ?: "-")
                    append(source.readable).append(':').append(source.loaded != null).append(';')
                }
                append(records.size).append(':')
                for ((request, record) in records) {
                    append(request.stretch).append(':')
                    for (names in listOf(record.declared, record.requested, record.loaded, record.unresolved, record.unattempted)) {
                        append(names.size).append(':')
                        names.forEach { dependencyPart(it) }
                    }
                    append(record.variants.size).append(':')
                    for (variant in record.variants) {
                        append(variant.weight).append(':').append(if (variant.style == FontStyle.Normal) 'n' else 'i')
                        append(':').append(variant.systems.size).append(':')
                        for (system in variant.systems) {
                            dependencyPart(system.requested)
                            dependencyPart(system.resolved ?: "-")
                        }
                    }
                }
            }.encodeToByteArray().toByteString().sha256().hex()

        fun close() {
            gate.withLock {
                if (closed) return@withLock
                closed = true
                cachedDependency = null
                releaseSources(sources)
            }
        }
    }

    private fun withSubsets(
        chapter: StyledChapter, base: (List<String>) -> FontFamily?, checkLease: () -> Unit,
        acquire: (FontSourceKey) -> Font?,
    ): (List<String>) -> FontFamily? {
        val guarded = guardedFontResolver(base, checkLease)
        if (chapter.fontFaces.isEmpty()) return guarded
        val book = chapter.fontFaces.groupBy { it.family.lowercase() }
        val split = book.filterValues { family ->
            family.any { it.unicodeRanges != null } ||
                family.distinctBy { it.style to it.weight }.size < family.size ||
                family.any { it.style == CssFontFaceStyle.Oblique } && family.size > 1
        }.keys
        if (split.isEmpty()) return guarded
        val application = applicationFonts?.faces.orEmpty().groupBy { it.family.lowercase() }
        return FontSubsetResolver(guarded, book, split, checkLease, gate) { face, variant ->
            subsetFont(face, variant, application, acquire)
        }
    }

    private fun subsetFont(
        face: CssFontFace, variant: FontVariant,
        application: Map<String, List<CssFontFace>>, acquire: (FontSourceKey) -> Font?,
    ): SubsetFont? {
        val style = if (face.style == CssFontFaceStyle.Normal) FontStyle.Normal else FontStyle.Italic
        val key = FontSourceKey("", FontWeight(variant.weight.weight.coerceIn(face.weight)), style, face.weight.first != face.weight.last)
        val font = source(face, key, application, acquire) ?: return null
        if (font is UnloadedBookFont || font is LocalBookFont && !font.available) return null
        val actual = if (font is LocalBookFont) font.fonts.matching(variant.weight, variant.style) else font
        val data = actual?.let { value -> loaded.values.firstOrNull { it.loaded?.font === value } }
        val fonts = listOf(font)
        val family = if (systemFont != null) buildChain?.invoke(BookFontChain(listOf(fonts), null,
            setOf(variant.weight to variant.style), stretch = variant.stretch)) else fonts.asFamily {}
        return SubsetFont(family ?: return null, data?.loaded?.covers, data?.punctuationFace, data?.xHeightRatio)
    }

    private fun resolver(
        chapter: StyledChapter, record: (BookFontResolution, Float) -> Unit = { _, _ -> }, resolve: (FontSourceKey) -> Font?,
    ): (List<String>) -> FontFamily? {
        if (systemFont != null) return FrozenChapterFonts(chapter, record, resolve)
        if (chapter.fontFaces.isEmpty() && applicationFonts == null) return { null }
        val faces = chapter.fontFaces.groupBy { it.family.lowercase() }
        val applicationFaces = applicationFonts?.faces.orEmpty().groupBy { it.family.lowercase() }
        val fontStyles = chapter.root.fontStyleUsage()
        val styles = fontStyles.styles
        val weights = styles.mapTo(hashSetOf()) { it.first.weight }
        val regularSong = if (chapter.fontFaces.isEmpty() && fontStyles.onlyNormal400)
            applicationFonts?.regularSongAsset() else null
        val families = mutableMapOf<RequestedFontFamily, List<Font>?>()
        val resolved = mutableMapOf<List<String>, FontFamily?>()
        val requests = mutableMapOf<Identity<FontFamily>, List<RequestedFontFamily>>()
        fun fonts(key: RequestedFontFamily): List<Font>? {
            if (key in families) return families[key]
            val book = key.domain == FontSourceDomain.Book
            // 常规字体仍走清单校验和平台加载，失败时保留完整字体族的回退顺序。
            val regular = if (!book && key.name == "builtin_song" && regularSong != null) resolve(regularSong) else null
            val result = regular?.let { listOf(it) } ?: (if (book) faces else applicationFaces)[key.name]
                ?.let { family(it, weights, key.domain, applicationFaces, resolve) }
            families[key] = result
            return result
        }
        val resolveNames: (List<String>) -> FontFamily? = { names ->
            val keys = names.map(String::lowercase)
            if (keys !in resolved) {
                val primary = keys.firstOrNull()?.takeIf { it in faces }?.let { fonts(RequestedFontFamily(it, FontSourceDomain.Book, null)) }
                val localPrimary = "builtin_hei".takeIf { primary?.isNotEmpty() == true && primary.all { it is LocalBookFont && it.selection.alias == "builtin_hei" } }
                val plan = applicationFonts?.takeIf { hostFamilies.isEmpty() }?.let { FrozenFontRequest(names, faces.keys, localPrimary) }
                val candidates = requestedFamilies(names, plan?.sequence ?: keys, faces.keys)
                val visited = mutableMapOf<RequestedFontFamily, Boolean>()
                var limitation: String? = null
                resolved[keys] = resolveFamily(candidates, styles, { limitation = it }) { key ->
                    fonts(key).also { visited[key] = it?.any { font -> font !is LocalBookFont || font.available } == true }
                } ?: if (plan?.primary == "builtin_hei") FontFamily.SansSerif else null
                if (fontRunClusters != null && candidates.size > 1) resolved[keys]?.let { family ->
                    requests[Identity(family)] = candidates
                }
                record(BookFontResolution(names.toList(), plan?.sequence ?: names.toList(),
                    candidates.filter { visited[it] == true }.map { it.name },
                    candidates.filter { it.generic == null && (it.name !in (if (it.domain == FontSourceDomain.Book) faces else applicationFaces) || visited[it] == false) }.map { it.name },
                    candidates.filter { it.name in (if (it.domain == FontSourceDomain.Book) faces else applicationFaces) && it !in visited }.map { it.name },
                    candidates.filter { it in visited }.flatMap { families[it].orEmpty().filterIsInstance<LocalBookFont>().map { it.selection } }.distinct(), limitation), 100f)
            }
            resolved[keys]
        }
        val clusters = fontRunClusters ?: return resolveNames
        return object : FontRunResolver {
            override val supportsFontRuns = true
            override fun clusterEnds(text: String) = clusters(text)
            override fun invoke(names: List<String>) = resolveNames(names)
            override fun facesFor(family: FontFamily, weight: FontWeight, style: FontStyle): List<FontRunFace> {
                val candidates = requests[Identity(family)] ?: return emptyList()
                return portableFaces(candidates, weight, style, ::fonts)
            }
        }
    }

    /** 没有系统字体查询接口时只投影可确认覆盖的文件族，缺字继续使用平台原生回退。 */
    private fun portableFaces(
        candidates: List<RequestedFontFamily>, weight: FontWeight, style: FontStyle,
        fonts: (RequestedFontFamily) -> List<Font>?,
    ): List<FontRunFace> = buildList {
        for (key in candidates) {
            if (key.generic != null) {
                // 平台 cursive 常仅有拉丁字形。书内字体优先，汉字缺字时使用随应用提供的宋体。
                if (key.generic == FontFamily.Cursive && applicationFonts != null) {
                    val song = RequestedFontFamily("builtin_song", FontSourceDomain.Application, null, implicit = true)
                    val fallback by lazy(LazyThreadSafetyMode.NONE) { fonts(song)?.matching(weight, style)?.let { FontFamily(it) } }
                    add(FontRunFace({ checkNotNull(fallback) }, { point ->
                        (point in 0x3400..0x9fff || point in 0x20000..0x323af) && fallback != null
                    }))
                }
                add(FontRunFace({ key.generic }, { true }))
                break
            }
            val selected by lazy(LazyThreadSafetyMode.NONE) {
                fonts(key)?.matching(weight, style)?.let { font ->
                    if (font is LocalBookFont) return@let listOf(font).asFamily {}?.let { family ->
                        FontRunFace({ family }, { font.selection.defaultCovered })
                    }
                    val coverage = loaded.values.firstOrNull { it.loaded?.font === font }?.loaded?.covers
                    val family = FontFamily(font)
                    FontRunFace({ family }, coverage ?: { true })
                }
            }
            add(FontRunFace({ checkNotNull(selected).family() }, { point -> selected?.covers(point) == true }))
        }
    }

    private fun requestedFamilies(names: List<String>, sequence: List<String>, bookFamilies: Set<String>) =
        sequence.mapIndexed { index, name ->
            val key = name.lowercase()
            val book = applicationFonts == null || (index < names.size && names[index].lowercase() in bookFamilies)
            // 后备列表里的通用黑体不能被映射后的空别名跳过，否则会先加载应用追加的宋体。
            if (index > 0 && !book && key == "builtin_hei" && names.getOrNull(index).equals("sans-serif", true) &&
                applicationFonts?.faces?.none { it.family.equals(key, true) } == true
            ) return@mapIndexed RequestedFontFamily("sans-serif", FontSourceDomain.Application, FontFamily.SansSerif)
            RequestedFontFamily(key, if (book) FontSourceDomain.Book else FontSourceDomain.Application,
                if (key in hostFamilies || book && key in bookFamilies) null else key.genericFamily(),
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

    /** macOS 完整能力路径；其他平台保留既有组链边界。 */
    private inner class FrozenChapterFonts(
        chapter: StyledChapter, private val record: (BookFontResolution, Float) -> Unit,
        private val acquire: (FontSourceKey) -> Font?,
    ) : FontRunResolver {
        private val book = chapter.fontFaces.groupBy { it.family.lowercase() }
        private val application = applicationFonts?.faces.orEmpty().groupBy { it.family.lowercase() }
        private val styles = chapter.root.fontStyleUsage().styles
        private val weights = styles.mapTo(hashSetOf()) { it.first.weight }
        private val families = mutableMapOf<Pair<String, FontSourceDomain>, List<Font>>()
        private val resolved = mutableMapOf<FontFamilyRequest, FontFamily?>()
        private val declarations = mutableMapOf<FontFamily, FontFamilyRequest>()

        fun requestFor(family: FontFamily): FontFamilyRequest? = declarations[family]

        override val supportsFontRuns get() = fontRunClusters != null
        override fun clusterEnds(text: String): List<Int> = checkNotNull(fontRunClusters).invoke(text)
        override fun invoke(names: List<String>): FontFamily? = resolve(names, 100f)

        override fun facesFor(family: FontFamily, weight: FontWeight, style: FontStyle): List<FontRunFace> {
            val request = declarations[family] ?: return emptyList()
            val names = request.names
            val selected = names.associateWith { fonts(it, FontSourceDomain.Book).matching(weight, style) }
            val native = names.map { (selected[it] as? LocalBookFont)?.selection?.alias ?: it }
            val registered = selected.filterValues { it != null && it !is LocalBookFont && it !is UnloadedBookFont }
                .keys.mapTo(hashSetOf(), String::lowercase)
            registered.addAll(hostFamilies)
            return FrozenFontRequest(native, registered).sequence.mapIndexed { index, name ->
                val declared = names.getOrNull(index)?.let(selected::get)
                val actual = when (declared) {
                    is LocalBookFont -> declared.fonts.matching(weight, style)
                    is UnloadedBookFont -> null
                    else -> declared
                } ?: fonts(name, FontSourceDomain.Application).matching(weight, style)
                // local 的注册 face 没有书内 cmap，固定语义使用其 defaultCovered。
                val coverage = if (declared is LocalBookFont) null else
                    loaded.values.firstOrNull { it.loaded?.font == actual && actual != null }?.loaded?.covers
                val defaultCovered = (declared as? LocalBookFont)?.selection?.defaultCovered ?: (name != "builtin_kai")
                val single = names.getOrNull(index)?.takeIf { declared != null && declared !is UnloadedBookFont } ?: name
                FontRunFace({ resolve(listOf(single), request.stretch) ?: listOf(single).composeFamily() },
                    coverage ?: { defaultCovered })
            }
        }

        override fun xHeightRatio(familyNames: List<String>, weight: FontWeight, style: FontStyle): Float? {
            val primary = familyNames.firstOrNull() ?: return null
            val declared = fonts(primary, FontSourceDomain.Book).matching(weight, style)
            if (declared != null && declared !is LocalBookFont && declared !is UnloadedBookFont) {
                return loaded.values.firstOrNull { it.loaded?.font == declared }?.xHeightRatio
            }
            // 冻结 getter 先按 run 选择 native face，再查询指标；此时尚未映射
            // serif 等输入别名，也不扫描绘制回退链。local 宋体已是 native 规范名。
            val native = (declared as? LocalBookFont)?.selection?.alias ?: primary
            if (native.trim().equals("builtin_song", ignoreCase = true)) return .514f
            if (declared is LocalBookFont || declared is UnloadedBookFont) return null
            val actual = fonts(primary, FontSourceDomain.Application).matching(weight, style) ?: return null
            return loaded.values.firstOrNull { it.loaded?.font == actual }?.xHeightRatio
        }

        override fun primaryFace(familyNames: List<String>, weight: FontWeight, style: FontStyle): PunctuationFontFace? {
            val primary = familyNames.firstOrNull() ?: return null
            val declared = fonts(primary, FontSourceDomain.Book).matching(weight, style)
            val actual = when (declared) {
                is LocalBookFont -> declared.fonts.matching(weight, style)
                is UnloadedBookFont -> null
                else -> declared
            }
            if (actual != null) return loaded.values.firstOrNull { it.loaded?.font === actual }?.punctuationFace
            if (declared is LocalBookFont || declared is UnloadedBookFont) return null
            val applicationFont = fonts(primary, FontSourceDomain.Application).matching(weight, style) ?: return null
            return loaded.values.firstOrNull { it.loaded?.font === applicationFont }?.punctuationFace
        }

        private fun fonts(name: String, domain: FontSourceDomain): List<Font> = families.getOrPut(name.lowercase() to domain) {
            (if (domain == FontSourceDomain.Book) book else application)[name.lowercase()]
                ?.let { family(it, weights, domain, application, acquire) }.orEmpty()
        }

        override fun resolve(names: List<String>, stretch: Float): FontFamily? {
            val key = FontFamilyRequest(names.map(String::lowercase), stretch)
            if (key in resolved) return resolved[key]
            val bookFaces = names.associateWith { fonts(it, FontSourceDomain.Book) }
            val variants = styles.map { (weight, style) -> variant(names, bookFaces, weight, style) }
            val chain = BookFontChain(emptyList(), null, styles,
                variantFaces = variants.associate { it.first to it.second }, stretch = stretch)
            val result = checkNotNull(buildChain).invoke(chain)
            val reports = variants.map { it.third }
            record(BookFontResolution(names.toList(), reports.firstOrNull()?.requested.orEmpty(),
                reports.flatMap { it.loaded }.distinct(), reports.flatMap { it.unresolved }.distinct(), emptyList(),
                bookFaces.values.flatten().filterIsInstance<LocalBookFont>().map { it.selection }.distinct(),
                chain.limitation, reports), stretch)
            resolved[key] = result
            if (result != null) declarations[result] = FontFamilyRequest(names.toList(), stretch)
            return result
        }

        private fun variant(
            names: List<String>, bookFaces: Map<String, List<Font>>, weight: FontWeight, style: FontStyle,
        ): Triple<Pair<FontWeight, FontStyle>, List<Font>, BookFontVariantResolution> {
            val selected = bookFaces.mapValues { (_, faces) -> faces.matching(weight, style) }
            val nativeNames = names.map { name -> (selected[name] as? LocalBookFont)?.selection?.alias ?: name }
            val registered = bookFaces.filterValues { it.isNotEmpty() }.keys
                .filter { selected[it] !is LocalBookFont }.mapTo(hashSetOf(), String::lowercase)
            registered.addAll(hostFamilies)
            val requested = FrozenFontRequest(nativeNames, registered).sequence
            val actual = mutableListOf<Font>()
            val loaded = mutableListOf<String>()
            val missing = mutableListOf<String>()
            val systems = mutableListOf<BookSystemFontResolution>()
            requested.forEachIndexed { index, name ->
                val declared = names.getOrNull(index)?.let(selected::get)
                val font = resolveFace(declared, name, weight, style, systems)
                if (font == null) missing += name else { actual += font; loaded += name }
            }
            return Triple(weight to style, actual, BookFontVariantResolution(weight.weight, style, requested, loaded, missing, systems))
        }

        private fun resolveFace(
            declared: Font?, name: String, weight: FontWeight, style: FontStyle,
            systems: MutableList<BookSystemFontResolution>,
        ): Font? {
            if (declared is UnloadedBookFont) return null
            if (declared is LocalBookFont) {
                if (!declared.selection.defaultCovered) return null
                declared.fonts.matching(weight, style)?.let { return it }
            } else if (declared != null) return declared
            fonts(name, FontSourceDomain.Application).matching(weight, style)?.let { return it }
            val system = checkNotNull(systemFont).invoke(name, weight, style)
            systems += BookSystemFontResolution(name, system?.family)
            return system?.font
        }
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
        var pendingAlias: String? = null
        for (source in face.sources) when (source) {
            is CssFontSource.Resource -> {
                if (source.isUnsupportedFormat) continue
                val key = request.copy(path = source.path)
                resolve(key)?.let { return it }
                if (systemFont != null && loaded[key]?.readable == true) return UnloadedBookFont(request.weight, request.style)
            }
            is CssFontSource.Local -> {
                val alias = FrozenFontRequest.localAlias(source.name) ?: continue
                if (FrozenFontRequest.approximateLocalAlias(source.name) || alias == "builtin_kai") {
                    if (pendingAlias == null) pendingAlias = alias
                } else return localFont(face, alias, request, applicationFaces, resolve)
            }
        }
        return pendingAlias?.let { localFont(face, it, request, applicationFaces, resolve) }
    }

    private fun localFont(
        face: CssFontFace, alias: String, request: FontSourceKey,
        applicationFaces: Map<String, List<CssFontFace>>, resolve: (FontSourceKey) -> Font?,
    ): LocalBookFont {
        val sources = linkedMapOf<FontSourceKey, Font>()
        if (alias == "builtin_song" || systemFont != null) for (asset in applicationFaces[alias].orEmpty()) {
            val assetStyle = if (asset.style == CssFontFaceStyle.Normal) FontStyle.Normal else FontStyle.Italic
            for (resource in asset.sources.filterIsInstance<CssFontSource.Resource>()) {
                val key = FontSourceKey(resource.path, FontWeight(asset.weight.first), assetStyle, false, FontSourceDomain.Application)
                resolve(key)?.let { sources[key] = it; break }
            }
        }
        return LocalBookFont(BookFontLocalResolution(face.family, alias, face.weight, face.style,
            sources.keys.toList(), alias != "builtin_kai"), sources.values.toList(), request.weight, request.style)
    }

    private fun acquire(key: FontSourceKey, owner: MutableSet<FontSourceKey>, readFont: (String) -> EpubFont?): Font? {
        checkOpen()
        if (key in owner) return loaded.getValue(key).loaded?.font
        val source = loaded.getOrPut(key) { loadSource(key, readFont) }
        // 读取或平台加载被取消时，不能留下未取得引用的 key。
        owner.add(key)
        source.references++
        return source.loaded?.font
    }

    private fun loadSource(key: FontSourceKey, readFont: (String) -> EpubFont?): FontSource {
        val pool = applicationFonts?.assetsPool?.takeIf { key.domain == FontSourceDomain.Application }
        return pool?.source(key) { createSource(key, readFont, key.path) } ?: createSource(key, readFont, null)
    }

    private fun createSource(key: FontSourceKey, readFont: (String) -> EpubFont?, assetPath: String?): FontSource {
        val book = key.domain == FontSourceDomain.Book
        val resource = when (key.domain) {
            FontSourceDomain.Application -> ActiveFontResource(applicationFonts?.readFont(key.path))
            FontSourceDomain.Book -> bookResources[key.path] ?: readBookResource(key.path, readFont)
        }
        val supported = resource.supported
        val font = supported?.let { loadFont(BookFontRequest(it, key.weight, key.style, key.variable, assetPath)) }
        if (book && font != null && font.covers == null) font.covers = coverageOf(resource)
        val parsed = supported?.let(inspections::inspect)
        if (book) {
            bookResources[key.path] = resource
            resource.variants++
        }
        return FontSource(font, if (font == null) 0 else checkNotNull(supported).bytes.size.toLong(),
            resource.readable, resource.digest, parsed?.xHeight, parsed?.punctuation)
    }

    private fun coverageOf(resource: ActiveFontResource): ((Int) -> Boolean)? {
        val digest = resource.digest ?: return resource.coverage
        if (coverages.containsKey(digest)) return coverages[digest]
        val coverage = resource.coverage
        if (coverages.size >= 16) coverages.remove(coverages.keys.first())
        coverages[digest] = coverage
        return coverage
    }

    internal val coverageCacheCount: Int get() = gate.withLock { coverages.size }

    private fun readBookResource(path: String, readFont: (String) -> EpubFont?): ActiveFontResource {
        val data = try {
            readFont(path)?.let { FontResourceData(it.bytes, it.mediaType) }
        } catch (error: CancellationException) { throw error } catch (_: Exception) { null }
        return ActiveFontResource(data)
    }

    /** 终止新解析并归还兼容引用，正式 lease 最后归还时才释放来源。 */
    fun close() {
        gate.withLock {
            if (closed) return@withLock
            closed = true
            coverages.clear()
            releaseSources(legacySources)
        }
    }

    private fun releaseSources(owner: MutableSet<FontSourceKey>) {
        for (key in owner) {
            val source = loaded[key] ?: continue
            if (--source.references == 0) {
                loaded.remove(key)
                if (key.domain == FontSourceDomain.Book && --bookResources.getValue(key.path).variants == 0) {
                    bookResources.remove(key.path)
                }
                source.loaded?.release?.invoke()
            }
        }
        owner.clear()
    }
}

/** 已取得的 face 回调也受租约约束，不能从缓存路径绕过关闭门。 */
private fun guardedFontResolver(
    resolver: (List<String>) -> FontFamily?, checkOpen: () -> Unit,
): (List<String>) -> FontFamily? {
    if (resolver !is FontRunResolver) return { names -> checkOpen(); resolver(names) }
    return object : FontRunResolver {
        override val supportsFontRuns: Boolean get() { checkOpen(); return resolver.supportsFontRuns }
        override fun invoke(names: List<String>): FontFamily? { checkOpen(); return resolver(names) }
        override fun resolve(names: List<String>, stretch: Float): FontFamily? {
            checkOpen()
            return resolver.resolve(names, stretch)
        }
        override fun clusterEnds(text: String): List<Int> { checkOpen(); return resolver.clusterEnds(text) }
        override fun facesFor(family: FontFamily, weight: FontWeight, style: FontStyle): List<FontRunFace> {
            checkOpen()
            return resolver.facesFor(family, weight, style).map { face ->
                FontRunFace({ checkOpen(); face.family() }, { point -> checkOpen(); face.covers(point) })
            }
        }
        override fun xHeightRatio(families: List<String>, weight: FontWeight, style: FontStyle): Float? {
            checkOpen()
            return resolver.xHeightRatio(families, weight, style)
        }
        override fun primaryFace(families: List<String>, weight: FontWeight, style: FontStyle): PunctuationFontFace? {
            checkOpen()
            return resolver.primaryFace(families, weight, style)
        }
    }
}

private fun StringBuilder.dependencyPart(value: String) { append(value.length).append(':').append(value).append(';') }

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

private fun List<Font>.matching(weight: FontWeight, style: FontStyle): Font? =
    filter { it.style == style }.ifEmpty { this }.minByOrNull { fontWeightOrder(it.weight.weight, weight.weight) }

private val nativeBookFontTypes = setOf("font/otf", "font/ttf", "font/collection")

private fun String.genericFamily(): FontFamily? = listOf(this).composeFamily().takeUnless { it == FontFamily.Default }

private data class ChapterFontStyleUsage(
    val styles: Set<Pair<FontWeight, FontStyle>>,
    val onlyNormal400: Boolean,
)

/** 一次遍历同时收集实际字重，并保守排除独立首字、首行和伪元素样式。 */
private fun StyledElement.fontStyleUsage(): ChapterFontStyleUsage {
    val styles = linkedSetOf<Pair<FontWeight, FontStyle>>()
    var onlyNormal400 = true
    fun visit(node: StyledElement) {
        if (node.style.display == CssDisplay.None) return
        val style = node.style
        styles += FontWeight(style.fontWeight) to if (style.italic) FontStyle.Italic else FontStyle.Normal
        if (node.source != StyledElementSource.Document || node.firstLetterStyle != null ||
            style.firstLine != null || style.fontWeight != 400 || style.italic
        ) onlyNormal400 = false
        for (child in node.children) if (child is StyledElement) visit(child)
    }
    visit(this)
    return ChapterFontStyleUsage(styles, onlyNormal400)
}
