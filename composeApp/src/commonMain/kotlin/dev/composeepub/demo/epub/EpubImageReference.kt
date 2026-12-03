package dev.composeepub.demo.epub

/** 图片专用来源；远程键不参与 ZIP 路径解析，也不改写查询串或转义。 */
sealed interface EpubImageReference {
    val key: String

    data class Archive(override val key: String) : EpubImageReference
    data class Remote(override val key: String) : EpubImageReference
}

fun resolveEpubImageReference(basePath: String, href: String): EpubImageReference? {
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
