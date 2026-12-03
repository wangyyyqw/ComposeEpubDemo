package dev.composeepub.demo.epub

import com.fleeksoft.ksoup.nodes.DataNode
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.nodes.TextNode
import com.fleeksoft.ksoup.parser.Parser
import okio.FileSystem
import okio.IOException

private const val MAX_DOM_DEPTH = 256
private const val MAX_DOM_NODES = 100_000
private const val MAX_STYLE_BYTES = 2L * 1024 * 1024
private const val MAX_CHAPTER_STYLE_BYTES = 8L * 1024 * 1024
private const val MAX_CHAPTER_STYLESHEETS = 128

data class EpubChapter(
    val spineIndex: Int,
    val path: String,
    val root: EpubElement,
    val styleSheets: List<EpubStyleSheet>,
    /** OPF 中从 package 经 spine 到 itemref 的 CFI 路径，缺失 spine 时为空。 */
    val packageCfiPath: String = "",
) {
    /** 原始 DOM 中的链接与直接注释入口，不改写正文或字符偏移。 */
    val links: List<EpubLink> by lazy { readEpubLinks(this) }

    /** 查找已解码的 [fragment]。路径下标计入文本节点，缺失片段或命中 html 时以空路径表示章首。 */
    fun resolveFragment(fragment: String?): List<Int> = root.findFragmentPath(fragment)
}

internal fun EpubElement.findFragmentPath(fragment: String?): List<Int> {
    if (fragment.isNullOrEmpty()) return emptyList()
    val path = mutableListOf<Int>()
    var namedAnchor: List<Int>? = null
    fun findId(element: EpubElement): Boolean {
        val attributes = element.attributes
        if (attributes["id"] == fragment || attributes["xml:id"] == fragment) return true
        if (namedAnchor == null && element.tag == "a" && attributes["name"] == fragment) {
            namedAnchor = path.toList()
        }
        for ((index, node) in element.children.withIndex()) {
            if (node !is EpubElement) continue
            path.add(index)
            if (findId(node)) return true
            path.removeAt(path.lastIndex)
        }
        return false
    }
    return if (findId(this)) path.toList() else namedAnchor.orEmpty()
}

/** DOM 保留元素和字符数据，省略注释、处理指令及文档类型。 */
sealed interface EpubNode

data class EpubText(val text: String) : EpubNode

data class EpubElement(
    val tag: String,
    val attributes: Map<String, String>,
    val children: List<EpubNode>,
) : EpubNode

/** [path] 是表内相对引用的基准，内联样式使用章节路径。 */
data class EpubStyleSheet(val path: String, val text: String, val media: String = "")

internal fun readEpubChapter(zip: FileSystem, item: EpubSpineItem, text: String): EpubChapter {
    val source = readChapterRoot(item, text)
    val root = source.toEpubElement(item.path, depth = 1)
    val html = if (root.tag == "html") root else EpubElement(
        "html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(root))),
    )
    return EpubChapter(item.index, item.path, html, readStyleSheets(zip, source, item.path), item.packageCfiPath)
}

private fun readChapterRoot(item: EpubSpineItem, text: String): Element {
    val source = text.normalizeMarkupNewlines()
    if (item.mediaType != "text/html") {
        val document = Parser.xmlParser().setTrackPosition(true).parseEpubMarkup(source, item.path)
        val root = document.children().singleOrNull()
        if (root != null && root.isExplicitlyClosedTree(source)) {
            val name = root.localName()
            if (name == "svg" || (name == "html" && root.childNamed("body") != null)) return root
        }
    }
    return checkNotNull(Parser.htmlParser().parseEpubMarkup(source, item.path).childNamed("html")) {
        "无法解析 EPUB 章节「${item.path}」"
    }
}

// 先转换字面换行，保证 XML 实体引用产生的回车仍计入 UTF-16 偏移。
internal fun String.normalizeMarkupNewlines(): String = replace("\r\n", "\n").replace('\r', '\n')

internal fun Parser.parseEpubMarkup(text: String, path: String): Document {
    val builder = getTreeBuilder()
    var nodes = 0
    builder.nodeListener { _, depth ->
        if (depth > MAX_DOM_DEPTH) throw IOException("EPUB 文档嵌套超过 $MAX_DOM_DEPTH 层：$path")
        if (++nodes > MAX_DOM_NODES) throw IOException("EPUB 文档节点数超过 $MAX_DOM_NODES：$path")
    }
    try {
        return parseInput(text, "")
    } catch (error: IOException) {
        builder.completeParse()
        throw error
    } finally {
        builder.nodeListener(null)
    }
}

internal fun Element.isExplicitlyClosedTree(source: String): Boolean =
    nodeStream().filterIsInstance<Element>().all { element ->
        val start = element.sourceRange()
        val end = element.endSourceRange()
        val selfClosing = source.getOrNull(start.endPos() - 2) == '/'
        selfClosing || (end.isTracked() && !end.isImplicit() && end.startPos() >= start.endPos())
    }

internal fun Element.toEpubElement(path: String, depth: Int): EpubElement {
    if (depth > MAX_DOM_DEPTH) throw IOException("EPUB 文档嵌套超过 $MAX_DOM_DEPTH 层：$path")
    val tag = when (tag().namespace()) {
        Parser.NamespaceSvg, Parser.NamespaceMathml -> tagName().substringAfterLast(':')
        else -> localName()
    }
    val attributes = attributes().asList().associate { it.key to it.value }
    val children = childNodes().mapNotNull { node ->
        when (node) {
            is Element -> node.toEpubElement(path, depth + 1)
            // 保留文本节点边界、空白与 UTF-16 字符序列，供原文定位使用。
            is TextNode -> EpubText(node.getWholeText())
            is DataNode -> EpubText(node.getWholeData())
            else -> null
        }
    }
    return EpubElement(tag, attributes, children)
}

private fun readStyleSheets(zip: FileSystem, root: Element, path: String): List<EpubStyleSheet> = buildList {
    var remaining = MAX_CHAPTER_STYLE_BYTES
    for (element in root.nodeStream().filterIsInstance<Element>()) {
        if (size == MAX_CHAPTER_STYLESHEETS || remaining == 0L) break
        val type = element.attr("type").trim()
        if (type.isNotEmpty() && !type.equals("text/css", ignoreCase = true)) continue
        val limit = minOf(remaining, MAX_STYLE_BYTES)
        val media = element.attr("media")
        val sheet = when (element.localName()) {
            "style" -> {
                if (!matchesReadingMedia(element.attr("media"))) continue
                val css = element.inlineStyleText()
                val bytes = css.encodeToByteArray().size.toLong()
                if (bytes > limit) continue
                remaining -= bytes
                EpubStyleSheet(path, css, media)
            }
            "link" -> {
                if (!element.hasToken("rel", "stylesheet") || element.hasToken("rel", "alternate")) continue
                if (!matchesReadingMedia(element.attr("media"))) continue
                val href = element.attr("href").takeIf(String::isNotBlank) ?: continue
                val target = resolveEpubPath(path, href) ?: continue
                val bytes = zip.readOptionalEpubEntry(target, limit) ?: continue
                remaining -= bytes.size
                EpubStyleSheet(target, bytes.decodeEpubText(), media)
            }
            else -> continue
        }
        add(sheet)
    }
}

private fun matchesReadingMedia(value: String): Boolean {
    if (value.isBlank()) return true
    return value.split(',').any { query ->
        when (query.trim().lowercase().split(Regex("\\s+")).filter(String::isNotEmpty).joinToString(" ")) {
            "", "all", "screen", "only all", "only screen", "not print", "not speech" -> true
            else -> false
        }
    }
}

private fun Element.inlineStyleText(): String = buildString {
    for (node in this@inlineStyleText.childNodes()) {
        when (node) {
            is DataNode -> append(node.getWholeData())
            is TextNode -> append(node.getWholeText())
        }
    }
}
