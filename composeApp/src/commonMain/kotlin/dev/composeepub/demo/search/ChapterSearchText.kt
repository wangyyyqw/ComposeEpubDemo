package dev.composeepub.demo.search

import com.fleeksoft.ksoup.parser.Parser
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubEntityFallback
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.DocumentRange

/** 轻扫文本与真实 DOM 来源分别保存；块换行没有伪造的字符端点，CSS 隐藏内容仍参与扫描。 */
internal class ChapterSearchText(chapter: EpubChapter, markup: String) {
    private val projection = SearchProjection(chapter, markup)
    val text: String = projection.text

    fun verifiedSources(hit: ReaderSearchHit): List<DocumentRange>? {
        val end = hit.charOffset.toLong() + hit.query.length
        if (hit.query.isEmpty() || hit.charOffset < 0 || end > text.length ||
            !text.isCodePointBoundary(hit.charOffset) || !text.isCodePointBoundary(end.toInt()) ||
            text.substring(hit.charOffset, end.toInt()) != hit.query) return null
        return projection.sources(hit.charOffset, end.toInt())?.takeIf { it == hit.sources }
    }

    fun find(query: String, chapterIndex: Int, title: String, checkActive: () -> Unit = {}): List<ReaderSearchHit> {
        if (query.isEmpty()) return emptyList()
        return buildList {
            var from = 0
            while (from <= text.length - query.length) {
                checkActive()
                val at = text.indexOf(query, from)
                if (at < 0) break
                val end = at + query.length
                if (text.isCodePointBoundary(at) && text.isCodePointBoundary(end)) {
                    val contextStart = text.safeStart((at - 12).coerceAtLeast(0))
                    val contextEnd = text.safeEnd((end + 12).coerceAtMost(text.length))
                    add(ReaderSearchHit(chapterIndex, title, at, query, text.substring(contextStart, contextEnd),
                        at - contextStart, projection.sources(at, end)))
                }
                from = end
            }
        }
    }
}

private data class ScanRun(val start: Int, val end: Int, val from: Int?, val until: Int?, val unknown: Boolean = false) {
    fun clip(first: Int, last: Int, base: Int, collapsed: Boolean = false): ScanRun {
        val direct = until != null && from != null && until - from == end - start
        return ScanRun(base, base + if (collapsed) 1 else last - first,
            from?.let { if (direct) it + first - start else it },
            until?.let { if (direct) it - (end - last) else it }, unknown)
    }
}
private data class DomText(val start: Int, val end: Int, val path: List<Int>)
private data class FoldedProjection(val text: String, val runs: List<ScanRun>)

/** 按冻结轻扫规则处理原始标记；只有解码后逐字相同的 DOM 串才允许建立来源映射。 */
private class SearchProjection(chapter: EpubChapter, markup: String) {
    private val raw = StringBuilder()
    private val decoded = StringBuilder()
    private val rawRuns = mutableListOf<ScanRun>()
    private val dom = mutableListOf<DomText>()
    private val runs: List<ScanRun>
    private val mapped: Boolean
    private var insideRoot = true
    val text: String

    init {
        val clean = markup.replace(comments, "").replace(dropBlocks, "")
        // XML 声明与显式 html 根外的文本参与轻扫，但不属于 EpubChapter.root 的原文节点。
        insideRoot = tags.findAll(clean).none { it.groupValues[1].equals("html", true) && !it.value.startsWith("</") }
        var previous = 0
        for (tag in tags.findAll(clean)) {
            appendRaw(clean.substring(previous, tag.range.first))
            val name = tag.groupValues[1].lowercase()
            if (name == "html") insideRoot = !tag.value.startsWith("</")
            if (name in blockTags) append("\n", null, null)
            previous = tag.range.last + 1
        }
        appendRaw(clean.substring(previous))
        val folded = foldSearchText(raw, rawRuns)
        text = folded.text
        runs = folded.runs
        mapped = collectOriginal(chapter.root) == decoded.toString()
    }

    private fun collectOriginal(root: EpubElement): String {
        val original = StringBuilder()
        fun collect(node: EpubElement, path: List<Int>) {
            if (node.tag in ignoredTags) return
            node.children.forEachIndexed { index, child -> when (child) {
                is EpubText -> {
                    val start = original.length
                    original.append(child.text)
                    if (original.length > start) dom += DomText(start, original.length, path + index)
                }
                is EpubElement -> collect(child, path + index)
            } }
        }
        collect(root, emptyList())
        return original.toString()
    }

    private fun appendRaw(value: String) {
        var previous = 0
        for (token in scanTokens.findAll(value)) {
            appendDecoded(value.substring(previous, token.range.first), null)
            if (token.value[0] == '\r') {
                // 轻扫保留原始 CR；正式 DOM 只规范标记中的字面换行，不规范实体解出的 CR。
                val start = decoded.length
                if (insideRoot) decoded.append('\n')
                append(token.value, start.takeIf { insideRoot }, decoded.length.takeIf { insideRoot }, !insideRoot)
            } else appendDecoded(token.value, decodeSearchEntity(token.groupValues[1]))
            previous = token.range.last + 1
        }
        appendDecoded(value.substring(previous), null)
    }

    private fun appendDecoded(rawText: String, searchEntity: String?) {
        if (rawText.isEmpty()) return
        val actual = Parser.unescapeEntities(rawText, false).withEpubEntityFallback(rawText)
        val value = searchEntity ?: rawText
        if (!insideRoot) { append(value, null, null, unknown = true); return }
        val start = decoded.length
        decoded.append(actual)
        val equivalent = value == actual || value == " " && actual == "\u00a0"
        append(value, start.takeIf { equivalent }, decoded.length.takeIf { equivalent }, !equivalent)
    }

    private fun append(value: String, from: Int?, until: Int?, unknown: Boolean = false) {
        val start = raw.length
        raw.append(value)
        if (raw.length > start) rawRuns += ScanRun(start, raw.length, from, until, unknown)
    }

    fun sources(start: Int, end: Int): List<DocumentRange>? {
        if (!mapped) return null
        val sources = mutableListOf<DocumentRange>()
        var left = 0
        var right = runs.size
        while (left < right) {
            val middle = (left + right) ushr 1
            if (runs[middle].end <= start) left = middle + 1 else right = middle
        }
        while (left < runs.size && runs[left].start < end) {
            val run = runs[left++]
            if (run.unknown) return null
            val from = run.from ?: continue
            val until = checkNotNull(run.until)
            val direct = until - from == run.end - run.start
            val first = if (direct) from + maxOf(start, run.start) - run.start else from
            val last = if (direct) until - (run.end - minOf(end, run.end)) else until
            sources += domSources(first, last)
        }
        return sources.takeIf { it.isNotEmpty() }
    }

    private fun domSources(first: Int, last: Int): List<DocumentRange> = buildList {
        var left = 0
        var right = dom.size
        while (left < right) {
            val middle = (left + right) ushr 1
            if (dom[middle].end <= first) left = middle + 1 else right = middle
        }
        while (left < dom.size && dom[left].start < last) {
            val node = dom[left++]
            add(DocumentRange(DocumentPoint(node.path, maxOf(first, node.start) - node.start),
                DocumentPoint(node.path, minOf(last, node.end) - node.start)))
        }
    }
}

/** 折叠扫描空白时同步裁剪来源；多个原始空白仍可共同指向同一个扫描字符。 */
private fun foldSearchText(raw: CharSequence, rawRuns: List<ScanRun>): FoldedProjection {
    val text = StringBuilder()
    val runs = mutableListOf<ScanRun>()
    var runCursor = 0
    fun copy(start: Int, end: Int, replacement: String? = null) {
        if (start == end) return
        val base = text.length
        text.append(replacement ?: raw.substring(start, end))
        while (runCursor < rawRuns.size && rawRuns[runCursor].end <= start) runCursor++
        var index = runCursor
        while (index < rawRuns.size && rawRuns[index].start < end) {
            val run = rawRuns[index++]
            val first = maxOf(start, run.start)
            runs += run.clip(first, minOf(end, run.end), base + if (replacement == null) first - start else 0, replacement != null)
        }
    }
    var cursor = 0
    for (match in whitespace.findAll(raw)) {
        copy(cursor, match.range.first)
        copy(match.range.first, match.range.last + 1, if (match.value[0] == '\n') "\n" else " ")
        cursor = match.range.last + 1
    }
    copy(cursor, raw.length)
    return trimSearchText(text, runs)
}

private fun trimSearchText(value: CharSequence, runs: List<ScanRun>): FoldedProjection {
    val first = value.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) value.length else it }
    val last = value.indexOfLast { !it.isWhitespace() } + 1
    val trimmed = if (first >= last) "" else value.substring(first, last)
    return FoldedProjection(trimmed, runs.mapNotNull { run ->
        val start = maxOf(first, run.start)
        val end = minOf(last, run.end)
        if (start >= end) null else run.clip(start, end, start - first)
    })
}

private val ignoredTags = setOf("head", "script", "style")
private val blockTags = setOf("p", "div", "br", "h1", "h2", "h3", "h4", "h5", "h6", "li", "ul", "ol", "tr",
    "td", "th", "table", "section", "article", "blockquote", "pre", "figure", "figcaption", "hr")
private val comments = Regex("<!--[\\s\\S]*?-->")
private val dropBlocks = Regex("<(script|style|head)\\b[^>]*>[\\s\\S]*?</\\1\\s*>", RegexOption.IGNORE_CASE)
private val tags = Regex("</?([^\\s/>]*)(?:[\\s/][^>]*)?>")
private val scanTokens = Regex("&(#x?[0-9a-fA-F]+|[a-zA-Z]+);|\\r\\n?")
private val whitespace = Regex("[ \\t\\u000c\\u00a0]+|\\n{2,}")
private val namedEntities = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
    "nbsp" to " ", "mdash" to "—", "ndash" to "–", "hellip" to "…", "ldquo" to "“", "rdquo" to "”",
    "lsquo" to "‘", "rsquo" to "’")

private fun decodeSearchEntity(body: String): String = namedEntities[body] ?: run {
    val code = when {
        body.startsWith("#x", true) -> body.substring(2).toIntOrNull(16)
        body.startsWith('#') -> body.substring(1).toIntOrNull()
        else -> null
    }
    when {
        code == null || code !in 0..0x10ffff -> "&$body;"
        code <= 0xffff -> code.toChar().toString()
        else -> "${((code - 0x10000) / 0x400 + 0xd800).toChar()}${((code - 0x10000) % 0x400 + 0xdc00).toChar()}"
    }
}

private fun String.isCodePointBoundary(at: Int): Boolean = at !in 1 until length || !this[at - 1].isHighSurrogate() || !this[at].isLowSurrogate()
private fun String.safeStart(at: Int): Int = if (isCodePointBoundary(at)) at else at - 1
private fun String.safeEnd(at: Int): Int = if (isCodePointBoundary(at)) at else at + 1
