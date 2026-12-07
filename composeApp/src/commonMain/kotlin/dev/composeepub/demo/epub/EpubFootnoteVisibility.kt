package dev.composeepub.demo.epub

/** 正文与比例索引共用定义块归属；原始 DOM 和链接目标保留给导航与脚注弹层。 */
internal fun hiddenEpubNoteDefinitions(
    chapter: EpubChapter, links: Collection<EpubLink>, checkCancellation: () -> Unit,
): Set<List<Int>> {
    val hidden = mutableSetOf<List<Int>>()
    val targets = mutableSetOf<String>()
    for (link in links) {
        checkCancellation()
        if (link.kind != EpubLinkKind.Footnote && link.kind != EpubLinkKind.Endnote) continue
        val target = link.href?.let { resolveEpubDocumentReference(chapter.path, it) }
        if (target?.path == chapter.path) target.fragment?.let(targets::add)
    }
    val ancestors = mutableListOf<Pair<EpubElement, List<Int>>>()
    fun visit(node: EpubElement, path: List<Int>): Boolean {
        checkCancellation()
        if (node.isEpubNoteDefinition()) { hidden += path; return false }
        ancestors += node to path
        var backlink = false
        node.children.forEachIndexed { index, child ->
            checkCancellation()
            if (child is EpubElement) backlink = visit(child, path + index) || backlink
        }
        ancestors.removeAt(ancestors.lastIndex)
        val target = node.attributes["id"] in targets || node.attributes["xml:id"] in targets
        if (target || backlink && node.tag in definitionContainers) {
            hidden += if (node.tag in definitionContainers) path else
                ancestors.lastOrNull { checkCancellation(); it.first.tag in definitionContainers }?.second ?: path
            return false
        }
        val type = node.attributes["epub:type"].orEmpty().lowercase()
        val role = node.attributes["role"].orEmpty().lowercase()
        val classes = node.attributes["class"].orEmpty().lowercase().split(noteSpace)
        return "backlink" in type || role == "doc-backlink" ||
            classes.any { it == "duokan-footnote-back" || it == "footnote-backref" } || backlink
    }
    visit(chapter.root, emptyList())
    checkCancellation()
    return hidden
}

private fun EpubElement.isEpubNoteDefinition(): Boolean {
    if (tag in setOf("a", "img", "image", "span", "sup", "sub")) return false
    val type = attributes["epub:type"].orEmpty().lowercase()
    val role = attributes["role"].orEmpty().lowercase()
    val classes = attributes["class"].orEmpty().lowercase().split(noteSpace)
    if (type.split(noteSpace).contains("footnotes") || type.contains("endnotes") || type in setOf("footnote", "endnote", "rearnote") ||
        role in setOf("doc-footnote", "doc-endnote", "doc-endnotes") || classes.any { it in definitionClasses }) return true
    val noteId = epubNoteLikeId.matches(attributes["id"].orEmpty().trim().lowercase())
    return tag == "aside" && (noteId || classes.any { it == "footnote" || it == "endnote" }) ||
        tag in setOf("li", "dd", "div", "section") && noteId && classes.any { "footnote" in it || "endnote" in it }
}

internal val epubNoteLikeId = Regex("^(?:fn|redfn|n|note|footnote|endnote|rearnote)[\\s._:-]*\\d+(?:[\\s._:-]*\\d+)*$")
private val noteSpace = Regex("\\s+")
private val definitionContainers = setOf("article", "aside", "blockquote", "dd", "div", "dl", "dt", "figcaption", "figure",
    "li", "ol", "p", "section", "td", "th", "ul")
private val definitionClasses = setOf("duokan-footnote-content", "duokan-footnote-item", "reeden-footnote-content",
    "reeden-footnote-item", "qqreader-footnote", "zhangyue-footnote", "epub-footnote", "footnotes", "endnotes")
