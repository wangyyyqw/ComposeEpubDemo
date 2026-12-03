package dev.composeepub.demo.epub

import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.parser.Parser
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toPath

private const val CONTAINER_PATH = "META-INF/container.xml"
private const val NCX_TYPE = "application/x-dtbncx+xml"
private const val SVG_TYPE = "image/svg+xml"

internal data class EpubSpineItem(
    val index: Int,
    val path: String,
    val mediaType: String,
    val packageCfiPath: String = "",
)

internal class EpubPackage(
    val title: String?,
    val spine: List<EpubSpineItem>,
    val chapterTitles: Map<String, String>,
    val fonts: EpubFonts,
)

private class ManifestItem(
    val path: String?,
    val mediaType: String,
    val fallbackId: String,
    val isNavigation: Boolean,
)

internal fun readEpubPackage(zip: FileSystem): EpubPackage {
    val container = zip.readEpubXml(CONTAINER_PATH)
    val rootfiles = container?.childNamed("container")?.childNamed("rootfiles")
        ?.children()?.filter { it.localName() == "rootfile" }.orEmpty()
    val declared = rootfiles.sortedBy { it.attr("media-type") != "application/oebps-package+xml" }
        .mapNotNull { resolveEpubPath("", it.attr("full-path")) }
    for (path in declared.distinct()) {
        parsePackage(zip, path)?.let { return it }
    }

    val candidates = zip.listRecursively("/".toPath())
        .map { it.toString().removePrefix("/") }
        .filter { it.endsWith(".opf", ignoreCase = true) && it !in declared }
    for (path in candidates) {
        parsePackage(zip, path)?.let { return it }
    }
    throw IOException("EPUB 中找不到包含可读章节的 OPF 文件")
}

private fun parsePackage(zip: FileSystem, path: String): EpubPackage? {
    val opf = zip.readEpubXml(path)?.childNamed("package") ?: return null
    val manifest = readManifest(opf, path)
    val spineElement = opf.childNamed("spine")
    val spine = readSpine(zip, manifest, spineElement).ifEmpty {
        manifest.values.filter { !it.isNavigation && it.isReadableChapter(zip) }
            .mapIndexed { index, item -> EpubSpineItem(index, checkNotNull(item.path), item.mediaType) }
    }
    if (spine.isEmpty()) return null

    val metadata = opf.childNamed("metadata")
    val title = metadata?.children()?.firstNotNullOfOrNull {
        it.takeIf { it.localName() == "title" }?.text()?.takeIf(String::isNotBlank)
    }
    val navigation = manifest.values.firstOrNull { it.isNavigation }?.path
    val ncx = spineElement?.attr("toc")?.trim()?.let { manifest[it]?.path }
    val fallbackNcx = manifest.values.firstOrNull { it.mediaType == NCX_TYPE }?.path
    val titles = readChapterTitles(zip, navigation, listOfNotNull(ncx, fallbackNcx).distinct())
    val fontRefs = manifest.values.mapNotNull { item ->
        val entry = item.path ?: return@mapNotNull null
        val mediaType = manifestFontMediaType(item.mediaType, entry) ?: return@mapNotNull null
        EpubFontRef(entry, mediaType)
    }.distinctBy(EpubFontRef::path)
    val identifier = metadata?.publicationIdentifier(opf.attr("unique-identifier").trim())
    return EpubPackage(title, spine, titles, readEpubFonts(zip, fontRefs, identifier))
}

private fun Element.publicationIdentifier(id: String): String? {
    if (id.isEmpty()) return null
    return children().firstOrNull { it.localName() == "identifier" && it.attr("id") == id }?.wholeText()
}

private fun readManifest(opf: Element, path: String): Map<String, ManifestItem> = buildMap {
    val items = opf.childNamed("manifest")?.children().orEmpty()
    for (item in items) {
        val id = item.attr("id").trim()
        if (item.localName() != "item" || id.isEmpty() || id in this) continue
        val href = item.attr("href").takeIf(String::isNotBlank)
        put(id, ManifestItem(
            path = href?.let { resolveEpubPath(path, it) },
            mediaType = item.attr("media-type").substringBefore(';').trim().lowercase(),
            fallbackId = item.attr("fallback").trim(),
            isNavigation = item.hasToken("properties", "nav"),
        ))
    }
}

private fun readSpine(
    zip: FileSystem,
    manifest: Map<String, ManifestItem>,
    spine: Element?,
): List<EpubSpineItem> {
    if (spine == null) return emptyList()

    val spineStep = (spine.elementSiblingIndex() + 1) * 2
    var spineIndex = 0
    return buildList {
        for ((elementIndex, ref) in spine.children().withIndex()) {
            if (ref.localName() != "itemref") continue
            val index = spineIndex++
            val idref = ref.attr("idref").trim()
            val item = findChapter(zip, manifest, idref) ?: continue
            val refStep = (elementIndex + 1) * 2
            val cfiPath = "/$spineStep/$refStep[${escapeCfiAssertion(idref)}]"
            add(EpubSpineItem(index, checkNotNull(item.path), item.mediaType, cfiPath))
        }
    }
}

private fun escapeCfiAssertion(value: String): String = buildString {
    for (char in value) {
        if (char in "^[](),;=") append('^')
        append(char)
    }
}

private fun findChapter(zip: FileSystem, manifest: Map<String, ManifestItem>, id: String): ManifestItem? {
    var next = id
    val visited = mutableSetOf<String>()
    while (visited.add(next)) {
        val item = manifest[next] ?: return null
        if (item.isReadableChapter(zip)) return item
        next = item.fallbackId
    }
    return null
}

private fun ManifestItem.isReadableChapter(zip: FileSystem): Boolean {
    val entry = path ?: return false
    val supported = when (mediaType) {
        "application/xhtml+xml", "text/html", SVG_TYPE -> true
        "", "application/octet-stream" -> entry.substringAfterLast('.').lowercase() in chapterExtensions
        else -> false
    }
    if (!supported) return false
    return try {
        zip.canonicalize("/$entry".toPath())
        true
    } catch (_: IOException) {
        false
    }
}

private val chapterExtensions = setOf("xhtml", "html", "htm", "svg")

internal fun Element.localName(): String = normalName().substringAfterLast(':')

internal fun Element.childNamed(tag: String): Element? = children().firstOrNull { it.localName() == tag }

internal fun Element.hasToken(attribute: String, token: String): Boolean =
    attr(attribute).splitToSequence(' ', '\t', '\r', '\n', '\u000c').any { it.equals(token, ignoreCase = true) }

internal fun FileSystem.readEpubXml(path: String): Element? = readOptionalEpubMarkup(path, Parser.xmlParser())

internal fun FileSystem.readOptionalEpubMarkup(path: String, parser: Parser): Element? {
    val bytes = readOptionalEpubEntry(path, MAX_EPUB_METADATA_BYTES) ?: return null
    return try {
        parser.parseEpubMarkup(bytes.decodeEpubText().normalizeMarkupNewlines(), path)
    } catch (_: IOException) {
        null
    }
}
