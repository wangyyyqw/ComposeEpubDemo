package dev.composeepub.demo.epub

import com.fleeksoft.ksoup.parser.Parser
import dev.composeepub.demo.position.ChapterCfiIndex

enum class EpubLinkKind { Link, Footnote, Endnote, Backlink }

/** 引用位置保留原始 DOM 路径，标签文字不包含生成内容。 */
data class EpubLink(
    val sourcePath: List<Int>,
    val href: String?,
    val label: String,
    val kind: EpubLinkKind,
    val inlineNote: String? = null,
)

/** 不在 spine 中的脚注文档没有可翻页的章节索引或 CFI。 */
data class EpubLinkDestination(
    val path: String,
    val fragment: String?,
    val chapterIndex: Int?,
    val cfi: String?,
)

/** 注文结构保留作者标签与属性，供同一 CSS 引擎计算样式。 */
data class EpubFootnote(
    val kind: EpubLinkKind,
    val text: String,
    val imagePaths: List<String>,
    val root: EpubElement,
    val definitionPath: List<Int>?,
)

data class EpubResolvedLink(
    val reference: EpubLink,
    val destination: EpubLinkDestination?,
    val footnote: EpubFootnote?,
)

internal fun readEpubLinks(chapter: EpubChapter, checkCancellation: () -> Unit = {}): List<EpubLink> = buildList {
    fun visit(element: EpubElement, path: List<Int>) {
        checkCancellation()
        val href = if (element.tag in setOf("a", "area")) {
            element.attributes["href"] ?: element.attributes["xlink:href"]
        } else null
        val direct = element.directNote()
        if (!href.isNullOrBlank() || direct != null) {
            add(EpubLink(path, href?.trim(), element.noteText(includeBacklinks = true, checkCancellation = checkCancellation), element.referenceKind(direct),
                direct?.let { it.text ?: it.imageSource }))
        }
        if (element.tag in ignoredNoteTags) return
        for ((index, child) in element.children.withIndex()) {
            checkCancellation()
            if (child is EpubElement) visit(child, path + index)
        }
    }
    visit(chapter.root, emptyList())
    checkCancellation()
}

internal fun resolveEpubLink(
    book: EpubBook, source: EpubChapter, reference: EpubLink, checkCancellation: () -> Unit = {},
): EpubResolvedLink {
    checkCancellation()
    val linked = reference.href?.let { book.linkedDocument(source, it, checkCancellation) }
    val destination = linked?.let { (chapter, fragment) ->
        checkCancellation()
        val index = book.chapters.indexOfFirst { it.path == chapter.path }.takeIf { it >= 0 }
        EpubLinkDestination(chapter.path, fragment, index,
            index?.let { ChapterCfiIndex(chapter).cfiForFragmentWithCancellation(fragment, checkCancellation) })
    }
    checkCancellation()
    val footnote = when {
        reference.kind == EpubLinkKind.Backlink -> null
        reference.inlineNote != null -> directFootnote(reference, source, checkCancellation)
        linked != null -> linkedFootnote(linked.first, linked.second, reference, checkCancellation)
        else -> null
    }
    checkCancellation()
    return EpubResolvedLink(reference, destination, footnote)
}

private fun linkedFootnote(
    chapter: EpubChapter, fragment: String?, reference: EpubLink, checkCancellation: () -> Unit,
): EpubFootnote? {
    if (fragment.isNullOrEmpty()) return null
    val path = chapter.root.findFragmentPath(fragment, checkCancellation)
    if (path.isEmpty()) return null
    val chain = chapter.root.elementChain(path, checkCancellation) ?: return null
    val semantic = chain.indexOfLast { it.definitionKind() != null }
    val note = reference.kind == EpubLinkKind.Footnote || reference.kind == EpubLinkKind.Endnote
    if (semantic < 0 && !note) return null
    val block = chain.indexOfLast { it.tag in noteBlockTags }
    val depth = when {
        semantic >= 0 && (!chain[semantic].isNoteGroup() || block <= semantic) -> semantic
        block >= 0 -> block
        else -> chain.lastIndex
    }
    val root = chain[depth].withoutBacklinks(checkCancellation)
    val kind = if (semantic >= 0) checkNotNull(chain[semantic].definitionKind()) else reference.kind
    return EpubFootnote(kind, root.noteText(reference.label, checkCancellation = checkCancellation),
        root.noteImages(chapter.path, checkCancellation), root, path.take(depth))
}

private fun directFootnote(reference: EpubLink, chapter: EpubChapter, checkCancellation: () -> Unit): EpubFootnote {
    val direct = checkNotNull(chapter.root.elementChain(reference.sourcePath, checkCancellation)?.last()?.directNote())
    val parsed = Parser.htmlParser().parseEpubMarkup("<body>${direct.text.orEmpty()}</body>", chapter.path, checkCancellation)
    var root = checkNotNull(parsed.childNamed("html")?.childNamed("body"))
        .toEpubElement(chapter.path, 1, checkCancellation).withoutBacklinks(checkCancellation)
    direct.imageSource?.let { source ->
        // 这些脚注属性中的 file: 表示相对包内资源，不是宿主文件系统路径。
        val href = if (source.startsWith("file:", ignoreCase = true)) source.substring(5) else source
        root = root.copy(children = root.children + EpubElement("img", mapOf("src" to href), emptyList()))
    }
    return EpubFootnote(EpubLinkKind.Footnote, root.noteText(checkCancellation = checkCancellation),
        root.noteImages(chapter.path, checkCancellation), root, null)
}

private fun EpubElement.elementChain(path: List<Int>, checkCancellation: () -> Unit = {}): List<EpubElement>? {
    checkCancellation()
    val result = mutableListOf(this)
    var element = this
    for (index in path) {
        checkCancellation()
        element = element.children.getOrNull(index) as? EpubElement ?: return null
        result.add(element)
    }
    return result
}

private fun EpubElement.referenceKind(direct: DirectNote?): EpubLinkKind = when {
    isBacklink() -> EpubLinkKind.Backlink
    hasSemantics("endnote", "rearnote", "doc-endnote") -> EpubLinkKind.Endnote
    direct != null || hasSemantics("noteref", "footnote", "doc-noteref", "doc-footnote") ||
        classTokens().any { "noteref" in it || "footnote" in it } -> EpubLinkKind.Footnote
    else -> EpubLinkKind.Link
}

private fun EpubElement.definitionKind(): EpubLinkKind? = when {
    tag in setOf("a", "img", "image", "span", "sup", "sub") -> null
    hasSemantics("endnote", "endnotes", "rearnote", "doc-endnote", "doc-endnotes") ||
        classTokens().any { "endnote" in it } -> EpubLinkKind.Endnote
    hasSemantics("footnote", "footnotes", "doc-footnote") || classTokens().any {
        it in definitionClasses || it == "footnote" && tag == "aside"
    } -> EpubLinkKind.Footnote
    else -> null
}

private fun EpubElement.isNoteGroup(): Boolean = hasSemantics("footnotes", "endnotes", "doc-endnotes") ||
    classTokens().any { it in setOf("footnotes", "endnotes", "duokan-footnote-content", "reeden-footnote-content") }

private fun EpubElement.hasSemantics(vararg names: String): Boolean = attributes.any { (key, value) ->
    (key == "role" || key == "epub:type" || key.endsWith(":type")) &&
        value.lowercase().split(whitespace).any { it in names }
}

private fun EpubElement.classTokens(): List<String> = attributes["class"].orEmpty().lowercase().split(whitespace)

private fun EpubElement.isBacklink(): Boolean = hasSemantics("backlink", "doc-backlink") ||
    classTokens().any { it in setOf("duokan-footnote-back", "footnote-backref") }

private data class DirectNote(val text: String?, val imageSource: String?)

private fun EpubElement.directNote(): DirectNote? {
    if (isBacklink()) return null
    val attributes = attributes.mapKeys { it.key.lowercase() }
    val values = directNoteAttributes.mapNotNull { name ->
        attributes[name]?.trim()?.takeIf { it.isNotEmpty() }?.let { name to it }
    }
    val text = values.firstOrNull { (name, value) ->
        name !in directImageAttributes || !value.isNoteImageSource()
    }?.second
        ?: if (tag in setOf("img", "image") && classTokens().any { "footnote" in it }) {
            listOfNotNull(attributes["alt"], attributes["title"]).firstOrNull { it.isNotBlank() }?.trim()
        } else null
    val image = values.firstOrNull { it.first in directImageAttributes && it.second.isNoteImageSource() }?.second
    return if (text != null || image != null) DirectNote(text, image) else null
}

private fun String.isNoteImageSource(): Boolean = startsWith("file:", ignoreCase = true) ||
    (!whitespace.containsMatchIn(this) && noteImageExtension.containsMatchIn(this))

private fun EpubElement.withoutBacklinks(checkCancellation: () -> Unit): EpubElement = copy(children = children.mapNotNull { child ->
    checkCancellation()
    when (child) {
        is EpubText -> child
        is EpubElement -> if (child.isBacklink() || child.tag in ignoredNoteTags) null else child.withoutBacklinks(checkCancellation)
    }
})

private fun EpubElement.noteText(
    label: String = "", includeBacklinks: Boolean = false, checkCancellation: () -> Unit = {},
): String {
    val text = StringBuilder()
    fun visit(node: EpubNode) {
        checkCancellation()
        if (node is EpubText) {
            text.append(node.text)
            checkCancellation()
            return
        }
        node as EpubElement
        if ((!includeBacklinks && node.isBacklink()) || node.tag in ignoredNoteTags) return
        if (node.tag == "br") text.append('\n')
        if (node.tag in noteBlockTags && text.isNotEmpty()) text.append('\n')
        for (child in node.children) visit(child)
        if (node.tag in noteBlockTags) text.append('\n')
    }
    visit(this)
    checkCancellation()
    var result = text.toString().split('\n').map { checkCancellation(); it.trim().replace(whitespace, " ") }
        .filter { checkCancellation(); it.isNotEmpty() }.joinToString("\n")
    checkCancellation()
    if (label.isNotBlank() && result.startsWith(label)) result = result.removePrefix(label).trimStart()
    checkCancellation()
    return result
}

private fun EpubElement.noteImages(path: String, checkCancellation: () -> Unit): List<String> = buildList {
    fun visit(element: EpubElement) {
        checkCancellation()
        if (element.tag in setOf("img", "image")) {
            val href = element.attributes["src"] ?: element.attributes["href"] ?: element.attributes["xlink:href"]
            href?.let { resolveEpubPath(path, it) }?.let(::add)
        }
        for (child in element.children) {
            checkCancellation()
            if (child is EpubElement) visit(child)
        }
    }
    visit(this@noteImages)
}.distinct()

private val whitespace = Regex("[\\s\\u00a0]+")
private val ignoredNoteTags = setOf("script", "style", "head", "noscript")
private val noteBlockTags = setOf("p", "div", "li", "aside", "section", "blockquote", "dd", "td", "ul", "ol")
private val directNoteAttributes = listOf(
    "data-wr-footernote", "reader_footer_note", "js_readerfooternote", "data-reeden-footnote-body", "zy-footnote",
)
private val directImageAttributes = setOf("data-wr-footernote", "reader_footer_note", "js_readerfooternote", "zy-footnote")
private val noteImageExtension = Regex("\\.(?:apng|avif|bmp|gif|jpe?g|png|svg|webp)(?:[?#].*)?$", RegexOption.IGNORE_CASE)
private val definitionClasses = setOf(
    "duokan-footnote-content", "duokan-footnote-item", "reeden-footnote-content", "reeden-footnote-item",
    "qqreader-footnote", "zhangyue-footnote", "epub-footnote", "footnotes",
)
