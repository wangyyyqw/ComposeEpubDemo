package dev.composeepub.demo.epub

/** 图片专用来源；远程与内嵌键不参与 ZIP 路径解析，也不改写载荷。 */
sealed interface EpubImageReference {
    val key: String

    data class Archive(override val key: String) : EpubImageReference
    data class Inline(override val key: String) : EpubImageReference
    data class Remote(override val key: String) : EpubImageReference
}

fun resolveEpubImageReference(basePath: String, href: String): EpubImageReference? {
    if (href.startsWith("data:")) return EpubImageReference.Inline(href)
    val reference = href.trim().takeIf(String::isNotEmpty) ?: return null
    val scheme = reference.substringBefore(':', "").lowercase()
    if (scheme == "http" || scheme == "https") {
        val key = reference.substringBefore('#')
        if (!key.substringAfter(':').startsWith("//") || key.any { it <= ' ' || it == '\\' || it == '\u007f' }) return null
        val authority = key.substringAfter("://", "").substringBefore('/').substringBefore('?')
        if (authority.isEmpty()) return null
        return EpubImageReference.Remote(key)
    }
    return resolveEpubPath(basePath, reference)?.let { EpubImageReference.Archive(it) }
}

/** 真实归档先解析实际文件；缺图保留作者原始来源，包含两端空白。 */
internal fun resolveEpubImageReference(
    basePath: String, href: String, resourcePaths: EpubResourcePaths?,
): EpubImageReference? {
    if (resourcePaths == null) return resolveEpubImageReference(basePath, href)
    val reference = href.trim()
    if (reference.isEmpty()) return null
    val scheme = reference.substringBefore(':', "").lowercase()
    if (href.startsWith("data:") || scheme == "http" || scheme == "https") {
        return resolveEpubImageReference(basePath, href)
    }
    if (reference.startsWith("//") || hasEpubUriScheme(reference)) return null
    return EpubImageReference.Archive(resourcePaths.resolve(basePath, href) ?: href)
}

/** 图片准备与展示共用末层 URL；路径恢复之后只裁去两端空白，不再解释键内字符。 */
internal fun resolveEpubImageForDisplay(
    basePath: String, href: String, resourcePaths: EpubResourcePaths?,
): EpubImageReference? {
    // 空基准只用于已绝对化的装饰来源；实际归档键中的 #、?、% 不再作为 URL 解析。
    val reference = if (basePath.isEmpty() && resourcePaths?.containsExact(href) == true) {
        EpubImageReference.Archive(href)
    } else resolveEpubImageReference(basePath, href, resourcePaths)
    return when (reference) {
        is EpubImageReference.Archive -> reference.copy(key = reference.key.trim())
        is EpubImageReference.Inline -> reference.copy(key = reference.key.trim())
        is EpubImageReference.Remote -> reference.copy(key = reference.key.trim())
        null -> null
    }
}
