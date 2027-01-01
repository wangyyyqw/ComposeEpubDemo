package dev.composeepub.demo.epub

import okio.Buffer

/** 仅保存普通文件路径；完成的章节与样式树不持有归档或读取回调。 */
class EpubResourcePaths internal constructor(
    entryPaths: List<String>,
    private val aliases: Map<String, String> = emptyMap(),
    private val declaredCoverPath: String? = null,
) {
    private val exact = entryPaths.toSet()
    private val lowercase = exact.groupBy(String::lowercase)
    private val byName = exact.groupBy { it.substringAfterLast('/') }

    /** 已恢复的资源键读取时按大小写精确匹配，不再次解释 URL 字符。 */
    internal fun containsExact(path: String): Boolean = path in exact

    /** 已规范化的完整路径只校正大小写，重名时不按文件名猜测。 */
    internal fun matchPathCase(path: String): String? =
        if (path in exact) path else lowercase[path.lowercase()]?.singleOrNull()

    /** 封面可直接引用声明资源的同目录窄版，不能用跨目录的同名插图代替。 */
    internal fun matchesDeclaredCover(basePath: String, href: String): Boolean {
        val cover = declaredCoverPath ?: return false
        val path = resolveEpubPath(basePath, href) ?: return false
        val key = if (path == cover || aliases[path] == cover) cover else {
            val stem = path.substringBeforeLast('.', "")
            val suffix = "~slim"
            if (!stem.endsWith(suffix, ignoreCase = true) || stem.dropLast(suffix.length) != cover.substringBeforeLast('.')) return false
            if (path !in exact || cover !in exact) return false
            path
        }
        return (resolveEpubImageForDisplay(basePath, href, this) as? EpubImageReference.Archive)?.key == key
    }

    /** 多看窄版只查同目录同名文件，允许扩展名大小写不同，不按文件名跨目录恢复。 */
    internal fun slimSiblings(path: String): List<String> {
        val dot = path.lastIndexOf('.')
        if (dot <= path.lastIndexOf('/')) return emptyList()
        val prefix = path.substring(0, dot) + "~slim."
        return listOf(path.substring(dot + 1), "jpg", "jpeg", "png", "webp", "gif", "bmp").mapNotNull { ext ->
            val name = prefix + ext
            if (name in exact) name else lowercase[name.lowercase()]?.singleOrNull()?.takeIf { it.startsWith(prefix) }
        }.distinct()
    }

    /** [basePath] 是来源文档路径；空值表示从归档根查找。缺失或有歧义时返回空值。 */
    internal fun resolve(basePath: String, href: String): String? {
        val normalizedBasePath = basePath.replace('\\', '/')
        val baseDirectory = when {
            normalizedBasePath.isEmpty() -> ""
            '/' in normalizedBasePath -> normalizedBasePath.substringBeforeLast('/')
            else -> "."
        }
        return resolveFromBase(baseDirectory, cleanResourceReference(href), normalizedBasePath.isNotEmpty())
    }

    /** [baseDirectory] 是归档内目录路径；与文档解析入口使用相同的索引恢复顺序。 */
    internal fun resolveFromDirectory(baseDirectory: String, href: String): String? =
        cleanResourceReference(baseDirectory).let { normalized ->
            resolveFromBase(normalized, cleanResourceReference(href), normalized.isNotEmpty())
        }

    private fun resolveFromBase(normalizedBaseDirectory: String, cleaned: String, hasBaseDirectory: Boolean): String? {
        if (cleaned.isEmpty()) return null
        val base = normalizedBaseDirectory.ifEmpty { "." }
        val decoded = decodeEpubResourceUrl(cleaned) ?: cleaned
        val candidates = if (cleaned.startsWith('/')) {
            listOf(normalizeResourcePath(cleaned), normalizeResourcePath(decoded))
        } else {
            listOf(normalizeResourcePath("$base/$cleaned"), normalizeResourcePath("$base/$decoded"),
                normalizeResourcePath(cleaned), normalizeResourcePath(decoded))
        }.distinct()
        for (candidate in candidates) if (candidate in exact) return candidate
        for (candidate in candidates) aliases[candidate]?.takeIf { it in exact }?.let { return it }
        for (candidate in candidates) lowercase[candidate.lowercase()]?.singleOrNull()?.let { return it }
        val matches = byName[candidates.first().substringAfterLast('/')]
            ?: byName[decoded.substringAfterLast('/')] ?: return null
        val sameDirectory = matches.filter { hasBaseDirectory && it.substringBeforeLast('/', ".") == base }
        return sameDirectory.singleOrNull() ?: if (sameDirectory.isEmpty()) matches.singleOrNull() else null
    }
}

/** 嗅探修复键沿用资源索引路径规则，生成相对包目录的原始与 URL 解码候选。 */
internal fun epubResourceRepairKeys(basePath: String, href: String): Set<String> {
    val normalizedBasePath = basePath.replace('\\', '/')
    val baseDirectory = when {
        normalizedBasePath.isEmpty() -> ""
        '/' in normalizedBasePath -> normalizedBasePath.substringBeforeLast('/')
        else -> "."
    }
    val cleaned = cleanResourceReference(href)
    if (cleaned.isEmpty()) return emptySet()
    val decoded = decodeEpubResourceUrl(cleaned) ?: cleaned
    val base = baseDirectory.ifEmpty { "." }
    return if (cleaned.startsWith('/')) {
        setOf(normalizeResourcePath(cleaned), normalizeResourcePath(decoded))
    } else {
        setOf(normalizeResourcePath("$base/$cleaned"), normalizeResourcePath("$base/$decoded"))
    }
}

private fun cleanResourceReference(value: String): String =
    value.substringBefore('#').substringBefore('?').trim().replace('\\', '/')

private fun normalizeResourcePath(value: String): String {
    val parts = mutableListOf<String>()
    for (part in value.replace('\\', '/').trimStart('/').split('/')) when (part) {
        "", "." -> Unit
        ".." -> if (parts.lastOrNull()?.let { it != ".." } == true) parts.removeAt(parts.lastIndex) else parts.add(part)
        else -> parts.add(part)
    }
    return parts.joinToString("/").ifEmpty { "." }
}

/** 与冻结 URI 读取一致：合法转义解 UTF-8，孤立百分号保留，非法 UTF-8 返回空值。 */
internal fun decodeEpubResourceUrl(value: String): String? {
    if ('%' !in value) return value
    val bytes = Buffer()
    var start = 0
    var escape = value.indexOf('%')
    while (escape >= 0) {
        val high = value.getOrNull(escape + 1)?.digitToIntOrNull(16)
        val low = value.getOrNull(escape + 2)?.digitToIntOrNull(16)
        if (high == null || low == null) {
            bytes.writeUtf8(value, start, escape + 1)
            start = escape + 1
            escape = value.indexOf('%', start)
            continue
        }
        bytes.writeUtf8(value, start, escape).writeByte(high * 16 + low)
        start = escape + 3
        escape = value.indexOf('%', start)
    }
    bytes.writeUtf8(value, start, value.length)
    return try {
        bytes.readByteArray().decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        null
    }
}
