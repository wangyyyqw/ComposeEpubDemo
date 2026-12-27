package dev.composeepub.demo.position

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.findFragmentPath

data class DocumentPoint(val sourcePath: List<Int>, val offset: Int?)

/** 同一章 DOM 中的半开区间；图片等元素端点没有字符偏移。 */
data class DocumentRange(val start: DocumentPoint, val end: DocumentPoint)

/** 在章节 DOM 的节点位置与 CFI 点之间转换。文本偏移按 UTF-16 计数。 */
class ChapterCfiIndex(chapter: EpubChapter) {
    private val packageSteps = parseCfiSteps(chapter.packageCfiPath)
        ?: listOf(CfiStep(6, null), CfiStep((chapter.spineIndex + 1) * 2, null))
    private val packagePath = packageSteps.joinToString("") { "/${it.number}" }
    private val root = chapter.root

    /** 解析已解码的链接片段。有效的同章 CFI 优先，其次按元素 ID 定位，缺失时回退到章首。 */
    fun cfiForFragment(fragment: String?): String? = cfiForFragmentWithCancellation(fragment) {}

    internal fun cfiForFragmentWithCancellation(fragment: String?, checkCancellation: () -> Unit): String? {
        checkCancellation()
        if (fragment != null && resolve(fragment) != null) return fragment
        if (fragment != null) resolveRange(fragment)?.let { return pointAt(it.start.sourcePath, it.start.offset) }
        checkCancellation()
        val path = root.findFragmentPath(fragment, checkCancellation)
        if (path.isNotEmpty()) return pointAt(path)
        return bodyPoint(checkCancellation)?.let { pointAt(it.sourcePath) }
    }

    internal fun bodyPoint(checkCancellation: () -> Unit): DocumentPoint? {
        val bodyIndex = root.children.indexOfFirst {
            checkCancellation()
            it is EpubElement && it.tag == "body"
        }
        return if (bodyIndex >= 0) DocumentPoint(listOf(bodyIndex), null) else null
    }

    /** 由一次排版独占，连续行端点通常落在同一个原文文本节点。 */
    internal inner class TextCursor {
        private var path: List<Int>? = null
        private var prefix = ""
        private var base = 0
        private var length = 0

        fun pointAt(sourcePath: List<Int>, offset: Int? = null): String? {
            if (sourcePath == path) {
                return if (offset != null && offset in 0..length) "$prefix${base + offset})" else null
            }
            return encodePoint(sourcePath, offset) { encoded, preceding, textLength ->
                path = sourcePath.toList()
                prefix = encoded.toString()
                base = preceding
                length = textLength
            }
        }
    }

    fun pointAt(sourcePath: List<Int>, offset: Int? = null): String? =
        encodePoint(sourcePath, offset) { _, _, _ -> }

    private inline fun encodePoint(
        sourcePath: List<Int>, offset: Int?, onText: (StringBuilder, Int, Int) -> Unit,
    ): String? {
        if (sourcePath.isEmpty()) return null
        val result = StringBuilder("epubcfi(").append(packagePath).append('!')
        var parent = root
        for ((depth, index) in sourcePath.withIndex()) {
            val child = parent.children.getOrNull(index) ?: return null
            val (step, precedingText) = positionWithin(parent, index)
            val atEnd = depth == sourcePath.lastIndex
            when (child) {
                is EpubElement -> {
                    if (atEnd && offset != null) return null
                    result.append('/').append(step + 1)
                    child.identifier()?.let { result.append('[').append(escapeAssertion(it)).append(']') }
                    parent = child
                }
                is EpubText -> {
                    val character = offset ?: return null
                    if (!atEnd || character !in 0..child.text.length) return null
                    result.append('/').append(step).append(':')
                    onText(result, precedingText, child.text.length)
                    result.append(precedingText + character)
                }
            }
        }
        return result.append(')').toString()
    }

    /** 从两个原文端点构造范围 CFI，公共 DOM 路径仅写一次。反向或无效端点返回空值。 */
    fun rangeAt(start: DocumentPoint, end: DocumentPoint): String? {
        if (start.sourceOrder(end) > 0) return null
        val first = pointAt(start.sourcePath, start.offset)?.let(::parseChapterCfi) ?: return null
        val last = pointAt(end.sourcePath, end.offset)?.let(::parseChapterCfi) ?: return null
        val limit = minOf(first.contentSteps.size, last.contentSteps.size) - 1
        var common = 0
        while (common < limit && first.contentSteps[common] == last.contentSteps[common]) common++
        val parent = packagePath + if (common == 0) "" else "!" + first.contentSteps.take(common).cfiPath()
        fun endpoint(point: ParsedChapterCfi): String = buildString {
            if (common == 0) append('!')
            append(point.contentSteps.drop(common).cfiPath())
            point.offset?.let { append(':').append(it) }
        }
        return "epubcfi($parent,${endpoint(first)},${endpoint(last)})"
    }

    /** 解析范围的起止点；终点在相邻文本槽边界时保留在前一文本节点。 */
    fun resolveRange(cfi: String): DocumentRange? {
        if (!cfi.startsWith("epubcfi(") || !cfi.endsWith(')')) return null
        val parts = splitCfiRange(cfi.substring(8, cfi.lastIndex)) ?: return null
        if (parts.size != 3 || parts.any(String::isEmpty)) return null
        if (parts.drop(1).any { it.first() !in "/!:" }) return null
        val first = parseChapterCfi("epubcfi(${parts[0]}${parts[1]})") ?: return null
        val last = parseChapterCfi("epubcfi(${parts[0]}${parts[2]})") ?: return null
        if (first.compareTo(last) > 0) return null
        val start = resolve(first, preferPrevious = false) ?: return null
        val end = resolve(last, preferPrevious = true) ?: return null
        return DocumentRange(start, end)
    }

    /** 字符槽边界可按范围起点或终点的方向选回相邻的文本节点。 */
    fun resolve(cfi: String, preferPrevious: Boolean = false): DocumentPoint? =
        parseChapterCfi(cfi)?.let { resolve(it, preferPrevious) }

    private fun resolve(parsed: ParsedChapterCfi, preferPrevious: Boolean): DocumentPoint? {
        if (!packageSteps.matches(parsed.packageSteps)) return null

        var parent = root
        val sourcePath = mutableListOf<Int>()
        for ((depth, step) in parsed.contentSteps.withIndex()) {
            if (step.number % 2 != 0) {
                if (depth != parsed.contentSteps.lastIndex || step.assertion != null) return null
                val (child, offset) = textWithin(parent, step.number, parsed.offset ?: 0, preferPrevious)
                    ?: return null
                return DocumentPoint(sourcePath + child, offset)
            }
            val index = elementIndex(parent, step.number) ?: return null
            parent = parent.children[index] as EpubElement
            if (step.assertion != null && step.assertion != parent.attributes["id"] &&
                step.assertion != parent.attributes["xml:id"]
            ) return null
            sourcePath.add(index)
        }
        return if (parsed.offset == null) DocumentPoint(sourcePath, null) else null
    }
}

/** 仅匹配包路径及可选断言；正文端点留给目标章节索引验证，不读取章节资源。 */
internal fun cfiMatchesChapterPackage(cfi: String, packageCfiPath: String, spineIndex: Int): Boolean {
    if (!cfi.startsWith("epubcfi(") || !cfi.endsWith(')')) return false
    val actual = parseCfiSteps(packageCfiPath)
        ?: listOf(CfiStep(6, null), CfiStep((spineIndex + 1) * 2, null))
    val value = cfi.substring(8, cfi.lastIndex)
    val (commonSteps, separator) = readCfiSteps(value, 0) ?: return false
    // 已到正文分隔符时，即使正文端点无效，也应回退到这个包路径指向的章首。
    if (value.getOrNull(separator) == '!') return actual.matches(commonSteps)
    val parts = splitCfiRange(value) ?: return false
    if (parts.size != 3 || parts.any(String::isEmpty) || parts.drop(1).any { it.first() !in "/!:" }) return false
    return parts.drop(1).all { endpoint ->
        val point = parts[0] + endpoint
        val (steps, end) = readCfiSteps(point, 0) ?: return false
        point.getOrNull(end) == '!' && actual.matches(steps)
    }
}

/**
 * 比较本引擎支持的点 CFI 数值位置，不读 DOM；范围或语法无效时返回空值。
 * 断言只用于真实端点核验，不参与位置排序；同位置不同断言仍由存储层按完整 CFI 去重。
 */
fun comparePointCfis(first: String, second: String): Int? {
    val left = parseComparablePointCfi(first) ?: return null
    val right = parseComparablePointCfi(second) ?: return null
    val packageOrder = DocumentPoint(left.packageSteps.map { it.number }, null)
        .sourceOrder(DocumentPoint(right.packageSteps.map { it.number }, null))
    return if (packageOrder != 0) packageOrder else left.compareTo(right)
}

private fun parseComparablePointCfi(cfi: String): ParsedChapterCfi? {
    val parsed = parseChapterCfi(cfi) ?: return null
    if (parsed.packageSteps.any { it.number % 2 != 0 } ||
        parsed.contentSteps.dropLast(1).any { it.number % 2 != 0 }
    ) return null
    val last = parsed.contentSteps.last()
    if (last.number % 2 != 0 && last.assertion != null) return null
    if (parsed.offset != null && (last.number % 2 == 0 ||
            cfi.substringAfterLast(':').dropLast(1).any { it !in '0'..'9' })
    ) return null
    return parsed
}

private fun EpubElement.identifier(): String? =
    attributes["id"]?.takeIf { it.isNotEmpty() } ?: attributes["xml:id"]?.takeIf { it.isNotEmpty() }

private fun positionWithin(parent: EpubElement, stop: Int): Pair<Int, Int> {
    var step = 1
    var chars = 0
    for (index in 0 until stop) {
        when (val node = parent.children[index]) {
            is EpubElement -> {
                step += 2
                chars = 0
            }
            is EpubText -> chars += node.text.length
        }
    }
    return step to chars
}

private fun elementIndex(parent: EpubElement, step: Int): Int? {
    var remaining = step / 2
    for ((index, child) in parent.children.withIndex()) {
        if (child is EpubElement && --remaining == 0) return index
    }
    return null
}

private fun textWithin(
    parent: EpubElement,
    step: Int,
    offset: Int,
    preferPrevious: Boolean,
): Pair<Int, Int>? {
    var slot = 1
    var remaining = offset
    var boundary: Pair<Int, Int>? = null
    for ((index, child) in parent.children.withIndex()) {
        if (slot > step) break
        if (child is EpubElement) slot += 2
        if (slot != step || child !is EpubText) continue
        if (remaining < child.text.length) return index to remaining
        remaining -= child.text.length
        if (remaining == 0) {
            boundary = index to child.text.length
            if (preferPrevious) return boundary
        }
    }
    return boundary
}

private data class CfiStep(val number: Int, val assertion: String?) {
    fun matches(given: CfiStep): Boolean =
        number == given.number && (given.assertion == null || given.assertion == assertion)
}

private fun List<CfiStep>.matches(given: List<CfiStep>): Boolean =
    size == given.size && indices.all { this[it].matches(given[it]) }

private fun List<CfiStep>.cfiPath(): String = joinToString("") { step ->
    "/${step.number}" + (step.assertion?.let { "[${escapeAssertion(it)}]" } ?: "")
}

private fun ParsedChapterCfi.compareTo(other: ParsedChapterCfi): Int {
    val first = DocumentPoint(contentSteps.map { it.number }, offset)
    val last = DocumentPoint(other.contentSteps.map { it.number }, other.offset)
    return first.sourceOrder(last)
}

private fun splitCfiRange(value: String): List<String>? {
    val parts = mutableListOf<String>()
    var bracket = false
    var escaped = false
    var start = 0
    for ((index, character) in value.withIndex()) {
        if (escaped) {
            escaped = false
            continue
        }
        when (character) {
            '^' -> escaped = true
            '[' -> if (bracket) return null else bracket = true
            ']' -> if (!bracket) return null else bracket = false
            ',' -> if (!bracket) {
                parts.add(value.substring(start, index))
                start = index + 1
            }
        }
    }
    if (bracket || escaped) return null
    return parts.apply { add(value.substring(start)) }
}

private data class ParsedChapterCfi(
    val packageSteps: List<CfiStep>,
    val contentSteps: List<CfiStep>,
    val offset: Int?,
)

private val stepPattern = Regex("/([0-9]+)(?:\\[((?:\\^.|[^\\[\\]^])*)\\])?")
private val assertionEscape = Regex("\\^(.)")

private fun parseChapterCfi(cfi: String): ParsedChapterCfi? {
    if (!cfi.startsWith("epubcfi(") || !cfi.endsWith(')')) return null
    val value = cfi.substring(8, cfi.lastIndex)
    val (packageSteps, separator) = readCfiSteps(value, 0) ?: return null
    if (value.getOrNull(separator) != '!') return null
    val (contentSteps, tail) = readCfiSteps(value, separator + 1) ?: return null
    val offset = when {
        tail == value.length -> null
        value[tail] == ':' -> {
            val digits = value.substring(tail + 1)
            if (digits.isEmpty() || digits.any { it !in '0'..'9' }) return null
            digits.toIntOrNull() ?: return null
        }
        else -> return null
    }
    return ParsedChapterCfi(packageSteps, contentSteps, offset)
}

private fun parseCfiSteps(value: String): List<CfiStep>? =
    readCfiSteps(value, 0)?.takeIf { it.second == value.length }?.first

private fun readCfiSteps(value: String, start: Int): Pair<List<CfiStep>, Int>? {
    val result = mutableListOf<CfiStep>()
    var index = start
    while (value.getOrNull(index) == '/') {
        val match = stepPattern.matchAt(value, index) ?: return null
        val number = match.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val assertion = match.groups[2]?.value?.let { assertionEscape.replace(it) { escape -> escape.groupValues[1] } }
        result.add(CfiStep(number, assertion))
        index = match.range.last + 1
    }
    return if (result.isEmpty()) null else result to index
}

private fun escapeAssertion(value: String): String = buildString {
    for (character in value) {
        if (character in "^[](),;=") append('^')
        append(character)
    }
}
