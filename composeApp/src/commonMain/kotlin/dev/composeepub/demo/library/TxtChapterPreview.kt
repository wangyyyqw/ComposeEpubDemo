package dev.composeepub.demo.library

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubText

private val hiddenEpubPreviewTags = setOf("head", "nav", "script", "style", "template", "title")
private val blockEpubPreviewTags = setOf(
    "address", "article", "aside", "blockquote", "br", "dd", "div", "dl", "dt", "figcaption", "figure",
    "footer", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hr", "li", "main", "ol", "p", "pre",
    "section", "table", "td", "th", "tr", "ul",
)

/** textIndex 对应输入正文，lineIndex 是该正文内从零开始的行号。 */
internal data class TxtRuleHeading(
    val textIndex: Int,
    val lineIndex: Int,
    val title: String,
    val isVolume: Boolean,
)

/** 只包含真实命中的行，不添加前言、长度分节或其他合成标题。 */
internal data class TxtRulePreview(val headings: List<TxtRuleHeading>) {
    val titles: List<String> get() = headings.map(TxtRuleHeading::title)
    val chapterCount: Int get() = headings.count { !it.isVolume }
    val volumeCount: Int get() = headings.count(TxtRuleHeading::isVolume)
    val noMatches: Boolean get() = headings.isEmpty()
}

/**
 * 输入必须是当前 EPUB 已明确提取的 XHTML 正文纯文本，可逐篇或逐行传入。
 * 匹配完整原始行，展示标题只去除首尾空白，保留内部空格和 Unicode 原文。
 * 此函数不读取 EPUB、不访问文件、不修改书籍，也不调用默认导入拆章。
 */
internal fun previewTxtChapters(bodyTexts: List<String>, rule: TxtChapterRule): TxtRulePreview {
    return previewTxtChapters(bodyTexts, rule.compile())
}

internal fun previewTxtChapters(bodyTexts: List<String>, compiled: CompiledTxtChapterRule): TxtRulePreview {
    val headings = buildList {
        bodyTexts.forEachIndexed { textIndex, text ->
            text.lineSequence().forEachIndexed { lineIndex, line ->
                if (line.isNotBlank()) {
                    val isVolume = compiled.volume?.matches(line) == true
                    if (isVolume || compiled.chapter.matches(line)) {
                        add(TxtRuleHeading(textIndex, lineIndex, line.trim(), isVolume))
                    }
                }
            }
        }
    }
    return TxtRulePreview(headings)
}

/** 从已打开的 EPUB 章节提取可预览的 XHTML 正文行；不改写 DOM 或书籍。 */
internal fun extractEpubPreviewText(chapter: EpubChapter, checkCancellation: () -> Unit = {}): String {
    val output = StringBuilder()
    fun visit(node: EpubNode) {
        checkCancellation()
        when (node) {
            is EpubText -> output.append(node.text)
            is EpubElement -> {
                if (node.isHiddenFromPreview()) return
                val block = node.tag.lowercase() in blockEpubPreviewTags
                if (block && output.isNotEmpty() && output.last() != '\n') output.append('\n')
                node.children.forEach(::visit)
                if (block && output.isNotEmpty() && output.last() != '\n') output.append('\n')
            }
        }
    }
    val body = chapter.root.findBody(checkCancellation)
    if (body == null || body.isHiddenFromPreview()) return ""
    body.children.forEach(::visit)
    return output.toString()
}

private fun EpubElement.findBody(checkCancellation: () -> Unit): EpubElement? {
    checkCancellation()
    if (tag.equals("body", ignoreCase = true)) return this
    for (child in children) {
        checkCancellation()
        if (child is EpubElement) child.findBody(checkCancellation)?.let { return it }
    }
    return null
}

private fun EpubElement.isHiddenFromPreview(): Boolean {
    if (tag.lowercase() in hiddenEpubPreviewTags) return true
    if (attributes.keys.any { it.equals("hidden", ignoreCase = true) }) return true
    if (attribute("aria-hidden")?.equals("true", ignoreCase = true) == true) return true
    if (attribute("type")?.equals("hidden", ignoreCase = true) == true) return true
    val roles = attribute("role").orEmpty().split(Regex("\\s+"))
    if (roles.any { it.equals("doc-toc", ignoreCase = true) || it.equals("doc-pagelist", ignoreCase = true) }) return true
    return attribute("style").orEmpty().split(';').any { declaration ->
        val separator = declaration.indexOf(':')
        if (separator < 0) false else {
            val property = declaration.substring(0, separator).trim()
            val value = declaration.substring(separator + 1).substringBefore('!').trim()
            (property.equals("display", ignoreCase = true) && value.equals("none", ignoreCase = true)) ||
                (property.equals("visibility", ignoreCase = true) &&
                    (value.equals("hidden", ignoreCase = true) || value.equals("collapse", ignoreCase = true)))
        }
    }
}

private fun EpubElement.attribute(name: String): String? =
    attributes.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
