package dev.composeepub.demo.position

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubText

data class DocumentPoint(val sourcePath: List<Int>, val offset: Int?)

/** 在章节 DOM 的节点位置与 CFI 点之间转换。文本偏移按 UTF-16 计数。 */
class ChapterCfiIndex(chapter: EpubChapter) {
    private val packageSteps = parseCfiSteps(chapter.packageCfiPath)
        ?: listOf(CfiStep(6, null), CfiStep((chapter.spineIndex + 1) * 2, null))
    private val packagePath = packageSteps.joinToString("") { "/${it.number}" }
    private val root = chapter.root

    fun pointAt(sourcePath: List<Int>, offset: Int? = null): String? {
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
                    result.append('/').append(step).append(':').append(precedingText + character)
                }
            }
        }
        return result.append(')').toString()
    }

    /** 字符槽边界可按范围起点或终点的方向选回相邻的文本节点。 */
    fun resolve(cfi: String, preferPrevious: Boolean = false): DocumentPoint? {
        val parsed = parseChapterCfi(cfi) ?: return null
        if (packageSteps.size != parsed.packageSteps.size) return null
        if (!packageSteps.zip(parsed.packageSteps).all { (actual, given) -> actual.matches(given) }) return null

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
            if (step.assertion != null && step.assertion != parent.identifier()) return null
            sourcePath.add(index)
        }
        return if (parsed.offset == null) DocumentPoint(sourcePath, null) else null
    }
}

private fun EpubElement.identifier(): String? =
    (attributes["id"] ?: attributes["xml:id"])?.takeIf { it.isNotEmpty() }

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
        value[tail] == ':' -> value.substring(tail + 1).toIntOrNull()?.takeIf { it >= 0 } ?: return null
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
