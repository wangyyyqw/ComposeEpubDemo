package dev.composeepub.demo.ui

import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.epub.EpubFootnote
import dev.composeepub.demo.epub.EpubFootnoteDisplayContent
import dev.composeepub.demo.epub.EpubFootnoteParagraph
import dev.composeepub.demo.epub.EpubFootnoteRun
import dev.composeepub.demo.layout.transformText

/** 只有生成内容包含未转换的原注文才替换显示；先全段转换，再执行冻结空白规则。 */
internal fun readerGeneratedFootnoteDisplayText(
    popup: StyledElement?, noteText: String, checkCancellation: () -> Unit,
): String? = readerGeneratedFootnoteDisplay(popup, noteText, checkCancellation)?.text

/** 生成 after 与链接注释一样保留实际绘制样式；转换和空白合同仍按整段处理。 */
internal fun readerGeneratedFootnoteDisplay(
    popup: StyledElement?, noteText: String, checkCancellation: () -> Unit,
    dialog: Boolean = false,
): ReaderFootnoteDisplay? {
    checkCancellation()
    if (popup == null || noteText.isEmpty() || popup.style.display == CssDisplay.None ||
        popup.style.visibility != CssVisibility.Visible) return null
    val generated = buildString {
        for (child in popup.children) {
            checkCancellation()
            if (child is StyledText) append(child.text)
        }
    }
    if (!generated.contains(noteText)) return null
    val style = if (dialog) popup.style.dialogStyle() else popup.style
    val text = transformText(generated, style.textTransform, checkCancellation)
    val normalized = when (style.whiteSpace) {
        CssWhiteSpace.Pre, CssWhiteSpace.PreWrap -> text
        CssWhiteSpace.PreLine -> text.split('\n').joinToString("\n") {
            checkCancellation()
            it.replace(generatedHorizontalSpace, " ").trim(::isFootnoteTrim)
        }.trim(::isFootnoteTrim)
        else -> text.replace(footnoteWhitespace, " ").trim(::isFootnoteTrim)
    }
    checkCancellation()
    val content = EpubFootnoteDisplayContent(listOf(EpubFootnoteParagraph(style,
        listOf(EpubFootnoteRun(normalized, style)))))
    return ReaderFootnoteDisplay(normalized, content)
}

private val generatedHorizontalSpace = Regex("[\\t\\u000C ]+")

/** 冻结 9da4dc26870cc849df83b3e770aa829e7a96ba65 的 chapter_footnote_text.dart:27–249。
 * 逐原文 token 转换，不使用正文的整段转换。 */
internal fun readerFootnoteDisplayText(
    footnote: EpubFootnote,
    styledRoot: StyledElement,
    label: String,
    checkCancellation: () -> Unit = {},
): String? {
    return readerFootnoteDisplay(footnote, styledRoot, label, checkCancellation)?.text
}

internal fun readerFootnoteDisplay(
    footnote: EpubFootnote,
    styledRoot: StyledElement,
    label: String,
    checkCancellation: () -> Unit = {},
    dialog: Boolean = false,
): ReaderFootnoteDisplay? {
    val path = footnote.definitionPath ?: return null
    var root = styledRoot
    for (depth in path.indices) {
        checkCancellation()
        val target = path.take(depth + 1)
        root = root.children.filterIsInstance<StyledElement>().firstOrNull {
            checkCancellation()
            it.source == StyledElementSource.Document && it.sourcePath == target
        } ?: return null
    }
    // 逐字回链可能跨越多个样式片段，只跳过当前注释文件中同号的回链锚点。
    val file = footnote.sourceChapter?.path?.substringAfterLast('/')
    val returnId = if (file != null && label.startsWith('[') && label.endsWith(']'))
        "${file}_noteBack_${label.drop(1).dropLast(1)}" else null
    return readerStyledFootnoteDisplay(root, label, checkCancellation, dialog, returnId)
}

/** 链接定义与直接注释精简树共用同一逐 token 收集和标签剥离顺序。 */
internal fun readerStyledFootnoteDisplayText(
    root: StyledElement, label: String, checkCancellation: () -> Unit,
): String? = readerStyledFootnoteDisplay(root, label, checkCancellation)?.text

internal fun readerStyledFootnoteDisplay(
    root: StyledElement, label: String, checkCancellation: () -> Unit,
    dialog: Boolean = false, returnId: String? = null,
): ReaderFootnoteDisplay? {
    val collector = FootnoteTextCollector(root.style, checkCancellation, dialog, returnId)
    // 定义根仍参加弹窗收集；正文隐藏的 display/visibility 只过滤其后代。
    collector.visit(root, isRoot = true)
    return collector.display(label)
}

internal data class ReaderFootnoteDisplay(val text: String, val content: EpubFootnoteDisplayContent)

// 弹窗只采用作者字体、字号和文字颜色。独立解析接口继续提供完整样式。
private fun CssStyle.dialogStyle() = CssStyle(
    fontFamilies = fontFamilies, fontSize = fontSize, color = color, hasExplicitTextColor = hasExplicitTextColor,
)

private class FootnoteTextCollector(
    rootStyle: CssStyle, private val checkCancellation: () -> Unit, private val dialog: Boolean,
    private val returnId: String?,
) {
    private val lines = mutableListOf<FootnoteTextLine>()
    private var current = mutableListOf<FootnoteTextSegment>()
    private var paragraphStyle = if (dialog) rootStyle.dialogStyle() else rootStyle

    fun visit(element: StyledElement, isRoot: Boolean) {
        checkCancellation()
        val style = if (dialog) element.style.dialogStyle() else element.style
        val previousParagraphStyle = paragraphStyle
        if (!isRoot && element.tag in footnoteBlockTags) {
            lineBreak()
            paragraphStyle = style
        }
        for (child in element.children) {
            checkCancellation()
            when (child) {
                is StyledText -> append(child.text, style)
                is StyledElement -> {
                    if (child.source != StyledElementSource.Document || child.tag in footnoteSkippedTags ||
                        child.isFootnoteBacklink() ||
                        (returnId != null && child.tag == "a" && child.attributes["id"] == returnId && "href" in child.attributes) || child.style.display == CssDisplay.None ||
                        child.style.visibility != CssVisibility.Visible) continue
                    if (child.tag == "br") lineBreak() else visit(child, isRoot = false)
                }
            }
        }
        if (!isRoot && element.tag in footnoteBlockTags) {
            lineBreak()
            paragraphStyle = previousParagraphStyle
        }
    }

    private fun append(text: String, style: CssStyle) {
        var display = transformText(text, style.textTransform, checkCancellation).replace(footnoteWhitespace, " ")
        if ((current.isEmpty() && display.startsWith(' ')) || current.lastOrNull()?.text?.endsWith(' ') == true) {
            display = display.trimStart(::isFootnoteTrim)
        }
        if (display.isEmpty()) return
        val last = current.lastOrNull()
        if (last?.style === style) last.text += display else current += FootnoteTextSegment(display, style)
    }

    private fun lineBreak() {
        while (current.isNotEmpty()) {
            val last = current.last()
            last.text = last.text.trimEnd(::isFootnoteTrim)
            if (last.text.isNotEmpty()) break
            current.removeAt(current.lastIndex)
        }
        if (current.isNotEmpty()) lines += FootnoteTextLine(paragraphStyle, current)
        current = mutableListOf()
    }

    fun display(label: String): ReaderFootnoteDisplay? {
        lineBreak()
        lines.firstOrNull()?.let { first ->
            // 冻结 removePrefix 要求剩余前缀完整出现在首个样式 run，不跨样式拼接。
            val prefix = footnoteLabelPrefixes(label).firstOrNull { first.runs.first().text.startsWith(it) }
            if (prefix != null) {
                first.runs.first().text = first.runs.first().text.removePrefix(prefix)
                first.runs.trimFootnoteStart()
            } else {
                first.runs.trimFootnoteStart()
                first.runs.firstOrNull()?.let { it.text = it.text.trimStart(']', ')', '）', ':', '：', '、', '.') }
                first.runs.trimFootnoteStart()
            }
        }
        checkCancellation()
        val paragraphs = lines.filter { it.runs.isNotEmpty() }.map { line ->
            checkCancellation()
            EpubFootnoteParagraph(line.style, line.runs.map { segment ->
                EpubFootnoteRun(segment.text, segment.style)
            })
        }
        val content = EpubFootnoteDisplayContent(paragraphs)
        return content.text.takeIf(String::isNotEmpty)?.let { ReaderFootnoteDisplay(it, content) }
    }
}

private data class FootnoteTextLine(val style: CssStyle, val runs: MutableList<FootnoteTextSegment>)
private data class FootnoteTextSegment(var text: String, val style: CssStyle)

private fun MutableList<FootnoteTextSegment>.trimFootnoteStart() {
    while (isNotEmpty()) {
        first().text = first().text.trimStart(::isFootnoteTrim)
        if (first().text.isNotEmpty()) return
        removeAt(0)
    }
}

private fun footnoteLabelPrefixes(label: String): List<String> {
    val text = label.trim(::isFootnoteTrim)
    if (text.isEmpty()) return emptyList()
    val core = text.trimStart('(', '[', '（').trimEnd(')', ']', '）').trim(::isFootnoteTrim)
    return buildList {
        add(text)
        if (core.isNotEmpty()) addAll(listOf(core, "($core)", "（$core）", "$core)", "$core）"))
    }.distinct()
}

private fun StyledElement.isFootnoteBacklink(): Boolean =
    "backlink" in attributes["epub:type"].orEmpty().lowercase() ||
        attributes["role"].orEmpty().lowercase() == "doc-backlink" ||
        attributes["class"].orEmpty().lowercase().split(footnoteWhitespace).any {
            it == "duokan-footnote-back" || it == "footnote-backref"
        }

// Dart RegExp 的 \s 不含 U+0085；String.trim 另包含它，不能借用平台 Unicode 分类。
private val footnoteWhitespace = Regex("[\\u0009-\\u000D\\u0020\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+")
private fun isFootnoteTrim(char: Char): Boolean = when (char.code) {
    in 0x09..0x0D, in 0x2000..0x200A, 0x20, 0x85, 0xA0, 0x1680,
    0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF -> true
    else -> false
}

private val footnoteBlockTags = setOf(
    "address", "article", "aside", "blockquote", "dd", "div", "dl", "dt", "figcaption", "figure", "footer",
    "h1", "h2", "h3", "h4", "h5", "h6", "header", "li", "main", "ol", "p", "pre", "section", "table",
    "tbody", "td", "tfoot", "th", "thead", "tr", "ul",
)
private val footnoteSkippedTags = setOf(
    "audio", "iframe", "img", "image", "noscript", "object", "script", "source", "style", "svg", "video",
)
