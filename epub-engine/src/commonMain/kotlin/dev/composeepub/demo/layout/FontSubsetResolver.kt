package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontFaceStyle.Italic
import dev.composeepub.demo.css.CssFontFaceStyle.Normal
import dev.composeepub.demo.css.CssFontFaceStyle.Oblique
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.unicodeRanges
import dev.composeepub.demo.concurrent.ReaderLock

internal data class FontVariant(val weight: FontWeight, val style: FontStyle, val stretch: Float)

internal class SubsetFont(
    val family: FontFamily,
    val covers: ((Int) -> Boolean)?,
    val punctuation: PunctuationFontFace?,
    val xHeight: Float?,
)

/** 分片必须按原始族名选择。平台可能把多个尚未命中的族都映射成同一个默认字体。 */
internal class FontSubsetResolver(
    private val base: (List<String>) -> FontFamily?,
    private val book: Map<String, List<CssFontFace>>,
    private val split: Set<String>,
    private val checkOpen: () -> Unit,
    private val lock: ReaderLock? = null,
    private val load: (CssFontFace, FontVariant) -> SubsetFont?,
) : FontRunResolver {
    private val original = base as? FontRunResolver
    private val runs = mutableMapOf<Pair<List<String>, FontVariant>, List<FontRunFace>>()
    private val selected = mutableMapOf<FontFamily, SubsetFont>()

    private fun <T> locked(block: () -> T): T = if (lock == null) block() else lock.withLock(block)

    override val supportsFontRuns get() = locked { checkOpen().let { original?.supportsFontRuns == true } }
    override fun clusterEnds(text: String): List<Int> = locked {
        checkOpen()
        if (supportsFontRuns) checkNotNull(original).clusterEnds(text)
        else justifyGraphemeBoundaries(text) {}.drop(1)
    }

    override fun invoke(names: List<String>) = resolve(names, 100f)

    override fun resolve(names: List<String>, stretch: Float): FontFamily? = locked {
        // 常规单族 API 无字符信息，基础字形不能借用任何受限分片。
        val ranged = names.any { name -> book[name.lowercase()]?.any { it.unicodeRanges != null } == true }
        val fallback = if (ranged) names.filterNot { it.lowercase() in book } else names
        if (original == null) base(fallback) else original.resolve(fallback, stretch)
    }

    override fun facesFor(family: FontFamily, weight: FontWeight, style: FontStyle): List<FontRunFace> = locked {
        checkOpen()
        val faces = original?.facesFor(family, weight, style).orEmpty()
        if (lock == null) faces else faces.map { face ->
            FontRunFace({ locked { face.family() } }, { point -> locked { face.covers(point) } })
        }
    }

    override fun xHeightRatio(families: List<String>, weight: FontWeight, style: FontStyle): Float? = locked {
        val faces = faces(families, FontVariant(weight, style, 100f))
            ?: return@locked original?.xHeightRatio(families, weight, style)
        val x = faces.firstOrNull { it.covers('x'.code) } ?: return@locked null
        selected[x.family()]?.xHeight
    }

    override fun primaryFace(families: List<String>, weight: FontWeight, style: FontStyle): PunctuationFontFace? = locked {
        checkOpen()
        if (families.firstOrNull()?.lowercase() in split) return@locked null
        original?.primaryFace(families, weight, style)
    }

    fun punctuation(family: FontFamily?): PunctuationFontFace? = locked { selected[family]?.punctuation }

    fun project(text: String, css: CssStyle, checkCancellation: () -> Unit = {}): AnnotatedString? = locked {
        if (text.isEmpty()) return@locked null
        val faces = faces(css) ?: return@locked null
        val builder = AnnotatedString.Builder(text)
        builder.projectFontRange(text, 0, faces, original?.takeIf { it.supportsFontRuns }, checkCancellation)
        builder.toAnnotatedString()
    }

    fun faces(css: CssStyle): List<FontRunFace>? = locked {
        faces(css.fontFamilies, FontVariant(
            FontWeight(css.fontWeight), if (css.italic) FontStyle.Italic else FontStyle.Normal, css.fontStretch,
        ))
    }

    private fun faces(names: List<String>, variant: FontVariant): List<FontRunFace>? = locked {
        checkOpen()
        if (names.none { it.lowercase() in split }) return@locked null
        runs.getOrPut(names to variant) {
            buildList {
                for (name in names) {
                    val family = book[name.lowercase()]
                    if (family != null) {
                        for (face in family.matchingFaces(variant)) add(candidate(face, variant))
                    } else {
                        add(platformFace(name, variant))
                        if (listOf(name).composeFamily() != FontFamily.Default) break
                    }
                }
            }
        }
    }

    private fun platformFace(name: String, variant: FontVariant): FontRunFace {
        val face by lazy(LazyThreadSafetyMode.NONE) {
            val names = listOf(name)
            val resolved = resolve(names, variant.stretch) ?: names.composeFamily()
            original?.facesFor(resolved, variant.weight, variant.style)?.firstOrNull()
                ?: FontRunFace({ resolved }, { resolved != FontFamily.Default })
        }
        return FontRunFace(
            { locked { checkOpen(); face.family() } },
            { point -> locked { checkOpen(); face.covers(point) } },
        )
    }

    private fun candidate(face: CssFontFace, variant: FontVariant): FontRunFace {
        val ranges = face.unicodeRanges
        val font by lazy(LazyThreadSafetyMode.NONE) {
            load(face, variant)?.also { selected[it.family] = it }
        }
        return FontRunFace(
            family = { locked { checkOpen(); checkNotNull(font).family } },
            covers = { point ->
                locked {
                    checkOpen()
                    val permitted = ranges == null || ranges.binarySearch {
                        when {
                            point < it.first -> 1
                            point > it.last -> -1
                            else -> 0
                        }
                    } >= 0
                    permitted && font?.let { it.covers?.invoke(point) ?: true } == true
                }
            },
        )
    }
}

private fun List<CssFontFace>.matchingFaces(request: FontVariant): List<CssFontFace> {
    val order = if (request.style == FontStyle.Italic) listOf(Italic, Oblique, Normal) else listOf(Normal, Oblique, Italic)
    val style = order.first { candidate -> any { it.style == candidate } }
    val styled = asReversed().filter { it.style == style }
    val requested = request.weight.weight
    val best = styled.map { requested.coerceIn(it.weight) }.minBy { fontWeightOrder(it, requested) }
    return styled.filter { requested.coerceIn(it.weight) == best }
}

internal fun fontWeightOrder(candidate: Int, requested: Int): Int = when {
    requested in 400..500 && candidate in requested..500 -> candidate - requested
    requested in 400..500 && candidate < requested -> 1000 + requested - candidate
    requested in 400..500 -> 2000 + candidate - requested
    requested < 400 && candidate <= requested || requested > 500 && candidate >= requested -> kotlin.math.abs(candidate - requested)
    else -> 1000 + kotlin.math.abs(candidate - requested)
}

internal fun AnnotatedString.Builder.projectFontRange(
    local: String, start: Int, faces: List<FontRunFace>, runFonts: FontRunResolver?, checkCancellation: () -> Unit,
) {
    var offset = 0
    var runStart = 0
    var previous: FontRunFace? = null
    fun add(until: Int, face: FontRunFace?) {
        if (face !== previous) {
            previous?.let { addStyle(SpanStyle(fontFamily = it.family()), start + runStart, start + offset) }
            runStart = offset
            previous = face
        }
        offset = until
    }
    val ends = runFonts?.clusterEnds(local) ?: justifyGraphemeBoundaries(local, checkCancellation)
    for (end in ends) {
        if (end <= offset) continue
        checkCancellation()
        if (end == offset + 1) {
            add(end, faces.firstOrNull { it.covers(local[offset].code) })
            continue
        }
        val points = local.fontCodePoints(offset, end)
        val face = faces.firstOrNull { candidate -> points.all(candidate.covers) }
        if (face != null || points.size == 1) add(end, face) else {
            for (point in points) add(offset + if (point > 0xFFFF) 2 else 1, faces.firstOrNull { it.covers(point) })
        }
    }
    previous?.let { addStyle(SpanStyle(fontFamily = it.family()), start + runStart, start + offset) }
}

private fun String.fontCodePoints(start: Int, end: Int): List<Int> = buildList {
    var offset = start
    while (offset < end) {
        val first = this@fontCodePoints[offset++]
        add(if (first.isHighSurrogate() && offset < end && this@fontCodePoints[offset].isLowSurrogate()) {
            0x10000 + ((first.code - 0xD800) shl 10) + (this@fontCodePoints[offset++].code - 0xDC00)
        } else first.code)
    }
}
