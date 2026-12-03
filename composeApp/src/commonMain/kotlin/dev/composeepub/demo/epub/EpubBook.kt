package dev.composeepub.demo.epub

import okio.FileSystem
import okio.IOException
import okio.Path

class EpubBook private constructor(
    archive: FileSystem,
    val title: String,
    private val spine: List<EpubSpineItem>,
    chapterTitles: Map<String, String>,
    private val embeddedFonts: EpubFonts,
) {
    private var archive: FileSystem? = archive

    val chapters: List<EpubChapterRef> = spine.map { EpubChapterRef(it.path, chapterTitles[it.path]) }

    /** OPF 清单中的字体候选，按清单顺序排列。 */
    val fonts: List<EpubFontRef> get() = embeddedFonts.refs

    /** [index] 是 [chapters] 的下标。章节的 spineIndex 是原 OPF 中从零开始的序号。 */
    fun loadChapter(index: Int): EpubChapter {
        val zip = checkNotNull(archive) { "EPUB 已关闭" }
        val item = spine.getOrNull(index) ?: throw IndexOutOfBoundsException("章节索引超出范围：$index")
        val bytes = zip.readEpubEntry(item.path, MAX_EPUB_CHAPTER_BYTES)
            ?: throw IOException("找不到 EPUB 章节「${item.path}」")
        return readEpubChapter(zip, item, bytes.decodeEpubText())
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
                return EpubBook(zip, title, publication.spine, publication.chapterTitles, publication.fonts)
            } catch (error: Throwable) {
                zip.close()
                throw error
            }
        }
    }
}

data class EpubChapterRef(val path: String, val title: String?)
