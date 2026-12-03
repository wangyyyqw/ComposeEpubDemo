package dev.composeepub.demo.library

import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.parser.Parser
import dev.composeepub.demo.epub.isExplicitlyClosedTree
import dev.composeepub.demo.position.comparePointCfis
import okio.FileSystem
import okio.Path

private const val MAX_BOOKMARK_FILE_BYTES = 4L * 1024 * 1024

/** 只读取已提交文件。损坏时不清理、不迁移、不覆盖原字节。 */
internal fun readBookmarks(files: FileSystem, path: Path, bookId: String): List<ReaderBookmark> {
    if (!files.exists(path)) return emptyList()
    val size = files.metadata(path).size ?: throw ReaderBookmarkException("无法读取书签文件")
    if (size > MAX_BOOKMARK_FILE_BYTES) throw ReaderBookmarkException("书签文件超过 4 MiB")
    val xml = files.read(path) { readUtf8() }
    val root = Parser.xmlParser().setTrackPosition(true).parseInput(xml, "").children().singleOrNull()
    if (root == null || root.normalName() != "bookmarks" || root.attr("version") != "1" ||
        root.attr("bookId") != bookId || !root.isExplicitlyClosedTree(xml) ||
        root.children().any { it.normalName() != "bookmark" }
    ) throw ReaderBookmarkException("书签文件损坏、身份不匹配或版本不受支持")
    val ids = mutableSetOf<String>()
    val cfis = mutableSetOf<String>()
    return root.children().map { element ->
        val bookmark = parseBookmark(element)
        if (!ids.add(bookmark.id) || !cfis.add(bookmark.cfi)) throw ReaderBookmarkException("书签文件含重复记录")
        bookmark
    }.sortedWith(readerBookmarkOrder)
}

private fun parseBookmark(element: Element): ReaderBookmark {
    val id = element.attr("id")
    val chapter = element.attr("chapterIndex").toIntOrNull()
    val createdAt = element.attr("createdAt").toLongOrNull()
    val children = element.children()
    val cfi = children.singleOrNull { it.normalName() == "cfi" }?.wholeText()
    val label = children.singleOrNull { it.normalName() == "label" }?.wholeText()
    if (!id.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*")) || chapter == null || chapter < 0 || createdAt == null ||
        cfi == null || comparePointCfis(cfi, cfi) == null || label == null || children.size != 2 ||
        children.any { it.children().isNotEmpty() }
    ) throw ReaderBookmarkException("书签记录损坏")
    return ReaderBookmark(id, cfi, chapter, label, createdAt)
}

/** 临时文件完整写入且原子替换成功后才发布；异常不会修改旧文件。 */
internal fun writeBookmarks(files: FileSystem, path: Path, bookId: String, bookmarks: List<ReaderBookmark>) {
    val bytes = bookmarkXml(bookId, bookmarks).encodeToByteArray()
    if (bytes.size > MAX_BOOKMARK_FILE_BYTES) throw ReaderBookmarkException("书签文件超过 4 MiB")
    val temporary = path.parent!! / "bookmarks.xml.tmp"
    try {
        files.write(temporary) { write(bytes) }
        files.atomicMove(temporary, path)
    } finally {
        files.delete(temporary, mustExist = false)
    }
}

private fun bookmarkXml(bookId: String, bookmarks: List<ReaderBookmark>): String = buildString {
    append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><bookmarks version=\"1\" bookId=\"")
    append(bookId).append("\">")
    bookmarks.forEach { bookmark ->
        append("<bookmark id=\"").append(bookmark.id).append("\" chapterIndex=\"").append(bookmark.chapterIndex)
        append("\" createdAt=\"").append(bookmark.createdAt).append("\"><cfi>")
        append(bookmark.cfi.bookmarkXmlText()).append("</cfi><label>")
        append(bookmark.label.bookmarkXmlText()).append("</label></bookmark>")
    }
    append("</bookmarks>")
}

private fun String.bookmarkXmlText(): String = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
