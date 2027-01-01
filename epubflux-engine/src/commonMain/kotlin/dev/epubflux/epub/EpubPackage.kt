package dev.epubflux.epub

import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.parser.Parser
import dev.epubflux.css.authorPageBackgroundRoot
import dev.epubflux.css.styleChapter
import dev.epubflux.position.BookProgressIndex
import dev.epubflux.engine.EpubReadability
import okio.FileSystem
import okio.IOException
import okio.Buffer
import okio.Path.Companion.toPath
import okio.use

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
    val resourceAliases: Map<String, String> = emptyMap(),
    val resourceRepairCount: Int = 0,
    val opfPath: String? = null,
    val language: String = "",
    val missingResourceCount: Int = 0,
    val publisher: String = "",
    val date: String = "",
    val description: String = "",
    val identifier: String = "",
    val pageProgressionRtl: Boolean? = null,
    /** 仅记录 OPF 显式声明，排版不得把扫描书脊所得的书架缩略图当成封面。 */
    val declaredCoverPath: String? = null,
)

private class ManifestItem(
    val href: String,
    val path: String?,
    val opfDirectory: String,
    val mediaType: String,
    val declaredMediaType: String,
    val fallbackId: String,
    val isNavigation: Boolean,
    val hasNavigationProperty: Boolean,
    val isCover: Boolean,
)

/** [archiveEntryNames] 保留 ZIP 中央目录声明顺序，供容器缺失时选择首个 OPF。 */
internal fun readEpubPackage(
    zip: FileSystem,
    archiveEntryNames: List<String> = emptyList(),
    includeSpineCoverFallback: Boolean = true,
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
        return parsePackage(zip, declared, archiveEntryNames, includeSpineCoverFallback)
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
        (zip as? CheckedArchive)?.record("E_CONTAINER_RECOVERED", opfPath, "扫描归档定位 OPF", EpubReadability.L3)
        return parsePackage(zip, opfPath, candidates, includeSpineCoverFallback)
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

private fun FileSystem.readOpfRoot(path: String): Element? {
    val document = readEpubXml(path, requireClosedTree = true) ?: return null
    document.childNamed("package")?.let { return it }

    // 部分制作工具给 OPF 套了 HTML 外壳，只接受 body 中唯一且直接的包元素。
    val html = document.childNamed("html") ?: return null
    val body = html.children().singleOrNull { it.localName() == "body" } ?: return null
    val opf = body.children().singleOrNull()?.takeIf { it.localName() == "package" } ?: return null
    (this as? CheckedArchive)?.record("E_OPF_RECOVERED", path, "从 HTML 包装中恢复 OPF 包文档")
    return opf
}

private fun parsePackage(
    zip: FileSystem, path: String, archiveEntryNames: List<String>, includeSpineCoverFallback: Boolean,
): EpubPackage? {
    val opf = zip.readOpfRoot(path)
        ?: return if (zip is CheckedArchive && zip.damaged(path)) fallbackPackage(zip) else null
    val manifest = readManifest(opf, path)
    val spineElement = opf.childNamed("spine")
    val spine = readSpine(zip, manifest, spineElement).ifEmpty {
        (zip as? CheckedArchive)?.record("E_SPINE_RECOVERED", path, "从清单或文件名重建书脊", EpubReadability.L3)
        readManifestChapters(zip, manifest.values)
    }.ifEmpty {
        // 冻结 importer.dart 的第二级恢复保留 OPF 元数据，按文件名扫描整包正文。
        scanArchiveChapters(zip, path)
    }
    if (spine.isEmpty()) return null

    val resourceRepairs = sniffManifestResourceAliases(zip, path, manifest, archiveEntryNames)
    val resourceAliases = resourceRepairs.aliases
    val metadata = opf.childNamed("metadata")
    val bookMetadata = readBookMetadata(zip, metadata, manifest, path, resourceAliases)
    val declaredCover = bookMetadata.declaredCoverPath?.takeUnless { it.isCoverDocument() }
    val cover = declaredCover ?: if (includeSpineCoverFallback) {
        val guide = opf.childNamed("guide")?.children()?.firstOrNull {
            it.localName() == "reference" && it.hasToken("type", "cover")
        }?.attr("href")?.let { resolveCoverReference(path, it) }
        val references = listOfNotNull(bookMetadata.declaredCoverPath, guide)
        readShelfCover(zip, references, archiveEntryNames, manifest, spine)
    } else null
    val extension = readEpubLayoutExtension(zip)
    val fixed = metadata?.children()?.any { meta ->
        meta.localName() == "meta" && meta.attr("property").trim() == "rendition:layout" &&
            meta.attr("refines").isEmpty() && meta.text().trim() == "pre-paginated"
    } == true
    val layoutExtension = if (fixed) extension.copy(layout = EpubLayoutType.FixedPage) else extension
    val nav = manifest.values.firstOrNull { it.hasNavigationProperty }?.path
        ?: manifest.values.firstOrNull { it.isNavigation }?.path
    // 冻结 OPF 解析先跳过空 href，并使用 manifest 的通用扩展推断结果。
    // 其后按精确媒体类型、.ncx 后缀、spine toc id 单候选选择；失败则退 spine。
    val ncx = manifest.values.firstOrNull { item ->
        item.href.isNotBlank() && item.declaredMediaType.ifEmpty { inferEpubManifestMediaType(item.href) } == NCX_TYPE
    }
        ?: manifest.values.firstOrNull { it.href.trim().endsWith(".ncx", ignoreCase = true) }
        ?: spineElement?.attr("toc")?.trim()?.let(manifest::get)?.takeIf { it.href.isNotBlank() }
    val targets = EpubDocumentTargets(spine)
    val navigation = readEpubNavigation(zip, nav, listOfNotNull(ncx?.path), spine, targets)
    if (navigation.source == EpubTocSource.Spine && (nav != null || ncx != null)) {
        (zip as? CheckedArchive)?.record("E_TOC_FALLBACK", path, "声明的目录不可用，按书脊生成目录")
    }
    val fontRefs = manifest.values.mapNotNull { item ->
        val entry = manifestResourcePath(path, item, resourceAliases) ?: return@mapNotNull null
        val mediaType = manifestFontMediaType(item.mediaType, item.path ?: item.href) ?: return@mapNotNull null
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
                (zip as? CheckedArchive)?.record("E_SPINE_MISSING", item.path, "章节文件缺失")
                // 缺失章节须排除，避免全零权重降级时被恢复为可读章。
                excluded.add(index)
                0L
            } else entry.second.size
        },
        excluded,
    )
    return EpubPackage(bookMetadata.title, spine, navigation, targets,
        readEpubFonts(zip, fontRefs, identifier, resourceAliases),
        documents, bookMetadata.author, cover, progress, layoutExtension, resourceAliases,
        resourceRepairs.count, opfPath = path, language = metadata?.childNamed("language")?.wholeText()?.trim().orEmpty(),
        declaredCoverPath = declaredCover,
        pageProgressionRtl = when (spineElement?.attr("page-progression-direction")?.trim()?.lowercase()) {
            "rtl" -> true
            "ltr" -> false
            else -> null
        },
        missingResourceCount = resourceRepairs.missing,
        publisher = metadata?.childNamed("publisher")?.text().orEmpty(),
        date = metadata?.childNamed("date")?.text().orEmpty(),
        description = metadata?.childNamed("description")?.text().orEmpty(), identifier = identifier.orEmpty())
}

private data class ManifestResourceRepairs(val aliases: Map<String, String>, val count: Int, val missing: Int)
private data class ManifestSniffIndex(
    val entries: List<String>,
    val exactPaths: EpubResourcePaths,
    val requests: Map<Pair<Set<String>, String>, SniffRequest>,
    val sniffed: List<Pair<String, String>>,
)

private fun sniffManifestResourceAliases(
    zip: FileSystem,
    opfPath: String,
    manifest: Map<String, ManifestItem>,
    archiveEntryNames: List<String>,
): ManifestResourceRepairs {
    val index = readManifestSniffIndex(zip, opfPath, manifest, archiveEntryNames)
        ?: return ManifestResourceRepairs(emptyMap(), 0, 0)
    return countManifestResourceRepairs(opfPath, manifest, index, zip as? CheckedArchive)
}

private fun readManifestSniffIndex(
    zip: FileSystem,
    opfPath: String,
    manifest: Map<String, ManifestItem>,
    archiveEntryNames: List<String>,
): ManifestSniffIndex? {
    val entries = try {
        archiveEntryNames.ifEmpty {
            zip.listRecursively("/".toPath()).map { it.toString().removePrefix("/") }.toList()
        }.filter { zip.metadataOrNull("/$it".toPath())?.isRegularFile == true }
    } catch (_: IOException) {
        return null
    }
    val index = EpubResourcePaths(entries)
    val resources = manifest.values.mapNotNull { item ->
        if (classifySniffType(item.mediaType) == null) return@mapNotNull null
        sniffRequest(opfPath, item, index)
    }
    val stems = resources.flatMap { it.keys }.map(::resourceStem).toSet()
    val sniffed = entries.filter { resourceStem(it) in stems }.mapNotNull { entry ->
        sniffType(zip, entry)?.let { entry to it }
    }
    return ManifestSniffIndex(entries, index, resources.associateBy { it.keys to it.expected }, sniffed)
}

private fun countManifestResourceRepairs(
    opfPath: String,
    manifest: Map<String, ManifestItem>,
    index: ManifestSniffIndex,
    archive: CheckedArchive?,
): ManifestResourceRepairs {
    val aliases = mutableMapOf<String, String>()
    val paths = EpubResourcePaths(index.entries, aliases)
    var repairCount = 0
    var missing = 0
    for (item in manifest.values) {
        val expected = classifySniffType(item.mediaType) ?: continue
        val keys = epubResourceRepairKeys(opfPath, item.href)
        val actual = paths.resolve(opfPath, item.href)
        if (actual != null) {
            val exactKeys = keys + epubResourceRepairKeys("", item.href)
            if (exactKeys.none(index.exactPaths::containsExact) && keys.none(aliases::containsKey)) {
                archive?.record("E_RESOURCE_REPAIRED", item.href, "路径恢复至 $actual", EpubReadability.L1)
                repairCount++
            }
            // 字体读取按真实归档键检查清单。保留索引恢复的唯一匹配，避免登记和读取的路径不一致。
            if (expected == "font" && item.path != null && item.path != actual && !paths.containsExact(item.path)) {
                aliases[item.path] = actual
            }
            continue
        }
        val selected = index.requests[keys to expected]?.let { index.sniffed.singleStemMatch(it) }
        if (selected == null) {
            archive?.record("E_RESOURCE_MISSING", item.href, "清单中的图片或字体不可用")
            missing++
            continue
        }
        keys.forEach { aliases[it] = selected }
        archive?.record("E_RESOURCE_REPAIRED", item.href, "按文件特征恢复至 $selected", EpubReadability.L1)
        repairCount++
    }
    return ManifestResourceRepairs(aliases.toMap(), repairCount, missing)
}

private data class SniffRequest(val expected: String, val keys: Set<String>)

private fun sniffRequest(opfPath: String, item: ManifestItem, paths: EpubResourcePaths): SniffRequest? {
    val expected = classifySniffType(item.mediaType) ?: return null
    if (paths.resolve(opfPath, item.href) != null) return null
    val keys = epubResourceRepairKeys(opfPath, item.href)
    return keys.takeIf { it.isNotEmpty() }?.let { SniffRequest(expected, it) }
}

private fun manifestResourcePath(opfPath: String, item: ManifestItem, aliases: Map<String, String>): String? {
    item.path?.let { path -> return aliases[path] ?: path }
    return epubResourceRepairKeys(opfPath, item.href).firstNotNullOfOrNull(aliases::get)
}

private fun List<Pair<String, String>>.singleStemMatch(request: SniffRequest): String? {
    val stems = request.keys.map(::resourceStem).toSet()
    val matches = filter { (path, type) -> resourceStem(path) in stems && type == request.expected }.map { it.first }
    val directories = request.keys.map { it.substringBeforeLast('/', "") }.toSet()
    val sameDirectory = matches.filter { it.substringBeforeLast('/', "") in directories }
    return when {
        sameDirectory.size == 1 -> sameDirectory.single()
        sameDirectory.isNotEmpty() -> null
        matches.size == 1 -> matches.single()
        else -> null
    }
}

private fun resourceStem(path: String): String {
    val name = path.substringAfterLast('/')
    return name.substringBeforeLast('.', name).lowercase()
}

private fun classifySniffType(mediaType: String): String? = when {
    mediaType.startsWith("image/") -> "image"
    mediaType in setOf("application/x-font-ttf", "application/x-font-opentype", "application/x-font-woff",
        "application/font-sfnt", "font/sfnt", "application/vnd.ms-opentype", "application/font-woff",
        "font/ttf", "font/otf", "font/woff",
        "application/octet-stream") -> "font"
    else -> null
}

private fun sniffType(zip: FileSystem, path: String): String? {
    val bytes = try {
        zip.source("/$path".toPath()).use { source ->
            val head = Buffer()
            while (head.size < 12) {
                val count = source.read(head, 12 - head.size)
                if (count == -1L) break
            }
            head.readByteArray()
        }
    } catch (_: IOException) {
        return null
    }
    if (bytes.size < 12) return null
    if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4e.toByte()) return "image"
    if (bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte()) return "image"
    if (bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte()) return "image"
    if (bytes[0] == 0x52.toByte() && bytes[8] == 0x57.toByte() && bytes[9] == 0x45.toByte() &&
        bytes[10] == 0x42.toByte() && bytes[11] == 0x50.toByte()) return "image"
    val signature = bytes.take(4).fold(0) { value, byte -> (value shl 8) or (byte.toInt() and 0xff) }
    return if (signature == 0x00010000 || signature == 0x4f54544f || signature == 0x74727565) "font" else null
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

private data class BookMetadata(val title: String?, val author: String, val declaredCoverPath: String?)

private fun readBookMetadata(
    zip: FileSystem,
    metadata: Element?,
    manifest: Map<String, ManifestItem>,
    opfPath: String,
    aliases: Map<String, String>,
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
        if (!item.isCover || item.href.trim().startsWith("//")) {
            return@firstNotNullOfOrNull null
        }
        manifestResourcePath(opfPath, item, aliases)
            ?.let { existingCoverPath(zip, it, manifest, knownImage = true) }
    }
    val epub2Cover = coverReference?.let { reference ->
        val byId = manifest[reference]?.let { item ->
            manifestResourcePath(opfPath, item, aliases)
                ?.takeIf { !item.href.trim().startsWith("//") }
                ?.let { existingCoverPath(zip, it, manifest, knownImage = true) }
        }
        byId ?: resolveCoverReference(opfPath, reference)?.let {
            if (it.isCoverDocument()) it else existingCoverPath(zip, it, manifest)
        }
    }
    return BookMetadata(title, author, epub3Cover ?: epub2Cover)
}

private val coverNames = setOf("cover", "cover-image", "coverimage", "frontcover", "front-cover", "封面")

private fun String.isCoverDocument(): Boolean = substringAfterLast('.').lowercase() in coverChapterExtensions

private fun readShelfCover(
    zip: FileSystem,
    references: List<String>,
    archiveEntryNames: List<String>,
    manifest: Map<String, ManifestItem>,
    spine: List<EpubSpineItem>,
): String? {
    val entries = archiveEntryNames.ifEmpty {
        zip.listRecursively("/".toPath()).map { it.toString().removePrefix("/") }.toList()
    }
    val images = entries.asSequence().filter { it.substringAfterLast('.').lowercase() in coverImageExtensions }
    // 纯文字书可能有数百章。没有可供引用的包内图片时，避免逐章解压扫描。
    if (images.none() && manifest.values.none { it.mediaType.startsWith("image/") }) return null
    val namedPage = manifest.entries.firstNotNullOfOrNull { (id, item) ->
        item.path?.takeIf { it.isCoverDocument() && (id.lowercase() == "cover" || resourceStem(it) in coverNames) }
    }
    for (path in (references + listOfNotNull(namedPage)).distinct()) {
        if (path.isCoverDocument()) readCoverPage(zip, entries, path, manifest)?.let { return it }
        else existingCoverPath(zip, path, manifest)?.let { return it }
    }
    // 清单外仅采信封面名称明确、文件头确为图片且唯一的条目，避免误取孤立插图。
    return images.filter {
        !it.startsWith("META-INF/", ignoreCase = true) && resourceStem(it) in coverNames && sniffType(zip, it) == "image"
    }.singleOrNull() ?: readSpineCover(zip, spine, manifest)
}

private fun readCoverPage(
    zip: FileSystem, entries: List<String>, path: String, manifest: Map<String, ManifestItem>,
): String? {
    val text = zip.readOptionalEpubEntry(path, MAX_EPUB_CHAPTER_BYTES)?.decodeEpubText() ?: return null
    firstLocalImage(zip, path, text, manifest)?.let { return it }
    val item = EpubSpineItem(0, path, inferEpubManifestMediaType(path))
    val chapter = try {
        readEpubChapterContent(zip, item, text, EpubResourcePaths(entries)) {}
    } catch (_: IOException) {
        return null
    }
    // 仅解析封面页实际生效的背景。按样式表路径解析 URL，避免越界引用按文件名回退。
    val root = styleChapter(chapter.copy(resourcePaths = null)) { key ->
        zip.readOptionalEpubEntry(key, MAX_EPUB_METADATA_BYTES)
    }
    return root.authorPageBackgroundRoot {}?.style?.backgroundLayers?.firstNotNullOfOrNull { layer ->
        layer.url?.let { resolveCoverReference("", it) }?.let { existingCoverPath(zip, it, manifest) }
    }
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
        firstLocalImage(zip, item.path, chapter, manifest)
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

private fun firstLocalImage(
    zip: FileSystem, path: String, xhtml: String, manifest: Map<String, ManifestItem>,
): String? = firstImageHrefPattern.find(xhtml)
    ?.groupValues?.getOrNull(1)?.trim()?.takeIf(String::isNotEmpty)
    ?.let { resolveCoverReference(path, it) }?.let { existingCoverPath(zip, it, manifest) }

private val firstImageHrefPattern = Regex(
    """<(?:img|image)\b[^>]*?\b(?:xlink:)?(?:src|href)\s*=\s*["']([^"']+)["']""",
    RegexOption.IGNORE_CASE,
)

private val coverImageExtensions = setOf("apng", "avif", "bmp", "gif", "jpeg", "jpg", "png", "svg", "webp")
private val coverChapterExtensions = setOf("xhtml", "html", "htm")

private fun Element.publicationIdentifier(id: String): String? {
    val identifiers = children().filter { it.localName() == "identifier" }
    val selected = id.takeIf(String::isNotEmpty)?.let { uniqueId ->
        identifiers.firstOrNull { it.attr("id") == uniqueId }
            ?.wholeText()?.trim()?.takeIf(String::isNotEmpty)
    }
    return selected ?: identifiers.firstOrNull()?.wholeText()?.trim()
}

private fun readManifest(opf: Element, path: String): Map<String, ManifestItem> = buildMap {
    val items = opf.childNamed("manifest")?.children().orEmpty()
    for (item in items) {
        val id = item.attr("id").trim()
        val href = item.attr("href").trim()
        if (item.localName() != "item" || id.isEmpty() || id in this || href.isEmpty()) continue
        val declaredMediaType = item.attr("media-type").trim()
        val mediaType = if (declaredMediaType.isEmpty()) inferEpubManifestMediaType(href)
            else declaredMediaType.substringBefore(';').trim().lowercase()
        val hasNavigationProperty = item.hasToken("properties", "nav")
        put(id, ManifestItem(
            href = href,
            path = resolveEpubPath(path, href),
            opfDirectory = path.substringBeforeLast('/', ""),
            mediaType = mediaType,
            declaredMediaType = declaredMediaType,
            fallbackId = item.attr("fallback").trim(),
            isNavigation = hasNavigationProperty ||
                (id.contains("nav", ignoreCase = true) &&
                    declaredMediaType.ifEmpty { mediaType }.contains("xhtml")),
            hasNavigationProperty = hasNavigationProperty,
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
            val declaredItem = manifest[idref]
            if (declaredItem == null) {
                (zip as? CheckedArchive)?.record("E_SPINE_IDREF", idref, "书脊引用的清单项不存在")
                continue
            }
            val (item, entry) = findChapter(zip, manifest, idref)
                ?: (declaredItem to (declaredItem.path ?: continue))
            if (entry != declaredItem.path) (zip as? CheckedArchive)?.record("E_SPINE_REPAIRED", entry,
                "恢复书脊项 $idref 的正文引用", EpubReadability.L1)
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
