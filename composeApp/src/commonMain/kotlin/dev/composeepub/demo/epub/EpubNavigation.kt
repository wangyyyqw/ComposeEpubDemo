package dev.composeepub.demo.epub

import com.fleeksoft.ksoup.nodes.Element
import okio.FileSystem

enum class EpubTocSource { Nav, Ncx, Spine }

/** 目录项按源文档顺序排列。无跳转目标的分组标题的 [target] 为空。 */
data class EpubTocEntry(
    val title: String,
    val target: EpubDocumentTarget?,
    val children: List<EpubTocEntry> = emptyList(),
    val playOrder: Int? = null,
)

internal class EpubNavigation(
    val entries: List<EpubTocEntry>,
    val source: EpubTocSource,
    val chapterTitles: Map<String, String>,
)

private class TocItem(
    val title: String?,
    val reference: EpubDocumentReference?,
    val children: List<TocItem>,
    val playOrder: Int? = null,
)

internal fun readEpubNavigation(
    zip: FileSystem,
    navigation: String?,
    ncxPaths: List<String>,
    spine: List<EpubSpineItem>,
    targets: EpubDocumentTargets,
): EpubNavigation {
    val candidates = sequence {
        if (navigation != null) yield(EpubTocSource.Nav to readNav(zip, navigation))
        for (path in ncxPaths) yield(EpubTocSource.Ncx to readNcx(zip, path))
    }
    val titles = mutableMapOf<String, String>()
    var entries = emptyList<EpubTocEntry>()
    var source = EpubTocSource.Spine
    for ((candidate, items) in candidates) {
        val resolved = mapTocTargets(items, targets, titles)
        if (entries.isEmpty() && resolved.any { it != null }) {
            entries = buildToc(items, resolved)
            source = candidate
        }
    }
    return EpubNavigation(entries.ifEmpty { spineToc(spine) }, source, titles)
}

private fun readNav(zip: FileSystem, path: String): List<TocItem> {
    val document = zip.readEpubXml(path, requireClosedTree = true) ?: return emptyList()
    val navs = document.nodeStream().filterIsInstance<Element>().filter { it.localName() == "nav" }.toList()
    val toc = navs.firstOrNull { nav ->
        nav.attr("id") == "toc" || nav.hasToken("role", "doc-toc") ||
            nav.attributes().asList().any { it.key.substringAfterLast(':') == "type" && nav.hasToken(it.key, "toc") }
    } ?: navs.firstOrNull { nav ->
        !nav.hasAttr("role") && nav.attributes().asList().none { it.key.substringAfterLast(':') == "type" }
    } ?: return emptyList()
    val list = toc.nodeStream().filterIsInstance<Element>().firstOrNull { it.isNavList() } ?: return emptyList()
    return readNavItems(list, path)
}

private fun readNavItems(list: Element, path: String): List<TocItem> = buildList {
    for (item in list.children()) {
        if (item.localName() != "li") continue
        val label = item.children().firstOrNull { it.localName() == "a" || it.localName() == "span" }
        val title = label?.wholeText()?.trim()?.ifEmpty { label.attr("title").trim() }?.takeIf(String::isNotEmpty)
        val reference = label?.takeIf { it.localName() == "a" }
            ?.let { resolveEpubDocumentReference(path, it.attr("href")) }
        val children = item.children().filter { it.isNavList() }.flatMap { readNavItems(it, path) }
        add(TocItem(title, reference, children))
    }
}

private fun Element.isNavList(): Boolean = localName() == "ol" || localName() == "ul"

private fun readNcx(zip: FileSystem, path: String): List<TocItem> {
    val document = zip.readEpubXml(path, requireClosedTree = true) ?: return emptyList()
    val navMap = document.childNamed("ncx")?.childNamed("navmap") ?: return emptyList()
    var order = 0
    fun readPoints(parent: Element): List<TocItem> = buildList {
        for (point in parent.children()) {
            if (point.localName() != "navpoint") continue
            order++
            val playOrder = point.attr("playOrder").trim().toIntOrNull() ?: order
            val title = point.childNamed("navlabel")?.childNamed("text")?.wholeText()?.trim()?.takeIf(String::isNotEmpty)
                ?: point.attr("id").trim().takeIf(String::isNotEmpty)
            val reference = point.childNamed("content")?.let { resolveEpubDocumentReference(path, it.attr("src")) }
            add(TocItem(title, reference, readPoints(point), playOrder))
        }
    }
    return readPoints(navMap)
}

private fun mapTocTargets(
    items: List<TocItem>,
    targets: EpubDocumentTargets,
    titles: MutableMap<String, String>,
): List<EpubDocumentTarget?> = buildList {
    fun visit(nodes: List<TocItem>) {
        for (item in nodes) {
            val target = item.reference?.let(targets::resolve)
            add(target)
            val title = item.title
            if (target != null && title != null && target.path !in titles) titles[target.path] = title
            visit(item.children)
        }
    }
    visit(items)
}

private fun buildToc(items: List<TocItem>, resolved: List<EpubDocumentTarget?>): List<EpubTocEntry> {
    val validPositions = resolved.indices.filter { resolved[it] != null }
    val childrenByTarget = mutableMapOf<EpubDocumentTarget, MutableList<EpubTocEntry>>()
    var position = 0
    fun append(nodes: List<TocItem>, entries: MutableList<EpubTocEntry>) {
        for (item in nodes) {
            val index = position++
            val target = resolved[index] ?: item.reference?.let { reference ->
                val nearest = nearestTocPosition(index, validPositions)
                checkNotNull(resolved[nearest]).copy(fragment = reference.fragment)
            }
            val existing = target?.let(childrenByTarget::get)
            if (existing != null) {
                append(item.children, existing)
                continue
            }
            val children = mutableListOf<EpubTocEntry>()
            if (target != null) childrenByTarget[target] = children
            append(item.children, children)
            if (target != null || children.isNotEmpty()) {
                entries.add(EpubTocEntry(item.title ?: "未命名章节", target, children, item.playOrder))
            }
        }
    }
    return buildList { append(items, this) }
}

private fun nearestTocPosition(index: Int, validPositions: List<Int>): Int {
    // 沿目录的深度优先顺序找最近项，同距离取前项。
    val insertion = -validPositions.binarySearch(index) - 1
    val previous = validPositions.getOrNull(insertion - 1)
    val next = validPositions.getOrNull(insertion)
    return when {
        previous == null -> checkNotNull(next)
        next == null || index - previous <= next - index -> previous
        else -> next
    }
}

private fun spineToc(spine: List<EpubSpineItem>): List<EpubTocEntry> {
    val indexed = spine.withIndex().toList()
    return indexed.filter { it.value.linear }.ifEmpty { indexed }.map { (index, item) ->
        val title = item.path.substringAfterLast('/').ifEmpty { "第 ${index + 1} 节" }
        EpubTocEntry(title, EpubDocumentTarget(index, item.path))
    }
}
