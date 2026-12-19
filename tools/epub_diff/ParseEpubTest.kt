package dev.composeepub.demo.epub

import dev.composeepub.demo.position.ChapterCfiIndex
import java.io.File
import java.util.Base64
import kotlin.test.Test
import okio.Path.Companion.toPath

/** 由 compare_epub.py 临时接入桌面测试，逐章写出原始解析结果。 */
class ParseEpubTest {
    @Test fun capture() {
        val dir = File(System.getenv("EPUB_DIFF_DIR"))
        File(dir, "inputs").readLines().forEachIndexed { index, path ->
            File(dir, "k$index").bufferedWriter().use { out ->
                fun emit(key: String, value: String) {
                    out.appendLine("$key\t${Base64.getEncoder().encodeToString(value.encodeToByteArray())}")
                }
                val book = try { EpubBook.open(path.toPath()) } catch (e: Exception) {
                    emit("error", e.toString())
                    return@use
                }
                try {
                    emit("cover", book.coverPath.orEmpty())
                    emit("source", book.tocSource.name.lowercase())
                    book.fonts.forEachIndexed { n, font -> emit("font.$n", book.resolveResourcePath("", font.path).orEmpty()) }
                    fun toc(items: List<EpubTocEntry>, prefix: String) {
                        items.forEachIndexed { i, item ->
                            emit("$prefix.$i", "${item.title}|${item.target?.chapterIndex}|${item.target?.fragment.orEmpty()}")
                            toc(item.children, "$prefix.$i")
                        }
                    }
                    toc(book.toc, "toc")
                    for (i in book.chapters.indices) try {
                        captureChapter(book, i, ::emit)
                    } catch (e: Exception) { emit("error.$i", e.toString()) }
                } finally { book.close() }
            }
        }
    }

    private fun captureChapter(book: EpubBook, i: Int, emit: (String, String) -> Unit) {
        val chapter = book.loadChapter(i)
        val index = ChapterCfiIndex(chapter)
        emit("path.$i", chapter.path)
        chapter.styleSheets.filter { it.path != chapter.path }.forEachIndexed { n, sheet -> emit("css.$i.$n", sheet.path) }
        var text = 0
        var element = 0
        var image = 0
        fun visit(node: EpubNode, path: List<Int>) {
            when (node) {
                is EpubText -> {
                    val cfi = checkNotNull(index.pointAt(path, 0))
                    val end = checkNotNull(index.pointAt(path, node.text.length))
                    check(index.resolve(cfi) != null && index.resolve(end) != null)
                    emit("cfi.$i.$text", cfi)
                    emit("text.$i.${text++}", node.text)
                }
                is EpubElement -> {
                    emit("node.$i.${element++}", node.tag + "|" + index.pointAt(path))
                    if (node.tag == "img" || node.tag == "image") {
                        val href = listOf("src", "xlink:href", "href").firstNotNullOfOrNull(node.attributes::get)
                        if (href != null) emit("image.$i.${image++}", book.resolveResourcePath(chapter.path, href).orEmpty())
                    }
                    node.children.forEachIndexed { n, child -> visit(child, path + n) }
                }
            }
        }
        val body = chapter.root.children.indexOfFirst { it is EpubElement && it.tag == "body" }
        visit(chapter.root.children[body], listOf(body))
    }
}
