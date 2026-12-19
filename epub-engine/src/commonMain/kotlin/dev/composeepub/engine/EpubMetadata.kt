package dev.composeepub.engine

import dev.composeepub.demo.epub.EpubBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import okio.Path

typealias EpubChapterRef = dev.composeepub.demo.epub.EpubChapterRef
typealias EpubTocEntry = dev.composeepub.demo.epub.EpubTocEntry
typealias EpubTocSource = dev.composeepub.demo.epub.EpubTocSource

/** 可在归档关闭后保留的书架信息。章节按阅读顺序排列，目录保留分组和子项。 */
class EpubMetadata internal constructor(book: EpubBook, val coverBytes: ByteArray? = null) {
    val title: String = book.title
    val author: String = book.author
    /** OPF 首个语言声明，缺失时为空字符串。 */
    val language: String = book.language
    val publisher: String = book.publisher
    val publicationDate: String = book.date
    val description: String = book.description
    val identifier: String = book.identifier
    val chapters: List<EpubChapterRef> = book.chapters
    val toc: List<EpubTocEntry> = book.toc
    val tocSource: EpubTocSource = book.tocSource
    val contents: EpubContents by lazy { EpubContents(this) }
    val coverPath: String? = book.coverPath
    /** 清单中已恢复和仍缺失的图片、字体数，不统计解码错误。 */
    val resourceRepairCount: Int = book.resourceRepairCount
    val missingResourceCount: Int = book.missingResourceCount
    /** 仅包含多看布局扩展的解析告警。 */
    val layoutWarnings: List<String> = book.layoutExtension.warnings
}

/**
 * 在后台打开本地 EPUB 并在返回前关闭，无需字体、图片缓存或阅读会话。
 * 仅在 [includeCover] 为真时读取封面原始字节。封面缺失、不可读或超限时返回的 coverBytes 为空。
 */
suspend fun readEpubMetadata(file: Path, includeCover: Boolean = false): EpubMetadata =
    withContext(Dispatchers.IO) {
        val book = EpubBook.open(file)
        try {
            val cover = if (includeCover) book.coverPath?.let(book::readResource) else null
            EpubMetadata(book, cover)
        } finally {
            book.close()
        }
    }
