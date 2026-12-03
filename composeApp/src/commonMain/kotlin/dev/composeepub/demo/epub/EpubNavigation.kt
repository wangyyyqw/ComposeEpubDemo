package dev.composeepub.demo.epub

import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.parser.Parser
import okio.FileSystem

internal fun readChapterTitles(
    zip: FileSystem,
    navigation: String?,
    ncxPaths: List<String>,
): Map<String, String> = buildMap {
    for (path in ncxPaths.asReversed()) putAll(readNcxTitles(zip, path))
    if (navigation != null) putAll(readNavigationTitles(zip, navigation))
}

private fun readNavigationTitles(zip: FileSystem, path: String): Map<String, String> {
    val document = zip.readOptionalEpubMarkup(path, Parser.htmlParser()) ?: return emptyMap()
    val navs = document.nodeStream().filterIsInstance<Element>().filter { it.localName() == "nav" }.toList()
    val toc = navs.firstOrNull { it.hasToken("epub:type", "toc") || it.hasToken("role", "doc-toc") }
        ?: navs.firstOrNull { !it.hasAttr("epub:type") && !it.hasAttr("role") }
        ?: return emptyMap()
    return buildMap {
        for (link in toc.nodeStream().filterIsInstance<Element>()) {
            if (link.localName() != "a") continue
            val title = link.text().ifBlank { link.attr("title") }
            addTitle(path, link.attr("href"), title)
        }
    }
}

private fun readNcxTitles(zip: FileSystem, path: String): Map<String, String> {
    val navMap = zip.readEpubXml(path)?.childNamed("ncx")?.childNamed("navmap") ?: return emptyMap()
    return buildMap {
        for (point in navMap.nodeStream().filterIsInstance<Element>()) {
            if (point.localName() != "navpoint") continue
            val href = point.childNamed("content")?.attr("src") ?: continue
            val title = point.childNamed("navlabel")?.childNamed("text")?.text() ?: continue
            addTitle(path, href, title)
        }
    }
}

private fun MutableMap<String, String>.addTitle(base: String, href: String, title: String) {
    if (href.isBlank() || title.isBlank()) return
    val path = resolveEpubPath(base, href) ?: return
    if (path !in this) put(path, title.trim())
}
