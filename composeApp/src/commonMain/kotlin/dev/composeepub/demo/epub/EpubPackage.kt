package dev.composeepub.demo.epub

import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.parser.Parser
import dev.composeepub.demo.position.BookProgressIndex
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toPath

private const val CONTAINER_PATH = "META-INF/container.xml"
private const val NCX_TYPE = "application/x-dtbncx+xml"
private const val SVG_TYPE = "image/svg+xml"
private const val DUOKAN_EXTENSION_PATH = "META-INF/duokan-extension.xml"
private val FALLBACK_OPF_CANDIDATES = listOf("OEBPS/content.opf", "OEBPS/package.opf", "content.opf")

internal data class EpubSpineItem(
    val index: Int,
    val path: String,
    val mediaType: String,
    val packageCfiPath: String = "",
    val linear: Boolean = true,
    val declaredPath: String = path,
    val properties: EpubSpineProperties = EpubSpineProperties(),
    val sourceHref: String = declaredPath,
)

internal class EpubPackage(
    val title: String?,
    val spine: List<EpubSpineItem>,
    val navigation: EpubNavigation,
    val documentTargets: EpubDocumentTargets,
    val fonts: EpubFonts,
    val documents: List<EpubSpineItem>,
    val author: String,
    val coverPath: String?,
    val progressIndex: BookProgressIndex,
    val layoutExtension: EpubLayoutExtension,
)

private class ManifestItem(
    val href: String,
    val path: String?,
    val opfDirectory: String,
    val mediaType: String,
    val fallbackId: String,
    val isNavigation: Boolean,
    val isCover: Boolean,
)

/** [archiveEntryNames] 保留 ZIP 中央目录声明顺序，供容器缺失时选择首个 OPF。 */
internal fun readEpubPackage(
    zip: FileSystem,
    archiveEntryNames: List<String> = emptyList(),
): EpubPackage {
    val container = zip.readEpubXml(CONTAINER_PATH, requireClosedTree = true)
    val rootfiles = container?.childNamed("container")?.childNamed("rootfiles")
        ?.children()?.filter { it.localName() == "rootfile" }.orEmpty()
    val declaredPath = rootfiles.firstOrNull()?.attr("full-path")?.trim()?.takeIf(String::isNotEmpty)
    if (declaredPath != null) {
        val declared = resolveEpubPath("", declaredPath)
            ?: return fallbackPackage(zip)
            ?: throw IOException("EPUB 中找不到包含可读章节的 OPF 文件")
        if (!zip.hasExactEpubEntry(declared)) {
            return fallbackPackage(zip)
                ?: throw IOException("EPUB 中找不到包含可读章节的 OPF 文件")
        }
        return parsePackage(zip, declared)
            ?: throw IOException("EPUB 中找不到包含可读章节的 OPF 文件：$declared")
    }

    val candidates = archiveEntryNames.ifEmpty {
        zip.listRecursively("/".toPath()).map { it.toString().removePrefix("/") }.toList()
    }
    val opfPath = FALLBACK_OPF_CANDIDATES.firstOrNull { it in candidates }
        ?: candidates.firstOrNull { path ->
            path.endsWith(".opf", ignoreCase = true) && !path.startsWith("META-INF/", ignoreCase = true)
        }
    if (opfPath != null) {
        return parsePackage(zip, opfPath)
            ?: throw IOException("EPUB 中找不到包含可读章节的 OPF 文件：$opfPath")
    }
    return fallbackPackage(zip)
        ?: throw IOException("EPUB 中找不到包含可读章节的 OPF 文件")
}

private fun scanArchiveChapters(zip: FileSystem, opfPath: String? = null): List<EpubSpineItem> =
    zip.listRecursively("/".toPath())
        .map { it.toString().removePrefix("/") }
        .filter { path ->
            !path.startsWith("META-INF/", ignoreCase = true) &&
                path.substringAfterLast('.').lowercase() in fallbackChapterExtensions &&
                zip.metadataOrNull("/$path".toPath())?.isRegularFile == true
        }
        .sorted()
        .mapIndexed { index, path ->
            val sourceHref = opfPath?.let { scannedPathRelativeToOpf(path, it) } ?: path
            EpubSpineItem(index, path, "application/xhtml+xml", sourceHref = sourceHref)
        }
        .toList()

private fun scannedPathRelativeToOpf(path: String, opfPath: String): String {
    val opfDirectory = opfPath.substringBeforeLast('/', "")
    return "/$path".toPath().relativeTo("/${opfDirectory}".toPath()).toString()
}

private fun fallbackPackage(zip: FileSystem): EpubPackage? {
    val chapters = scanArchiveChapters(zip)
    if (chapters.isEmpty()) return null

    val targets = EpubDocumentTargets(chapters)
    return EpubPackage(
        title = "",
        spine = chapters,
        navigation = readEpubNavigation(zip, null, emptyList(), chapters, targets),
        documentTargets = targets,
        fonts = readEpubFonts(zip, emptyList(), null),
        documents = chapters,
        author = "",
        coverPath = null,
        progressIndex = BookProgressIndex.fromUncompressedSizes(
            chapters.map { zip.findEpubEntry(it.path)?.second?.size },
            emptySet(),
        ),
        layoutExtension = readEpubLayoutExtension(zip),
    )
}

private fun FileSystem.hasExactEpubEntry(path: String): Boolean =
    metadataOrNull("/$path".toPath())?.isRegularFile == true

private fun parsePackage(zip: FileSystem, path: String): EpubPackage? {
    val opf = zip.readEpubXml(path, requireClosedTree = true)?.childNamed("package") ?: return null
    val manifest = readManifest(opf, path)
    val spineElement = opf.childNamed("spine")
    val spine = readSpine(zip, manifest, spineElement).ifEmpty {
        readManifestChapters(zip, manifest.values)
    }.ifEmpty {
        // 冻结 importer.dart 的第二级恢复保留 OPF 元数据，按文件名扫描整包正文。
        scanArchiveChapters(zip, path)
    }
    if (spine.isEmpty()) return null

    val metadata = opf.childNamed("metadata")
    val bookMetadata = readBookMetadata(zip, metadata, manifest, path, spine)
    val layoutExtension = readEpubLayoutExtension(zip)
    val nav = manifest.values.firstOrNull { it.isNavigation }?.path
    val ncx = spineElement?.attr("toc")?.trim()?.let { manifest[it]?.path }
    val fallbackNcx = manifest.values.firstOrNull { it.mediaType == NCX_TYPE }?.path
        ?: manifest.values.firstNotNullOfOrNull { it.path?.takeIf { entry -> entry.endsWith(".ncx", ignoreCase = true) } }
    val targets = EpubDocumentTargets(spine)
    val navigation = readEpubNavigation(zip, nav, listOfNotNull(ncx, fallbackNcx).distinct(), spine, targets)
    val fontRefs = manifest.values.mapNotNull { item ->
        val entry = item.path ?: return@mapNotNull null
        val mediaType = manifestFontMediaType(item.mediaType, entry) ?: return@mapNotNull null
        EpubFontRef(entry, mediaType)
    }.distinctBy(EpubFontRef::path)
    val identifier = metadata?.publicationIdentifier(opf.attr("unique-identifier").trim())
    val documents = spine + readManifestChapters(zip, manifest.values, includeNavigation = true)
        .filter { candidate -> spine.none { it.path == candidate.path } }
        .map { it.copy(index = -1) }
    // 只读 ZIP 目录，不解压正文；下标与实际可读 chapters 对齐，CFI 仍用原 spine 序号。
    val excluded = spine.indices.filterTo(mutableSetOf()) { index ->
        !spine[index].linear || manifest.values.any {
            it.isNavigation && (it.path == spine[index].declaredPath || it.path == spine[index].path)
        }
    }
    val progress = BookProgressIndex.fromUncompressedSizes(
        spine.mapIndexed { index, item ->
            val entry = zip.findEpubEntry(item.path)
            if (entry == null) {
                // 缺失章节须排除，避免全零权重降级时被恢复为可读章。
                excluded.add(index)
                0L
            } else entry.second.size
        },
        excluded,
    )
    return EpubPackage(bookMetadata.title, spine, navigation, targets, readEpubFonts(zip, fontRefs, identifier),
        documents, bookMetadata.author, bookMetadata.coverPath, progress, layoutExtension)
}

private fun readEpubLayoutExtension(zip: FileSystem): EpubLayoutExtension {
    val path = resolveEpubPath("", DUOKAN_EXTENSION_PATH) ?: return EpubLayoutExtension.none
    val entry = try {
        zip.findEpubEntry(path)
    } catch (_: IOException) {
        return EpubLayoutExtension(warnings = listOf("扩展元数据条目无法检查，按 reflow 处理"))
    } ?: return EpubLayoutExtension.none

    val document = try {
        zip.readEpubXml(entry.first.toString().removePrefix("/"), requireClosedTree = true)
    } catch (_: Exception) {
        null
    }
    if (document == null) {
        return EpubLayoutExtension(
            sourceFound = true,
            warnings = listOf("扩展 XML 不可读或格式损坏，按 reflow 处理"),
        )
    }

    return parseEpubLayoutExtension(document)
}

private fun parseEpubLayoutExtension(document: Element): EpubLayoutExtension {
    val root = document.children().singleOrNull()
    if (root == null || root.localName() != "duokan-extension") {
        val actual = root?.localName()?.let { "实际为 $it" } ?: "没有根元素"
        return EpubLayoutExtension(
            sourceFound = true,
            warnings = listOf("扩展 XML 根元素无效（$actual），按 reflow 处理"),
        )
    }

    val warnings = mutableListOf<String>()
    val display = root.childNamed("display-options")
    val layoutElement = display?.childNamed("layout")
    val rawLayout = layoutElement?.let(::extensionElementValue)
    val layout = parseEpubLayoutType(rawLayout, warnings)
    val pageWidth = readExtensionDimension(display, "page-width", warnings)
    val pageHeight = readExtensionDimension(display, "page-height", warnings)
    return EpubLayoutExtension(
        layout = layout,
        pageWidth = pageWidth,
        pageHeight = pageHeight,
        sourceFound = true,
        warnings = warnings.toList(),
    )
}

private fun parseEpubLayoutType(value: String?, warnings: MutableList<String>): EpubLayoutType {
    if (value == null) return EpubLayoutType.Reflow
    return when (value.lowercase()) {
        "reflow" -> EpubLayoutType.Reflow
        "fixed-page" -> EpubLayoutType.FixedPage
        "comics-frame" -> EpubLayoutType.ComicsFrame
        "transverse-comic" -> EpubLayoutType.TransverseComic
        "vertical-comic" -> EpubLayoutType.VerticalComic
        "" -> {
            warnings += "扩展布局值为空，按 reflow 处理"
            EpubLayoutType.Reflow
        }
        else -> {
            warnings += "未知扩展布局「$value」，按 reflow 处理"
            EpubLayoutType.Reflow
        }
    }
}

private fun extensionElementValue(element: Element): String =
    element.attr("value").trim().ifEmpty { element.wholeText().trim() }

private fun readExtensionDimension(
    display: Element?,
    name: String,
    warnings: MutableList<String>,
): Double? {
    val option = display?.children()?.firstOrNull {
        it.localName() == "option" && it.attr("name").trim() == name
    } ?: return null
    val raw = extensionElementValue(option)
    val value = raw.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
    if (value == null) warnings += "扩展尺寸 $name 值「$raw」无效，已忽略"
    return value
}

private data class BookMetadata(val title: String?, val author: String, val coverPath: String?)

private fun readBookMetadata(
    zip: FileSystem,
    metadata: Element?,
    manifest: Map<String, ManifestItem>,
    opfPath: String,
    spine: List<EpubSpineItem>,
): BookMetadata {
    val title = metadata?.children()?.firstNotNullOfOrNull {
        it.takeIf { it.localName() == "title" }?.text()?.takeIf(String::isNotBlank)
    }
    val author = metadata?.children().orEmpty().filter { it.localName() == "creator" }
        .map { it.text().trim() }.filter(String::isNotEmpty).joinToString("、")
    val coverReference = metadata?.children()?.firstOrNull {
        it.localName() == "meta" && it.attr("name").equals("cover", ignoreCase = true)
    }?.attr("content")?.trim()?.takeIf(String::isNotEmpty)
    val epub3Cover = manifest.values.firstNotNullOfOrNull { item ->
        if (!item.isCover || !item.mediaType.startsWith("image/") || item.href.trim().startsWith("//")) {
            return@firstNotNullOfOrNull null
        }
        item.path?.let { existingCoverPath(zip, it, manifest, knownImage = true) }
    }
    val epub2Cover = coverReference?.let { reference ->
        val byId = manifest[reference]?.let { item ->
            item.path?.takeIf { item.mediaType.startsWith("image/") && !item.href.trim().startsWith("//") }
                ?.let { existingCoverPath(zip, it, manifest, knownImage = true) }
        }
        byId ?: resolveCoverReference(opfPath, reference)?.let { existingCoverPath(zip, it, manifest) }
    }
    val cover = epub3Cover ?: epub2Cover ?: readSpineCover(zip, spine, manifest)
    return BookMetadata(title, author, cover)
}

private fun readSpineCover(
    zip: FileSystem,
    spine: List<EpubSpineItem>,
    manifest: Map<String, ManifestItem>,
): String? = spine.asSequence()
    .filter { it.linear && it.isXhtmlForCoverFallback() }
    .mapNotNull { item ->
        val chapter = zip.readOptionalEpubEntry(item.path, MAX_EPUB_CHAPTER_BYTES)?.decodeEpubText()
            ?: return@mapNotNull null
        val href = firstImageHref(chapter) ?: return@mapNotNull null
        val imagePath = resolveCoverReference(item.path, href) ?: return@mapNotNull null
        existingCoverPath(zip, imagePath, manifest)
    }
    .firstOrNull()

private fun resolveCoverReference(basePath: String, href: String): String? {
    val reference = href.trim()
    if (reference.startsWith("//")) return null
    return resolveEpubPath(basePath, reference)
}

private fun existingCoverPath(
    zip: FileSystem,
    path: String,
    manifest: Map<String, ManifestItem>,
    knownImage: Boolean = false,
): String? {
    val extension = path.substringAfterLast('.', "").lowercase()
    if (!knownImage && extension !in coverImageExtensions &&
        manifest.values.none { it.path == path && it.mediaType.startsWith("image/") }
    ) return null
    return try {
        zip.findEpubEntry(path)?.first?.toString()?.removePrefix("/")
    } catch (_: IOException) {
        null
    }
}

private fun EpubSpineItem.isXhtmlForCoverFallback(): Boolean = when (mediaType) {
    "application/xhtml+xml", "text/html" -> true
    "", "application/octet-stream" -> path.substringAfterLast('.').lowercase() in coverChapterExtensions
    else -> false
}

private fun firstImageHref(xhtml: String): String? = firstImageHrefPattern.find(xhtml)
    ?.groupValues?.getOrNull(1)?.trim()?.takeIf(String::isNotEmpty)

private val firstImageHrefPattern = Regex(
    """<(?:img|image)\b[^>]*?\b(?:xlink:)?(?:src|href)\s*=\s*["']([^"']+)["']""",
    RegexOption.IGNORE_CASE,
)

private val coverImageExtensions = setOf("apng", "avif", "bmp", "gif", "jpeg", "jpg", "png", "svg", "webp")
private val coverChapterExtensions = setOf("xhtml", "html", "htm")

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
            href = href.orEmpty(),
            path = href?.let { resolveEpubPath(path, it) },
            opfDirectory = path.substringBeforeLast('/', ""),
            mediaType = item.attr("media-type").substringBefore(';').trim().lowercase(),
            fallbackId = item.attr("fallback").trim(),
            isNavigation = item.hasToken("properties", "nav"),
            isCover = item.hasToken("properties", "cover-image"),
        ))
    }
}

private fun readManifestChapters(
    zip: FileSystem,
    manifest: Collection<ManifestItem>,
    includeNavigation: Boolean = false,
): List<EpubSpineItem> = buildList {
    for (item in manifest) {
        if (item.isNavigation && !includeNavigation) continue
        val entry = item.readableChapterPath(zip) ?: continue
        add(EpubSpineItem(
            size,
            entry,
            item.mediaType,
            declaredPath = checkNotNull(item.path),
            sourceHref = item.href.trim(),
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
    return buildList {
        var spineIndex = 0
        for ((elementIndex, ref) in spine.children().withIndex()) {
            if (ref.localName() != "itemref") continue
            val idref = ref.attr("idref").trim()
            val declaredItem = manifest[idref] ?: continue
            val (item, entry) = findChapter(zip, manifest, idref)
                ?: (declaredItem to (declaredItem.path ?: continue))
            val refStep = (elementIndex + 1) * 2
            val cfiPath = "/$spineStep/$refStep[${escapeCfiAssertion(idref)}]"
            val linear = !ref.attr("linear").trim().equals("no", ignoreCase = true)
            val properties = EpubSpineProperties(readSpineProperties(ref.attr("properties")))
            add(EpubSpineItem(
                spineIndex++, entry, item.mediaType, cfiPath, linear, declaredItem.path ?: entry, properties,
                sourceHref = declaredItem.href.trim(),
            ))
        }
    }
}

private fun readSpineProperties(value: String): List<String> =
    value.trim().split(Regex("\\s+")).filter(String::isNotEmpty)

private fun escapeCfiAssertion(value: String): String = buildString {
    for (char in value) {
        if (char in "^[](),;=") append('^')
        append(char)
    }
}

private fun findChapter(zip: FileSystem, manifest: Map<String, ManifestItem>, id: String): Pair<ManifestItem, String>? {
    var next = id
    val visited = mutableSetOf<String>()
    while (visited.add(next)) {
        val item = manifest[next] ?: return null
        item.readableChapterPath(zip)?.let { return item to it }
        next = item.fallbackId
    }
    return null
}

private fun ManifestItem.readableChapterPath(zip: FileSystem): String? {
    val entry = path ?: return null
    val supported = when (mediaType) {
        "application/xhtml+xml", "text/html", SVG_TYPE -> true
        "", "application/octet-stream" -> entry.substringAfterLast('.').lowercase() in chapterExtensions
        else -> false
    }
    if (!supported) return null
    return try {
        val candidates = listOfNotNull(entry, resolveEpubPath("", href)).distinct()
        // 完整路径候选先按 OPF 相对、包根顺序精确匹配，再做大小写和唯一文件名恢复。
        for (candidate in candidates) {
            if (zip.metadataOrNull("/$candidate".toPath())?.isRegularFile == true) return candidate
        }
        for (candidate in candidates) {
            zip.findEpubEntry(candidate, recoverFileName = false)?.let {
                return it.first.toString().removePrefix("/")
            }
        }
        zip.findEpubEntryByName(entry.substringAfterLast('/'), opfDirectory)
            ?.first?.toString()?.removePrefix("/")
    } catch (_: IOException) {
        null
    }
}

private fun FileSystem.findEpubEntryByName(name: String, preferredDirectory: String): Pair<okio.Path, okio.FileMetadata>? {
    val matches = listRecursively("/".toPath())
        .filter { it.name == name }
        .mapNotNull { entry -> metadataOrNull(entry)?.takeIf { it.isRegularFile }?.let { entry to it } }
        .toList()
    val sameDirectory = matches.filter { (entry, _) ->
        preferredDirectory.isEmpty() || entry.parent?.toString()?.removePrefix("/") == preferredDirectory
    }
    return sameDirectory.singleOrNull() ?: if (sameDirectory.isEmpty()) matches.singleOrNull() else null
}

private val chapterExtensions = setOf("xhtml", "html", "htm", "svg")
private val fallbackChapterExtensions = setOf("xhtml", "html", "htm")

internal fun Element.localName(): String = normalName().substringAfterLast(':')

internal fun Element.childNamed(tag: String): Element? = children().firstOrNull { it.localName() == tag }

internal fun Element.hasToken(attribute: String, token: String): Boolean =
    attr(attribute).splitToSequence(' ', '\t', '\r', '\n', '\u000c').any { it.equals(token, ignoreCase = true) }

internal fun FileSystem.readEpubXml(path: String, requireClosedTree: Boolean = false): Element? {
    val bytes = readOptionalEpubEntry(path, MAX_EPUB_METADATA_BYTES) ?: return null
    val text = bytes.decodeEpubText().normalizeMarkupNewlines()
    return try {
        val document = Parser.xmlParser().setTrackPosition(requireClosedTree).parseEpubMarkup(text, path)
        if (requireClosedTree && document.children().singleOrNull()?.isExplicitlyClosedTree(text) != true) null
        else document
    } catch (_: IOException) {
        null
    }
}
