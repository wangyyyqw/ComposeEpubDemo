package dev.composeepub.demo.css

import dev.composeepub.demo.epub.resolveEpubPath

enum class CssFontFaceStyle { Normal, Italic, Oblique }

sealed interface CssFontSource {
    /** 声明中的 URL 或解析后的 EPUB 包内路径，以及可选的格式提示。 */
    data class Resource(val path: String, val format: String? = null) : CssFontSource {
        val isUnsupportedFormat: Boolean
            get() = format?.lowercase() in unsupportedFontFormats
    }

    data class Local(val name: String, internal val format: String? = null) : CssFontSource
}

private val unsupportedFontFormats = setOf("woff", "woff2", "ttc", "collection")

/** 单条 @font-face 描述符，sources 保留声明的回退顺序。 */
data class CssFontFace(
    val family: String,
    val sources: List<CssFontSource>,
    val weight: IntRange = 400..400,
    val style: CssFontFaceStyle = CssFontFaceStyle.Normal,
    /** 注册身份需要区分原始地址和包内命中路径。描述符不完整时不推断身份。 */
    internal val declaredSources: List<CssFontSource>? = sources,
    internal val basePath: String = "",
) {
    /** 按声明顺序试用包内来源。acceptFormat 可在读字节前过滤格式，decode 返回 null 时继续。 */
    fun <T : Any> firstBookSource(
        loadResource: (String) -> ByteArray?,
        acceptFormat: (String?) -> Boolean = { true },
        decode: (CssFontSource.Resource, ByteArray) -> T?,
    ): T? {
        for (source in sources) {
            if (source !is CssFontSource.Resource || !acceptFormat(source.format)) continue
            val bytes = loadResource(source.path) ?: continue
            if (bytes.isEmpty()) continue
            decode(source, bytes)?.let { return it }
        }
        return null
    }
}

internal fun parseFontFace(path: String, block: String, checkCancellation: () -> Unit = {}): CssFontFace? {
    var family: String? = null
    var sources = emptyList<CssFontSource>()
    var declared: List<CssFontSource>? = null
    var ranges: List<IntRange>? = null
    var weight = 400..400
    var style = CssFontFaceStyle.Normal
    for ((name, value, important) in rawCssDeclarations(block, checkCancellation)) {
        checkCancellation()
        if (important) continue
        when (name) {
            "font-family" -> cssFontFamilies(value)?.singleOrNull()?.takeIf { it.isNotBlank() }?.let { family = it }
            "src" -> fontSources(path, value, checkCancellation)?.let {
                sources = it.first
                declared = it.second
            }
            "unicode-range" -> unicodeRanges(value, checkCancellation)?.let { ranges = it }
            "font-weight" -> fontFaceWeight(value.lowercase(), checkCancellation)?.let { weight = it }
            "font-style" -> when (value.lowercase()) {
                "normal" -> style = CssFontFaceStyle.Normal
                "italic" -> style = CssFontFaceStyle.Italic
                "oblique" -> style = CssFontFaceStyle.Oblique
                else -> Unit
            }
        }
    }
    checkCancellation()
    val name = family ?: return null
    if (sources.isEmpty()) return null
    val resolved = ranges?.let { SubsetSources(sources, it) } ?: sources
    return CssFontFace(name, resolved, weight, style, declared.takeIf { ranges == null }, path)
}

// 分片跟随解析后的来源列表，保留既有构造器、copy 及原始来源的注册约定。
private class SubsetSources(
    private val sources: List<CssFontSource>, val ranges: List<IntRange>,
) : AbstractList<CssFontSource>() {
    override val size get() = sources.size
    override fun get(index: Int) = sources[index]
}

internal val CssFontFace.unicodeRanges: List<IntRange>? get() = (sources as? SubsetSources)?.ranges

private val unicodeRangeToken = Regex("""[uU]\+([a-fA-F0-9]{0,6})(?:([?]{1,6})|-([a-fA-F0-9]{1,6}))?""")

private fun unicodeRanges(value: String, checkCancellation: () -> Unit): List<IntRange>? {
    val ranges = value.cssSplit(",", checkCancellation).map { part ->
        checkCancellation()
        val match = unicodeRangeToken.matchEntire(part.cssTrim()) ?: return null
        val (start, wildcard, end) = match.destructured
        if (start.length + wildcard.length !in 1..6) return null
        val low = (start + "0".repeat(wildcard.length)).toInt(16)
        val high = end.ifEmpty { start + "f".repeat(wildcard.length) }.toInt(16)
        if (high !in low..0x10ffff) return null
        low..high
    }
    val merged = mutableListOf<IntRange>()
    for (range in ranges.sortedBy { it.first }) {
        val last = merged.lastOrNull()
        if (last == null || range.first > last.last + 1) merged += range
        else merged[merged.lastIndex] = last.first..maxOf(last.last, range.last)
    }
    return merged.takeIf { it.isNotEmpty() }
}

private fun fontFaceWeight(value: String, checkCancellation: () -> Unit): IntRange? {
    val words = value.cssWords(checkCancellation)
    if (words.size !in 1..2) return null
    val start = cssFontWeight(words.first()) as? Int ?: return null
    val end = cssFontWeight(words.last()) as? Int ?: return null
    return (start..end).takeUnless { it.isEmpty() }
}

private fun fontSources(
    path: String, value: String, checkCancellation: () -> Unit,
): Pair<List<CssFontSource>, List<CssFontSource>?>? {
    val items = value.cssSplit(",", checkCancellation)
    val raw = items.mapNotNull {
        checkCancellation()
        fontSource(it.cssTrim(), checkCancellation)
    }
    val resolved = raw.mapNotNull { source ->
        checkCancellation()
        when (source) {
            is CssFontSource.Resource -> resolveEpubPath(path, source.path)?.let { source.copy(path = it) }
            // local 格式提示只参与注册摘要，不改变正式解析器的别名选择。
            is CssFontSource.Local -> if (source.format == null) source else CssFontSource.Local(source.name)
        }
    }
    if (resolved.isEmpty()) return null
    return resolved to raw.takeIf { it.size == items.size && it.size == resolved.size }
}

private fun fontSource(source: String, checkCancellation: () -> Unit): CssFontSource? {
    val cursor = CssCursor(source, checkCancellation)
    return when (cursor.identifier()?.lowercase()) {
        "url" -> {
            val href = cursor.urlArgument()?.takeIf { it.isNotBlank() && it.first() !in "#?" } ?: return null
            cursor.skipSpace()
            val format = if (cursor.next != null) fontFormat(cursor) ?: return null else null
            CssFontSource.Resource(href, format)
        }
        "local" -> {
            val name = cursor.group('(', ')')?.let(::cssFontFamilies)?.singleOrNull() ?: return null
            cursor.skipSpace()
            val format = if (cursor.next != null) fontFormat(cursor) ?: return null else null
            name.takeIf { it.isNotBlank() }?.let { CssFontSource.Local(it, format) }
        }
        else -> null
    }
}

private fun fontFormat(cursor: CssCursor): String? {
    if (!cursor.identifier().equals("format", ignoreCase = true)) return null
    val argument = CssCursor(cursor.group('(', ')')?.cssTrim() ?: return null, cursor.checkCancellation)
    val format = argument.string() ?: argument.identifier() ?: return null
    return format.lowercase().takeIf { it.isNotBlank() && argument.next == null && cursor.next == null }
}
