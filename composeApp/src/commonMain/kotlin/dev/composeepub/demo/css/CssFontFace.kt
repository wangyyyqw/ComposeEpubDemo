package dev.composeepub.demo.css

import dev.composeepub.demo.epub.resolveEpubPath

enum class CssFontFaceStyle { Normal, Italic, Oblique }

sealed interface CssFontSource {
    /** 已按声明所在样式表解析的 EPUB 包内路径，以及可选的格式提示。 */
    data class Resource(val path: String, val format: String? = null) : CssFontSource {
        val isUnsupportedFormat: Boolean
            get() = format?.lowercase() in unsupportedFontFormats
    }

    data class Local(val name: String) : CssFontSource
}

private val unsupportedFontFormats = setOf("woff", "woff2", "ttc", "collection")

/** 单条 @font-face 描述符，sources 保留声明的回退顺序。 */
data class CssFontFace(
    val family: String,
    val sources: List<CssFontSource>,
    val weight: IntRange = 400..400,
    val style: CssFontFaceStyle = CssFontFaceStyle.Normal,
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
    var weight = 400..400
    var style = CssFontFaceStyle.Normal
    for ((name, value, important) in rawCssDeclarations(block, checkCancellation)) {
        checkCancellation()
        if (important) continue
        when (name) {
            "font-family" -> cssFontFamilies(value)?.singleOrNull()?.takeIf { it.isNotBlank() }?.let { family = it }
            "src" -> value.cssSplit(",", checkCancellation).mapNotNull {
                checkCancellation()
                val source = fontSource(path, it.cssTrim(), checkCancellation)
                checkCancellation()
                source
            }
                .takeIf { it.isNotEmpty() }?.let { sources = it }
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
    return sources.takeIf { it.isNotEmpty() }?.let { CssFontFace(name, it, weight, style) }
}

private fun fontFaceWeight(value: String, checkCancellation: () -> Unit): IntRange? {
    val words = value.cssWords(checkCancellation)
    if (words.size !in 1..2) return null
    val start = cssFontWeight(words.first()) as? Int ?: return null
    val end = cssFontWeight(words.last()) as? Int ?: return null
    return (start..end).takeUnless { it.isEmpty() }
}

private fun fontSource(path: String, source: String, checkCancellation: () -> Unit): CssFontSource? {
    val cursor = CssCursor(source, checkCancellation)
    return when (cursor.identifier()?.lowercase()) {
        "url" -> {
            val href = cursor.urlArgument()?.takeIf { it.isNotBlank() && it.first() !in "#?" } ?: return null
            val target = resolveEpubPath(path, href) ?: return null
            cursor.skipSpace()
            val format = if (cursor.next != null) fontFormat(cursor) ?: return null else null
            CssFontSource.Resource(target, format)
        }
        "local" -> {
            val name = cursor.group('(', ')')?.let(::cssFontFamilies)?.singleOrNull() ?: return null
            cursor.skipSpace()
            // local 先按别名选择，合法 format 提示不改变其输入身份。
            if (cursor.next != null && fontFormat(cursor) == null) return null
            name.takeIf { it.isNotBlank() }?.let { CssFontSource.Local(it) }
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
