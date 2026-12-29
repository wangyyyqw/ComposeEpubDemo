package dev.composeepub.demo.epub

import dev.composeepub.demo.position.cfiMatchesChapterPackage
import dev.composeepub.demo.position.BookProgressIndex
import dev.composeepub.demo.concurrent.ReaderLock
import dev.composeepub.engine.EpubReadability
import okio.Buffer
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.use

/** 归档锁内只复用未分类的原始目标文档，生命周期和容量由阅读会话管理。 */
internal interface LinkedDocumentCache {
    fun linkedDocument(path: String, load: () -> EpubChapter?): EpubChapter?
    fun noteIndex(chapter: EpubChapter, checkCancellation: () -> Unit, links: List<EpubLink>? = null): ChapterDocumentIndex
}

class EpubBook private constructor(
    archive: FileSystem,
    val title: String,
    publication: EpubPackage,
    private val resourcePaths: EpubResourcePaths,
) {
    private val lock = ReaderLock()
    private var archive: FileSystem? = archive
    private val spine = publication.spine
    internal val pageProgressionRtl = publication.pageProgressionRtl
    private val documentTargets = publication.documentTargets
    private val embeddedFonts = publication.fonts
    private val documents = publication.documents
    private val linkedDocumentTargets = EpubDocumentTargets(documents)

    /** 保留实际打开的包路径和首个语言声明，直接扫描章节时没有包路径。 */
    internal val opfPath: String? = publication.opfPath
    internal val language: String = publication.language
    internal val publisher = publication.publisher
    internal val date = publication.date
    internal val description = publication.description
    internal val identifier = publication.identifier
    internal val issues get() = lock.withLock { (archive as? CheckedArchive)?.snapshot().orEmpty() }
    val author: String = publication.author
    val coverPath: String? = publication.coverPath
    val toc: List<EpubTocEntry> = publication.navigation.entries
    val tocSource: EpubTocSource = publication.navigation.source
    val chapterTitles: Map<String, String> = publication.navigation.chapterTitles
    val chapters: List<EpubChapterRef> = spine.map { EpubChapterRef(it.path, chapterTitles[it.path]) }
    /** 按章节顺序保留的 OPF `itemref` 属性，不读取章节正文。 */
    val spineProperties: List<EpubSpineProperties> = spine.map(EpubSpineItem::properties)
    /** 可选固定版扩展的解析结果；告警不会阻止打开书籍。 */
    val layoutExtension: EpubLayoutExtension = publication.layoutExtension
    /** 归档未压缩字节权重；不读取章节，不与书库字数统计混用。 */
    val progressIndex: BookProgressIndex = publication.progressIndex
    /** 按 manifest 图片／字体项统计的资源恢复次数；同一嗅探别名的缓存复用只计一次。 */
    val resourceRepairCount: Int = publication.resourceRepairCount
    /** 清单中经路径恢复与内容嗅探后仍找不到的图片和字体，解码失败不计为缺失。 */
    internal val missingResourceCount: Int = publication.missingResourceCount

    /** 只按真实 spine 包路径匹配 [chapters] 下标；正文端点由目标章分页后验证。此方法不读取章节。 */
    fun chapterIndexForCfi(cfi: String): Int? = spine.indexOfFirst { item ->
        cfiMatchesChapterPackage(cfi, item.packageCfiPath, item.index)
    }.takeIf { it >= 0 }

    /** 从包内文档路径解析链接。外链或找不到对应章节时返回空值。 */
    fun resolveDocumentTarget(basePath: String, href: String): EpubDocumentTarget? =
        resolveEpubDocumentReference(basePath, href)?.let(documentTargets::resolve)

    /** 解析原始链接及脚注载荷。目标章节按需读取，未解析的链接仍保留原始引用。 */
    fun resolveLink(chapter: EpubChapter, sourcePath: List<Int>): EpubResolvedLink? = lock.withLock {
        val reference = chapter.links.firstOrNull { it.sourcePath == sourcePath } ?: return@withLock null
        resolveEpubLink(this, chapter, reference)
    }

    /** 已命中的引用无需再次扫描来源章；取消回调仅在当前目标与载荷准备期间使用。 */
    internal fun resolveLinkWithCancellation(
        chapter: EpubChapter, reference: EpubLink, cache: LinkedDocumentCache? = null, checkCancellation: () -> Unit,
    ): EpubResolvedLink = lock.withLock { resolveEpubLink(this, chapter, reference, checkCancellation, cache) }

    internal fun linkedDocument(
        source: EpubChapter, href: String, cache: LinkedDocumentCache? = null, checkCancellation: () -> Unit = {},
    ): Pair<EpubChapter, String?>? = lock.withLock {
        checkCancellation()
        val reference = resolveEpubDocumentReference(source.path, href) ?: return@withLock null
        val target = linkedDocumentTargets.resolve(reference) ?: return@withLock null
        if (target.path == source.path) return@withLock source to reference.fragment
        val zip = checkNotNull(archive) { "EPUB 已关闭" }
        val chapter = readLinkedDocument(zip, documents[target.chapterIndex], cache, checkCancellation)
        chapter?.let { it to reference.fragment }
    }

    private fun readLinkedDocument(
        zip: FileSystem, item: EpubSpineItem, cache: LinkedDocumentCache?, checkCancellation: () -> Unit,
    ): EpubChapter? {
        fun load(): EpubChapter? {
            val bytes = zip.readOptionalEpubEntry(item.path, MAX_EPUB_CHAPTER_BYTES) ?: return null
            checkCancellation()
            return try {
                val text = bytes.decodeEpubText()
                checkCancellation()
                // 只读 DOM 和样式，避免沿回链递归解析来源章。
                readEpubChapterContent(zip, item, text, resourcePaths, checkCancellation)
            } catch (_: IOException) {
                null
            }
        }
        return if (cache == null) load() else cache.linkedDocument(item.path, ::load)
    }

    /** OPF 清单中的字体候选，按清单顺序排列。 */
    val fonts: List<EpubFontRef> get() = embeddedFonts.refs

    /** [index] 是 [chapters] 的下标。章节的 spineIndex 是原 OPF 中从零开始的序号。 */
    fun loadChapter(index: Int): EpubChapter = loadChapterWithCancellation(index) {}

    /** 取消回调仅用于本次章节准备，不存入返回的 DOM 或延迟链接。 */
    fun loadChapterWithCancellation(index: Int, checkCancellation: () -> Unit): EpubChapter =
        loadChapterForReading(index, null, checkCancellation)

    internal fun loadChapterForReading(
        index: Int, cache: LinkedDocumentCache?, checkCancellation: () -> Unit,
    ): EpubChapter = lock.withLock {
        checkCancellation()
        val zip = checkNotNull(archive) { "EPUB 已关闭" }
        val item = spine.getOrNull(index) ?: throw IndexOutOfBoundsException("章节索引超出范围：$index")
        val text = zip.readEpubEntry(item.path, MAX_EPUB_CHAPTER_BYTES, checkCancellation)?.decodeEpubText()
            ?: throw IOException("找不到 EPUB 章节「${item.path}」")
        checkCancellation()
        val chapter = readEpubChapterContent(zip, item, text, resourcePaths, checkCancellation)
        val kinds = linkedEpubNoteKinds(chapter, { spine.getOrNull(index + it)?.path }, checkCancellation, cache) { path, notes ->
            // 仅注号配对复用目标自己的书脊信息。普通跳转的探测文档不进入会话缓存。
            val target = notes?.let { linkedDocumentTargets.resolve(EpubDocumentReference(path, null)) }
            if (target?.path == path) readLinkedDocument(zip, documents[target.chapterIndex], notes, checkCancellation)
            else readLinkedDocument(zip, item.copy(path = path), null, checkCancellation)
        }
        checkCancellation()
        chapter.copy(noteReferenceKinds = kinds, layoutExtension = layoutExtension,
            scanSequence = text.length <= 2048 && zip.isScanSequence(index))
    }

    /** 与墨屿一致，只查看 ZIP 目录中连续八个同模式短章节，不解压相邻正文。 */
    private fun FileSystem.isScanSequence(index: Int): Boolean {
        if (spine.size < 8) return false
        val digits = Regex("[0-9]+")
        val pattern = spine[index].sourceHref.replace(digits, "#")
        fun short(i: Int): Boolean {
            val item = spine.getOrNull(i) ?: return false
            return item.sourceHref.replace(digits, "#") == pattern &&
                (metadataOrNull("/${item.path}".toPath())?.size ?: Long.MAX_VALUE) <= 2048
        }
        if (!short(index)) return false
        var count = 1
        for (step in listOf(-1, 1)) {
            var i = index + step
            while (short(i)) {
                if (++count == 8) return true
                i += step
            }
        }
        return false
    }

    /** 只解析真实资源路径，不读取资源；脚注导出仍保留其文档相对 URL。 */
    internal fun resolveResourcePath(basePath: String, href: String): String? = resourcePaths.resolve(basePath, href)

    /** 只枚举脚注图片的实际归档键，不读取或解码；最多检查前 64 个原始 spine href 槽位。 */
    internal fun footnoteImageCandidates(url: String): List<String> = buildList {
        val seen = mutableSetOf<String>()
        fun addActual(path: String?) {
            if (path != null && seen.add(path)) add(path)
        }

        val direct = url.replace('\\', '/').trimStart('/')
        addActual(direct.takeIf(resourcePaths::containsExact))
        addActual(resourcePaths.resolveFromDirectory("", url))
        for (item in spine.take(64)) {
            val directory = item.sourceHref.substringBeforeLast('/', "")
            addActual(resourcePaths.resolveFromDirectory(directory, url))
        }
    }

    /** 候选已是资源索引中的实际键；读取其原有图像头准入信息，但不做文件名恢复。 */
    internal fun footnoteImageMetadata(path: String): EpubImageMetadata = probeImageResource(path)

    /** 只读 exact ZIP 键；超限／未知大小拒绝，只有完整载荷 I/O 失败才允许换候选。 */
    internal fun readFootnoteImageCandidate(path: String, maxBytes: Long): EpubExactEntryRead = lock.withLock {
        val zip = checkNotNull(archive) { "EPUB 已关闭" }
        val limit = minOf(maxBytes, MAX_EPUB_RESOURCE_BYTES)
        if (limit < 0) return@withLock EpubExactEntryRead.Rejected
        zip.readExactEpubEntry(path, limit)
    }

    /** 读取规范包内路径对应的字节。条目缺失、不可读或超过大小限制时返回空值。 */
    fun readResource(path: String): ByteArray? = readResource(path, MAX_EPUB_RESOURCE_BYTES)

    /** 在完整条目分配前应用调用方限额，同时保留通用资源上限。 */
    internal fun readResource(path: String, maxBytes: Long): ByteArray? = lock.withLock {
        val zip = checkNotNull(archive) { "EPUB 已关闭" }
        val entry = normalizeEpubPath(path) ?: return@withLock null
        zip.readOptionalEpubEntry(entry, minOf(maxBytes, MAX_EPUB_RESOURCE_BYTES))
    }

    /** 仅准备期使用；目录存在、头可读及可解析尺寸分开表达，不保留原字节或调用期回调。 */
    internal fun probeImageResource(path: String, checkCancellation: () -> Unit = {}): EpubImageMetadata = lock.withLock {
        checkCancellation()
        val zip = checkNotNull(archive) { "EPUB 已关闭" }
        val normalized = normalizeEpubPath(path)
            ?: return@withLock EpubImageMetadata(path, false, null, null)
        // 探测原始归档键，不把缺失的全屏候选恢复成其他目录的同名资源。
        val entry = try { zip.findEpubEntry(normalized, recoverFileName = false) } catch (_: IOException) {
            checkCancellation()
            return@withLock EpubImageMetadata(normalized, null, null, null)
        }
        checkCancellation()
        if (entry == null) return@withLock EpubImageMetadata(normalized, false, null, null)
        val actual = entry.first.toString().trimStart('/')
        val uncompressedBytes = entry.second.size?.takeIf { it >= 0 }
        val bytes = try {
            zip.source(entry.first).use { source ->
                val head = Buffer()
                while (head.size < EPUB_IMAGE_HEADER_BYTES) {
                    checkCancellation()
                    val count = source.read(head, minOf(8192L, EPUB_IMAGE_HEADER_BYTES - head.size))
                    checkCancellation()
                    if (count == -1L) break
                }
                head.readByteArray()
            }
        } catch (_: IOException) {
            checkCancellation()
            return@withLock EpubImageMetadata(actual, true, false, null, uncompressedBytes)
        }
        checkCancellation()
        EpubImageMetadata(actual, true, true, readEpubImageSize(bytes, checkCancellation), uncompressedBytes)
    }

    /** 缺失、不可读、空字节或保护无法还原时返回空值；非空损坏字体保留字节且媒体类型为空。 */
    fun readFont(path: String): EpubFont? = lock.withLock {
        val zip = checkNotNull(archive) { "EPUB 已关闭" }
        val entry = normalizeEpubPath(path) ?: return@withLock null
        embeddedFonts.read(zip, entry)
    }

    fun close() = lock.withLock {
        val zip = archive ?: return@withLock
        archive = null
        zip.close()
    }

    companion object {
        fun open(file: Path): EpubBook = open(file, includeSpineCoverFallback = true)

        /** 阅读时只用书目声明的封面，避免扫描书脊提取书架候选。 */
        internal fun openForReading(file: Path): EpubBook = open(file, includeSpineCoverFallback = false)

        private fun open(file: Path, includeSpineCoverFallback: Boolean): EpubBook {
            val zip = CheckedArchive(openEpubArchive(file))
            try {
                val archiveNames = readEpubArchiveEntryNames(file, zip.checksums)
                zip.checkContainer()
                val publication = try {
                    readEpubPackage(zip, archiveEntryNames = archiveNames,
                        includeSpineCoverFallback = includeSpineCoverFallback)
                } catch (error: IOException) {
                    if (error is EpubOpenFailure) throw error
                    throw EpubOpenFailure("E_PACKAGE", error.message.orEmpty(), error)
                }
                zip.reportPackage(publication)
                val resourceNames = archiveNames.ifEmpty {
                    zip.listRecursively("/".toPath()).map { it.toString().removePrefix("/") }.toList()
                }.filter { zip.metadataOrNull("/$it".toPath())?.isRegularFile == true }
                val title = publication.title ?: file.name.substringBeforeLast('.').ifEmpty { "未命名书籍" }
                return EpubBook(zip, title, publication, EpubResourcePaths(resourceNames, publication.resourceAliases,
                    publication.declaredCoverPath))
            } catch (error: Throwable) {
                zip.close()
                throw error
            }
        }
    }
}

internal class EpubOpenFailure(val code: String, message: String, cause: Throwable? = null) : IOException(message, cause)

private fun CheckedArchive.checkContainer() {
    for (path in listOf("META-INF/license.lcpl", "META-INF/sinf.xml")) {
        if (metadataOrNull("/$path".toPath())?.isRegularFile == true) {
            throw EpubOpenFailure("E_EPUB_ENCRYPTED", "检测到受保护的 EPUB（$path），不支持读取")
        }
    }
    if (readOptionalEpubEntry("mimetype", 128)?.decodeToString() != "application/epub+zip") {
        record("E_OCF", "mimetype", "缺少或未正确声明 EPUB 类型，继续检查包结构", EpubReadability.L1)
    }
}

private fun CheckedArchive.reportPackage(book: EpubPackage) {
    if (book.opfPath == null) record("E_OPF_RECOVERED", "", "按文件名恢复阅读顺序", EpubReadability.L3)
    if (book.layoutExtension.warnings.isNotEmpty()) record("E_LAYOUT", "META-INF/duokan-extension.xml",
        book.layoutExtension.warnings.joinToString("，"), EpubReadability.L1)
}

data class EpubChapterRef(val path: String, val title: String?)
