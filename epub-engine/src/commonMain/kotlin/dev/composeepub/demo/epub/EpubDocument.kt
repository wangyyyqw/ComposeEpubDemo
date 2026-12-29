package dev.composeepub.demo.epub

import com.fleeksoft.ksoup.nodes.Attribute
import com.fleeksoft.ksoup.nodes.DataNode
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.nodes.Entities
import com.fleeksoft.ksoup.nodes.Node
import com.fleeksoft.ksoup.nodes.TextNode
import com.fleeksoft.ksoup.parser.Parser
import dev.composeepub.demo.css.matchesReadingMedia
import okio.FileSystem
import okio.IOException

private const val MAX_DOM_DEPTH = 256
private const val MAX_DOM_NODES = 100_000
private const val MAX_STYLE_BYTES = 2L * 1024 * 1024
private const val MAX_CHAPTER_STYLE_BYTES = 8L * 1024 * 1024
private const val MAX_CHAPTER_STYLESHEETS = 128
private val EPUB_ATTRIBUTE_NAMED_ENTITY = Regex("&([a-zA-Z][a-zA-Z0-9]+);")

/** 多看扩展声明的书籍布局；该元数据本身不启用固定页绘制。 */
enum class EpubLayoutType(val token: String) {
    Reflow("reflow"),
    FixedPage("fixed-page"),
    ComicsFrame("comics-frame"),
    TransverseComic("transverse-comic"),
    VerticalComic("vertical-comic"),
}

/** 可选 `META-INF/duokan-extension.xml` 的解析结果与可恢复告警。 */
data class EpubLayoutExtension(
    val layout: EpubLayoutType = EpubLayoutType.Reflow,
    val pageWidth: Double? = null,
    val pageHeight: Double? = null,
    val sourceFound: Boolean = false,
    val warnings: List<String> = emptyList(),
) {
    val aspectRatio: Double?
        get() = if (
            pageWidth != null && pageHeight != null &&
            pageWidth.isFinite() && pageHeight.isFinite() && pageWidth > 0 && pageHeight > 0
        ) pageWidth / pageHeight else null

    val isFixedLike: Boolean
        get() = layout != EpubLayoutType.Reflow

    companion object {
        val none = EpubLayoutExtension()
    }
}

/** OPF `itemref` 上保留的全部属性，同时提供 Duokan 页面标记的明确判定。 */
data class EpubSpineProperties(val tokens: List<String> = emptyList()) {
    private fun has(token: String): Boolean = token in tokens

    val fullScreen: Boolean
        get() = has("duokan-page-fullscreen") || interactiveFullScreen || spreadLeft || spreadRight

    internal val interactiveFullScreen: Boolean
        get() = has("duokan-page-fullscreen-interactive")

    val fitWindow: Boolean
        get() = has("duokan-page-fitwindow")

    val spreadLeft: Boolean
        get() = has("duokan-page-fullscreen-spread-left")

    val spreadRight: Boolean
        get() = has("duokan-page-fullscreen-spread-right")
}

data class EpubChapter(
    val spineIndex: Int,
    val path: String,
    val root: EpubElement,
    val styleSheets: List<EpubStyleSheet>,
    /** OPF 中从 package 经 spine 到 itemref 的 CFI 路径，缺失 spine 时为空。 */
    val packageCfiPath: String = "",
    /** 该章节对应 OPF `itemref` 的完整属性载荷。 */
    val spineProperties: EpubSpineProperties = EpubSpineProperties(),
    /** 该书可选的多看布局扩展配置。 */
    val layoutExtension: EpubLayoutExtension = EpubLayoutExtension.none,
    /** 读取边界已确认的普通注号类型；只保存原始来源路径，不保留归档或取消回调。 */
    internal val noteReferenceKinds: Map<List<Int>, EpubLinkKind> = emptyMap(),
    /** 真实归档的纯路径索引；手造章节为空，继续使用旧词法解析。 */
    internal val resourcePaths: EpubResourcePaths? = null,
    /** 连续同名模式的短章节可能是扫描书，保留其原有单图版式。 */
    internal val scanSequence: Boolean = false,
) {
    /** 原始 DOM 中的链接与直接注释入口，不改写正文或字符偏移。 */
    val links: List<EpubLink> by lazy { readEpubLinks(this) }

    /** 查找已解码的 [fragment]。路径下标计入文本节点，缺失片段或命中 html 时以空路径表示章首。 */
    fun resolveFragment(fragment: String?): List<Int> = root.findFragmentPath(fragment)
}

internal fun EpubElement.findFragmentPath(fragment: String?, checkCancellation: () -> Unit = {}): List<Int> {
    checkCancellation()
    if (fragment.isNullOrEmpty()) return emptyList()
    val path = mutableListOf<Int>()
    var namedAnchor: List<Int>? = null
    fun findId(element: EpubElement): Boolean {
        checkCancellation()
        val attributes = element.attributes
        if (attributes["id"] == fragment || attributes["xml:id"] == fragment) return true
        if (namedAnchor == null && element.tag == "a" && attributes["name"] == fragment) {
            namedAnchor = path.toList()
        }
        for ((index, node) in element.children.withIndex()) {
            checkCancellation()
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

internal fun readEpubChapter(
    zip: FileSystem,
    item: EpubSpineItem,
    text: String,
    resourcePaths: EpubResourcePaths,
    checkCancellation: () -> Unit,
    adjacent: (Int) -> String?,
): EpubChapter {
    val chapter = readEpubChapterContent(zip, item, text, resourcePaths, checkCancellation)
    val kinds = linkedEpubNoteKinds(chapter, adjacent, checkCancellation) { path ->
        val bytes = zip.readOptionalEpubEntry(path, MAX_EPUB_CHAPTER_BYTES)
        checkCancellation()
        bytes?.let {
            try {
                readEpubChapterContent(zip, item.copy(path = path), it.decodeEpubText(), resourcePaths, checkCancellation)
            } catch (_: IOException) {
                null
            }
        }
    }
    checkCancellation()
    return if (kinds.isEmpty()) chapter else chapter.copy(noteReferenceKinds = kinds)
}

internal fun readEpubChapterContent(
    zip: FileSystem, item: EpubSpineItem, text: String, resourcePaths: EpubResourcePaths, checkCancellation: () -> Unit,
): EpubChapter {
    val sourceMarkup = text.normalizeMarkupNewlines()
    val source = readChapterRoot(item, sourceMarkup, checkCancellation)
    val root = source.toEpubElement(item.path, depth = 1, checkCancellation = checkCancellation, sourceMarkup = sourceMarkup)
    // XML 快路径也保留完整章节结构；来源路径和 CFI 都从补齐后的真实 DOM 生成。
    val html = if (root.tag == "html") {
        if (root.children.any { it is EpubElement && it.tag == "head" }) root
        else root.copy(children = listOf(EpubElement("head", emptyMap(), emptyList())) + root.children)
    } else EpubElement(
        "html", emptyMap(), listOf(EpubElement("head", emptyMap(), emptyList()), EpubElement("body", emptyMap(), listOf(root))),
    )
    val sheets = readStyleSheets(zip, source, item.path, resourcePaths, checkCancellation)
    checkCancellation()
    return EpubChapter(item.index, item.path, html, sheets, item.packageCfiPath, item.properties, resourcePaths = resourcePaths)
}

private fun readChapterRoot(item: EpubSpineItem, source: String, checkCancellation: () -> Unit): Element {
    checkCancellation()
    if (item.mediaType != "text/html") {
        val document = Parser.xmlParser().setTrackPosition(true).parseEpubMarkup(source, item.path, checkCancellation)
        val root = document.children().singleOrNull()
        checkCancellation()
        if (root != null && root.isExplicitlyClosedTree(source, checkCancellation)) {
            val name = root.localName()
            if (name == "svg" || (name == "html" && root.childNamed("body") != null)) return root
        }
    }
    return checkNotNull(Parser.htmlParser().parseEpubMarkup(source, item.path, checkCancellation).childNamed("html")) {
        "无法解析 EPUB 章节「${item.path}」"
    }
}

// 先转换字面换行，保证 XML 实体引用产生的回车仍计入 UTF-16 偏移。
internal fun String.normalizeMarkupNewlines(): String = if ('\r' !in this) this else replace("\r\n", "\n").replace('\r', '\n')

internal fun Parser.parseEpubMarkup(text: String, path: String, checkCancellation: () -> Unit = {}): Document {
    checkCancellation()
    val builder = getTreeBuilder()
    var nodes = 0
    builder.nodeListener { _, depth ->
        checkCancellation()
        if (depth > MAX_DOM_DEPTH) throw IOException("EPUB 文档嵌套超过 $MAX_DOM_DEPTH 层：$path")
        if (++nodes > MAX_DOM_NODES) throw IOException("EPUB 文档节点数超过 $MAX_DOM_NODES：$path")
    }
    try {
        val document = parseInput(text, "")
        checkCancellation()
        return document
    } finally {
        builder.nodeListener(null)
        // 正常解析已清理；重复关闭不会重复归还缓冲，异常退出也必须释放 reader。
        builder.completeParse()
    }
}

fun Element.isExplicitlyClosedTree(source: String, checkCancellation: () -> Unit = {}): Boolean {
    for (node in nodeStream()) {
        checkCancellation()
        if (node !is Element) continue
        val start = node.sourceRange()
        val end = node.endSourceRange()
        val selfClosing = source.getOrNull(start.endPos() - 2) == '/'
        if (!selfClosing && !(end.isTracked() && !end.isImplicit() && end.startPos() >= start.endPos())) return false
    }
    checkCancellation()
    return true
}

internal fun Element.toEpubElement(
    path: String,
    depth: Int,
    checkCancellation: () -> Unit = {},
): EpubElement = toEpubElement(path, depth, sourceMarkup = null, checkCancellation)

private fun Element.toEpubElement(
    path: String,
    depth: Int,
    sourceMarkup: String?,
    checkCancellation: () -> Unit,
): EpubElement {
    checkCancellation()
    if (depth > MAX_DOM_DEPTH) throw IOException("EPUB 文档嵌套超过 $MAX_DOM_DEPTH 层：$path")
    val tag = when (tag().namespace()) {
        Parser.NamespaceSvg, Parser.NamespaceMathml -> tagName().substringAfterLast(':')
        else -> localName()
    }
    val rawAttributes = attributes().asList()
    checkCancellation()
    val attributes = when (rawAttributes.size) {
        0 -> emptyMap()
        1 -> rawAttributes.single().let { attribute ->
            checkCancellation()
            mapOf(attribute.key to attribute.withEpubEntityFallback(sourceMarkup))
        }
        else -> rawAttributes.associate { checkCancellation(); it.key to it.withEpubEntityFallback(sourceMarkup) }
    }
    val rawChildren = childNodes()
    checkCancellation()
    val children = when (rawChildren.size) {
        0 -> emptyList()
        1 -> rawChildren.single().toEpubChild(path, depth, sourceMarkup, checkCancellation)
            ?.let(::listOf) ?: emptyList()
        else -> rawChildren.mapNotNull { node -> node.toEpubChild(path, depth, sourceMarkup, checkCancellation) }
    }
    checkCancellation()
    return EpubElement(tag, attributes, children)
}

private fun Node.toEpubChild(
    path: String, depth: Int, sourceMarkup: String?, checkCancellation: () -> Unit,
): EpubNode? {
    checkCancellation()
    return when (this) {
        is Element -> toEpubElement(path, depth + 1, sourceMarkup, checkCancellation)
        // 保留文本节点边界、空白与 UTF-16 字符序列，供原文定位使用。
        is TextNode -> EpubText(getWholeText().withEpubEntityFallback(this, sourceMarkup))
        is DataNode -> EpubText(getWholeData())
        else -> null
    }
}

private fun Attribute.withEpubEntityFallback(sourceMarkup: String?): String {
    val parsedValue = value
    val range = sourceRange().valueRange()
    if (sourceMarkup == null || !range.isTracked()) return parsedValue
    val start = range.startPos()
    val end = range.endPos()
    if (start <= 0 || end >= sourceMarkup.length || start >= end) return parsedValue
    val quote = sourceMarkup[start - 1]
    if ((quote != '\'' && quote != '"') || sourceMarkup[end] != quote) return parsedValue
    // 只检查当前属性的原始值，普通 id 和 style 可直接使用解析结果。
    if ((start until end).none { sourceMarkup[it] == '&' }) return parsedValue
    val rawValue = sourceMarkup.substring(start, end)
    val rewritten = rawValue.replace(EPUB_ATTRIBUTE_NAMED_ENTITY) { match ->
        if (Entities.isNamedEntity(match.groupValues[1])) match.value else " "
    }
    // 沿用属性上下文的解码规则；只改原始未知引用，避免二次解码 &amp;fooBar;。
    if (rewritten == rawValue || Entities.unescape(rawValue, true) != parsedValue) return parsedValue
    return Entities.unescape(rewritten, true)
}

private fun String.withEpubEntityFallback(node: TextNode, sourceMarkup: String?): String {
    val range = node.sourceRange()
    if (sourceMarkup == null || !range.isTracked()) return this
    val start = range.startPos()
    val end = range.endPos()
    if (start < 0 || end > sourceMarkup.length || start >= end) return this
    // 普通长文本不需要复制来源子串或分配等长的实体重写缓冲。
    if ((start until end).none { sourceMarkup[it] == '&' }) return this
    return withEpubEntityFallback(sourceMarkup.substring(start, end))
}

/** 只转换与来源逐段对齐的实体；不预改标记源码或对已解码的转义字面再次解码。 */
internal fun String.withEpubEntityFallback(sourceText: String): String = EntityFallbackText(sourceText, this).rewrite() ?: this

private class EntityFallbackText(private val sourceText: String, private val parsedText: String) {
    private val result = StringBuilder(parsedText.length)
    private var sourceIndex = 0
    private var parsedIndex = 0

    fun rewrite(): String? {
        while (sourceIndex < sourceText.length) {
            val amp = sourceText.indexOf('&', sourceIndex).let { if (it < 0) sourceText.length else it }
            if (!appendLiteralUntil(amp)) return null
            if (amp == sourceText.length) break
            val nextAmp = sourceText.indexOf('&', amp + 1)
            val semicolon = sourceText.findEntityEnd(amp + 1, nextAmp)
            if (semicolon < 0) {
                if (!appendAuthoredTextUntil(if (nextAmp < 0) sourceText.length else nextAmp)) return null
            } else if (!appendReference(amp, semicolon)) return null
        }
        return result.toString().takeIf { parsedIndex == parsedText.length }
    }

    private fun String.findEntityEnd(start: Int, nextAmp: Int): Int {
        if (nextAmp < 0) return indexOf(';', start)
        for (index in start until nextAmp) if (this[index] == ';') return index
        return -1
    }

    private fun appendLiteralUntil(end: Int): Boolean {
        val literal = sourceText.substring(sourceIndex, end)
        if (!parsedText.startsWith(literal, parsedIndex)) return false
        result.append(literal)
        parsedIndex += literal.length
        sourceIndex = end
        return true
    }

    private fun appendAuthoredTextUntil(end: Int): Boolean {
        val literal = sourceText.substring(sourceIndex, end)
        // 缺分号的引用属于作者原文；只消费 ksoup 已解码的对应串，继续处理下一个实体。
        if (!appendParsedReference(literal, replacement = literal)) return false
        sourceIndex = end
        return true
    }

    private fun appendReference(start: Int, end: Int): Boolean {
        val reference = sourceText.substring(start, end + 1)
        val name = sourceText.substring(start + 1, end)
        if (name.startsWith('#')) {
            if (!appendParsedReference(reference, name.decodeEpubNumericEntity() ?: reference)) return false
        } else if (name.isFlutterNamedEntity() && !Entities.isNamedEntity(name)) {
            if (!parsedText.startsWith(reference, parsedIndex)) return false
            result.append(' ')
            parsedIndex += reference.length
        } else if (!appendParsedReference(reference)) return false
        sourceIndex = end + 1
        return true
    }

    private fun appendParsedReference(reference: String, replacement: String? = null): Boolean {
        val decoded = Entities.unescape(reference)
        val rendered = when {
            parsedText.startsWith(decoded, parsedIndex) -> decoded
            parsedText.startsWith(reference, parsedIndex) -> reference
            else -> return false
        }
        result.append(replacement ?: parsedText.substring(parsedIndex, parsedIndex + rendered.length))
        parsedIndex += rendered.length
        return true
    }
}

private fun String.decodeEpubNumericEntity(): String? {
    val hex = length > 2 && (this[1] == 'x' || this[1] == 'X')
    val number = substring(if (hex) 2 else 1).trim { it.isEpubNumericWhitespace() }
    val negative = number.startsWith('-')
    val digits = if (negative || number.startsWith('+')) number.substring(1) else number
    if (digits.isEmpty()) return null
    val radix = if (hex) 16 else 10
    var value = 0
    for (char in digits) {
        val digit = when (char) {
            in '0'..'9' -> char - '0'
            in 'a'..'f' -> char - 'a' + 10
            in 'A'..'F' -> char - 'A' + 10
            else -> return null
        }
        if (digit >= radix) return null
        // 只需判定 Unicode 上限；截断累加避免大数溢出，并接受任意长度的前导零。
        value = minOf(0x110000, value * radix + digit)
    }
    if (value > 0x10ffff || negative && value != 0) return null
    return if (value <= 0xffff) value.toChar().toString()
    else "${((value - 0x10000) / 0x400 + 0xd800).toChar()}${((value - 0x10000) % 0x400 + 0xdc00).toChar()}"
}

private fun Char.isEpubNumericWhitespace(): Boolean =
    this in '\u0009'..'\u000d' || this == ' ' || this == '\u0085' || this == '\u00a0' || this == '\u1680' ||
        this in '\u2000'..'\u200a' || this == '\u2028' || this == '\u2029' || this == '\u202f' ||
        this == '\u205f' || this == '\u3000' || this == '\ufeff'

private fun String.isFlutterNamedEntity(): Boolean =
    length > 1 && first().isAsciiLetter() && drop(1).all { it.isAsciiLetter() || it in '0'..'9' }

private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

private fun readStyleSheets(
    zip: FileSystem,
    root: Element,
    path: String,
    resourcePaths: EpubResourcePaths,
    checkCancellation: () -> Unit,
): List<EpubStyleSheet> = buildList {
    var remaining = MAX_CHAPTER_STYLE_BYTES
    for (node in root.nodeStream()) {
        checkCancellation()
        if (node !is Element) continue
        val element = node
        if (size == MAX_CHAPTER_STYLESHEETS || remaining == 0L) break
        val tag = element.localName()
        if (tag != "style" && tag != "link" || element.hasAttr("disabled")) continue
        val type = element.attr("type").trim()
        if (type.isNotEmpty() && !type.equals("text/css", ignoreCase = true)) continue
        val limit = minOf(remaining, MAX_STYLE_BYTES)
        val media = element.attr("media")
        if (!matchesReadingMedia(media, null, checkCancellation, retainDynamic = true)) continue
        val sheet = when (tag) {
            "style" -> {
                val css = element.inlineStyleText(checkCancellation)
                checkCancellation()
                val bytes = css.encodeToByteArray().size.toLong()
                checkCancellation()
                if (bytes > limit) continue
                remaining -= bytes
                EpubStyleSheet(path, css, media)
            }
            "link" -> {
                if (!element.hasToken("rel", "stylesheet") || element.hasToken("rel", "alternate")) continue
                val href = element.attr("href").takeIf(String::isNotBlank) ?: continue
                val target = resolveEpubPath(path, href) ?: continue
                checkCancellation()
                val actual = resourcePaths.resolve(path, href) ?: run {
                    (zip as? CheckedArchive)?.record("E_STYLE_MISSING", target, "样式表路径缺失或有歧义")
                    null
                } ?: continue
                checkCancellation()
                val bytes = zip.readOptionalEpubEntry(actual, limit) ?: continue
                checkCancellation()
                remaining -= bytes.size
                val css = bytes.decodeEpubText()
                checkCancellation()
                EpubStyleSheet(actual, css, media)
            }
            else -> continue
        }
        add(sheet)
    }
    checkCancellation()
}

private fun Element.inlineStyleText(checkCancellation: () -> Unit): String = buildString {
    checkCancellation()
    val children = this@inlineStyleText.childNodes()
    checkCancellation()
    for (node in children) {
        checkCancellation()
        when (node) {
            is DataNode -> append(node.getWholeData())
            is TextNode -> append(node.getWholeText())
        }
    }
    checkCancellation()
}
