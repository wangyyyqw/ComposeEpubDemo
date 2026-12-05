package dev.composeepub.demo.epub

import dev.composeepub.demo.position.cfiMatchesChapterPackage
import dev.composeepub.demo.position.BookProgressIndex
import okio.FileSystem
import okio.IOException
import okio.Path

class EpubBook private constructor(
    archive: FileSystem,
    val title: String,
    publication: EpubPackage,
) {
    private var archive: FileSystem? = archive
    private val spine = publication.spine
    private val documentTargets = publication.documentTargets
    private val embeddedFonts = publication.fonts
    private val documents = publication.documents
    private val linkedDocumentTargets = EpubDocumentTargets(documents)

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

    /** 只按真实 spine 包路径匹配 [chapters] 下标；正文端点由目标章分页后验证。此方法不读取章节。 */
    fun chapterIndexForCfi(cfi: String): Int? = spine.indexOfFirst { item ->
        cfiMatchesChapterPackage(cfi, item.packageCfiPath, item.index)
    }.takeIf { it >= 0 }

    /** 从包内文档路径解析链接。外链或找不到对应章节时返回空值。 */
    fun resolveDocumentTarget(basePath: String, href: String): EpubDocumentTarget? =
        resolveEpubDocumentReference(basePath, href)?.let(documentTargets::resolve)

    /** 解析原始链接及脚注载荷。目标章节按需读取，未解析的链接仍保留原始引用。 */
    fun resolveLink(chapter: EpubChapter, sourcePath: List<Int>): EpubResolvedLink? {
        val reference = chapter.links.firstOrNull { it.sourcePath == sourcePath } ?: return null
        return resolveEpubLink(this, chapter, reference)
    }

    /** 已命中的引用无需再次扫描来源章；取消回调仅在当前目标与载荷准备期间使用。 */
    internal fun resolveLinkWithCancellation(
        chapter: EpubChapter, reference: EpubLink, checkCancellation: () -> Unit,
    ): EpubResolvedLink = resolveEpubLink(this, chapter, reference, checkCancellation)

    internal fun linkedDocument(
        source: EpubChapter, href: String, checkCancellation: () -> Unit = {},
    ): Pair<EpubChapter, String?>? {
        checkCancellation()
        val reference = resolveEpubDocumentReference(source.path, href) ?: return null
        val target = linkedDocumentTargets.resolve(reference) ?: return null
        if (target.path == source.path) return source to reference.fragment
        val zip = checkNotNull(archive) { "EPUB 已关闭" }
        val item = documents[target.chapterIndex]
        val bytes = zip.readOptionalEpubEntry(item.path, MAX_EPUB_CHAPTER_BYTES) ?: return null
        checkCancellation()
        return try {
            val text = bytes.decodeEpubText()
            checkCancellation()
            readEpubChapter(zip, item, text, checkCancellation) to reference.fragment
        } catch (_: IOException) {
            null
        }
    }

    /** OPF 清单中的字体候选，按清单顺序排列。 */
    val fonts: List<EpubFontRef> get() = embeddedFonts.refs

    /** [index] 是 [chapters] 的下标。章节的 spineIndex 是原 OPF 中从零开始的序号。 */
    fun loadChapter(index: Int): EpubChapter = loadChapterWithCancellation(index) {}

    /** 取消回调仅用于本次章节准备，不存入返回的 DOM 或延迟链接。 */
    internal fun loadChapterWithCancellation(index: Int, checkCancellation: () -> Unit): EpubChapter {
        checkCancellation()
        val zip = checkNotNull(archive) { "EPUB 已关闭" }
        val item = spine.getOrNull(index) ?: throw IndexOutOfBoundsException("章节索引超出范围：$index")
        val bytes = zip.readEpubEntry(item.path, MAX_EPUB_CHAPTER_BYTES)
            ?: throw IOException("找不到 EPUB 章节「${item.path}」")
        checkCancellation()
        val text = bytes.decodeEpubText()
        checkCancellation()
        return readEpubChapter(zip, item, text, checkCancellation).copy(layoutExtension = layoutExtension)
    }

    /** 读取规范包内路径对应的字节。条目缺失、不可读或超过大小限制时返回空值。 */
    fun readResource(path: String): ByteArray? {
        val zip = checkNotNull(archive) { "EPUB 已关闭" }
        val entry = normalizeEpubPath(path) ?: return null
        return zip.readOptionalEpubEntry(entry, MAX_EPUB_RESOURCE_BYTES)
    }

    /** 按规范包内路径读取字体。缺失、不可读、格式损坏或受不支持加密保护时返回空值。 */
    fun readFont(path: String): EpubFont? {
        val zip = checkNotNull(archive) { "EPUB 已关闭" }
        val entry = normalizeEpubPath(path) ?: return null
        return embeddedFonts.read(zip, entry)
    }

    fun close() {
        val zip = archive ?: return
        archive = null
        zip.close()
    }

    companion object {
        fun open(file: Path): EpubBook {
            val zip = openEpubArchive(file)
            try {
                val publication = readEpubPackage(zip)
                val title = publication.title ?: file.name.substringBeforeLast('.').ifEmpty { "未命名书籍" }
                return EpubBook(zip, title, publication)
            } catch (error: Throwable) {
                zip.close()
                throw error
            }
        }
    }
}

data class EpubChapterRef(val path: String, val title: String?)
