package dev.composeepub.demo.epub

import kotlin.experimental.xor
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem

/** 字体清单项，包含规范包内路径及归一化的清单媒体类型。 */
data class EpubFontRef(val path: String, val mediaType: String)

/** 已读到的非空字体字节；媒体类型为空表示还原后结构损坏或无法识别，仍保留来源已选中的状态。 */
data class EpubFont(val path: String, val mediaType: String?, val bytes: ByteArray)

internal class EpubFonts(
    val refs: List<EpubFontRef>,
    private val protection: Map<String, EpubFontProtection>,
    identifier: String?,
) {
    private val fontPaths = refs.mapTo(hashSetOf(), EpubFontRef::path)
    private val keys = buildMap {
        val id = identifier?.filterNot { it in " \t\r\n" }?.takeIf(String::isNotEmpty) ?: return@buildMap
        if (EpubFontProtection.Idpf in protection.values) put(EpubFontProtection.Idpf, id.encodeUtf8().sha1())
        if (EpubFontProtection.Adobe in protection.values) id.adobeFontKey()?.let { put(EpubFontProtection.Adobe, it) }
    }

    fun read(zip: FileSystem, path: String): EpubFont? {
        if (path !in fontPaths) return null
        val scheme = protection[path]
        val key = scheme?.let { keys[it] ?: return null }
        val bytes = zip.readOptionalEpubEntry(path, MAX_EPUB_RESOURCE_BYTES) ?: return null
        if (bytes.isEmpty()) return null
        if (scheme != null && key != null) {
            for (index in 0 until minOf(bytes.size, scheme.prefixSize)) {
                bytes[index] = bytes[index] xor key[index % key.size]
            }
        }
        return EpubFont(path, bytes.detectEpubFontMediaType(), bytes)
    }
}

internal enum class EpubFontProtection(val prefixSize: Int) {
    Idpf(1040), Adobe(1024), Unsupported(0),
}

internal fun readEpubFonts(
    zip: FileSystem,
    refs: List<EpubFontRef>,
    identifier: String?,
    aliases: Map<String, String> = emptyMap(),
): EpubFonts {
    if (refs.isEmpty()) return EpubFonts(refs, emptyMap(), null)
    val encryption = zip.readEpubXml("META-INF/encryption.xml")?.childNamed("encryption")
    val protection = buildMap {
        for (resource in encryption?.children().orEmpty()) {
            if (resource.localName() != "encrypteddata") continue
            val uri = resource.childNamed("cipherdata")?.childNamed("cipherreference")?.attr("URI") ?: continue
            val declaredPath = resolveEpubPath("", uri)
            val path = declaredPath?.let { aliases[it] ?: it }
                ?: epubResourceRepairKeys("", uri).firstNotNullOfOrNull(aliases::get)
                ?: continue
            val algorithm = resource.childNamed("encryptionmethod")?.attr("Algorithm")?.trim()
            val scheme = when (algorithm) {
                "http://www.idpf.org/2008/embedding" -> EpubFontProtection.Idpf
                "http://ns.adobe.com/pdf/enc#RC" -> EpubFontProtection.Adobe
                else -> EpubFontProtection.Unsupported
            }
            val previous = get(path)
            put(path, if (previous == null || previous == scheme) scheme else EpubFontProtection.Unsupported)
        }
    }
    return EpubFonts(refs, protection, identifier)
}

private val adobeUuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", RegexOption.IGNORE_CASE)

private fun String.adobeFontKey(): ByteString? {
    val uuid = if (startsWith("urn:uuid:", ignoreCase = true)) substring(9) else this
    if (!adobeUuid.matches(uuid)) return null
    return uuid.replace("-", "").decodeHex()
}
