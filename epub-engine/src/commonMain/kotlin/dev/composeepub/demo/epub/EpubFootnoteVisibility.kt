package dev.composeepub.demo.epub

import dev.composeepub.demo.css.CssColorScheme
import dev.composeepub.demo.css.cssDocumentScheme

/** 仅保留不可变的文档信息。跨章注释可随目标文档复用，不持有请求的取消回调。 */
internal class ChapterDocumentIndex(
    val chapter: EpubChapter, checkCancellation: () -> Unit,
    links: List<EpubLink> = readEpubLinks(chapter, checkCancellation),
) {
    val linksByPath = buildMap {
        for (link in links) {
            checkCancellation()
            put(link.sourcePath, link)
        }
    }
    private var scheme: CssColorScheme? = null
    val hidden = hiddenEpubNoteDefinitions(chapter, linksByPath, checkCancellation) { node ->
        if (scheme == null && node.attributes["name"].equals("color-scheme", ignoreCase = true)) {
            node.attributes["content"]?.let { scheme = cssDocumentScheme(it, checkCancellation) }
        }
    }

    val estimatedBytes: Long get() = linksByPath.values.sumOf { it.estimatedBytes } +
        hidden.sumOf { 40L + it.size * 4L }

    fun defaultDark(prefersDark: Boolean): Boolean =
        scheme == CssColorScheme.Dark || scheme == CssColorScheme.Both && prefersDark
}

internal val EpubLink.estimatedBytes: Long get() = 96L + sourcePath.size * 4L +
    (label.length.toLong() + (href?.length ?: 0) + (inlineNote?.length ?: 0)) * 2L

/** 正文与比例索引共用定义块归属；原始 DOM 和链接目标保留给导航与脚注弹层。 */
private fun hiddenEpubNoteDefinitions(
    chapter: EpubChapter, links: Map<List<Int>, EpubLink>, checkCancellation: () -> Unit,
    onMeta: (EpubElement) -> Unit,
): Set<List<Int>> {
    val hidden = chapter.splitNoteParagraphs(checkCancellation)
    val targets = localNoteTargets(chapter, links.values, checkCancellation)
    // 遍历时只保留当前路径。确认要隐藏后才复制对应定义容器的路径。
    val path = mutableListOf<Int>()
    fun visit(node: EpubElement, containerDepth: Int?, inDocument: Boolean): Boolean {
        checkCancellation()
        if (inDocument && node.tag == "meta") onMeta(node)
        val includeMeta = inDocument && node.tag != "template" && node.tag != "svg" && node.tag != "math"
        val mark = node.noteMark()
        if (mark == NoteMark.Definition) {
            hidden += path.toList()
            return false
        }
        val container = node.tag in definitionContainers
        val depth = if (container) path.size else containerDepth
        var backlink = false
        var separator = -1
        node.children.forEachIndexed { index, child ->
            checkCancellation()
            if (child is EpubElement) {
                path += index
                if (visit(child, depth, includeMeta)) backlink = true
                if (child.tag == "hr") separator = index
                path.removeAt(path.lastIndex)
            }
        }
        if (separator >= 0 && node.endsWithNotes(separator, path, hidden, checkCancellation)) hidden += path + separator
        val target = targets.isNotEmpty() && (node.attributes["id"] in targets || node.attributes["xml:id"] in targets)
        if (target || backlink && container) {
            hidden += path.take(depth ?: path.size)
            return false
        }
        return backlink || mark == NoteMark.Backlink || node.tag == "a" && links[path]?.kind == EpubLinkKind.Backlink
    }
    visit(chapter.root, null, true)
    checkCancellation()
    return hidden
}

/** 只移除末尾连续注释前的分隔线，保留正文分隔线和孤立的 hr。 */
private fun EpubElement.endsWithNotes(
    separator: Int, path: List<Int>, hidden: Set<List<Int>>, checkCancellation: () -> Unit,
): Boolean {
    var found = false
    for (index in separator + 1 until children.size) {
        checkCancellation()
        val child = children[index]
        if (child is EpubText && child.text.isBlank()) continue
        if (path + index !in hidden) return false
        found = true
    }
    return found
}

private fun localNoteTargets(
    chapter: EpubChapter, links: Collection<EpubLink>, checkCancellation: () -> Unit,
): Set<String> {
    val targets = mutableSetOf<String>()
    for (link in links) {
        checkCancellation()
        if (link.kind != EpubLinkKind.Footnote && link.kind != EpubLinkKind.Endnote) continue
        val target = link.href?.let { resolveEpubDocumentReference(chapter.path, it) }
        if (target?.path == chapter.path) target.fragment?.let(targets::add)
    }
    return targets
}

private enum class NoteMark { Definition, Backlink, None }

private fun EpubElement.noteMark(): NoteMark {
    if (attributes.isEmpty()) return NoteMark.None
    val type = attributes["epub:type"]?.lowercase()
    val role = attributes["role"]?.lowercase()
    val classes = attributes["class"]?.lowercase()?.split(noteSpace).orEmpty()
    if (tag !in inlineReferenceTags && isNoteDefinition(type, role, classes)) return NoteMark.Definition
    return if (type?.contains("backlink") == true || role == "doc-backlink" ||
        classes.any { it == "duokan-footnote-back" || it == "footnote-backref" }
    ) NoteMark.Backlink else NoteMark.None
}

private fun EpubElement.isNoteDefinition(type: String?, role: String?, classes: List<String>): Boolean {
    if (type != null && (type in definitionTypes || type.contains("endnotes") || "footnotes" in type.split(noteSpace))) return true
    if (role in definitionRoles || classes.any { it in definitionClasses }) return true
    if (isNoteParagraph(classes) &&
        (attributes["id"] != null || children.any { it is EpubElement && it.tag == "a" && "id" in it.attributes })
    ) return true
    if (tag == "aside" && classes.any { it == "footnote" || it == "endnote" }) return true
    val id = attributes["id"] ?: return false
    if (tag != "aside" && (tag !in legacyContainers || classes.none { "footnote" in it || "endnote" in it })) return false
    return epubNoteLikeId.matches(id.trim().lowercase())
}

private val inlineReferenceTags = setOf("a", "img", "image", "span", "sup", "sub")
private val definitionTypes = setOf("footnote", "endnote", "rearnote")
private val definitionRoles = setOf("doc-footnote", "doc-endnote", "doc-endnotes")
private val legacyContainers = setOf("li", "dd", "div", "section")
internal val epubNoteLikeId = Regex("^(?:fn|redfn|n|note|footnote|endnote|rearnote)[\\s._:-]*\\d+(?:[\\s._:-]*\\d+)*$")
private val noteSpace = Regex("\\s+")
private val definitionContainers = setOf("article", "aside", "blockquote", "dd", "div", "dl", "dt", "figcaption", "figure",
    "li", "ol", "p", "section", "td", "th", "ul")
private val definitionClasses = setOf("duokan-footnote-content", "duokan-footnote-item", "reeden-footnote-content",
    "reeden-footnote-item", "qqreader-footnote", "zhangyue-footnote", "epub-footnote", "footnotes", "endnotes")
