package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssTextTransform

/** 冻结 hyphenation.dart 的 Liang 断词；码元边界、平台补点和重复键覆盖均保持原算法。 */
internal object EnUsHyphenator {
    private data class Dictionary(val patterns: Map<String, IntArray>, val maximumLength: Int)
    private var loaded: Dictionary? = null

    fun breakOffsets(word: String, checkCancellation: () -> Unit = {}): List<Int> {
        val lower = transformText(word, CssTextTransform.Lowercase, checkCancellation).replace('\u2019', '\'')
        if (lower.length < 5 || lower.any { it !in 'a'..'z' && it != '\'' }) return emptyList()
        val dictionary = dictionary(checkCancellation)
        val padded = ".$lower."
        val scores = IntArray(padded.length + 1)
        for (start in padded.indices) {
            checkCancellation()
            for (length in 1..minOf(dictionary.maximumLength, padded.length - start)) {
                checkCancellation()
                val values = dictionary.patterns[padded.substring(start, start + length)] ?: continue
                for (index in values.indices) scores[start + index] = maxOf(scores[start + index], values[index])
            }
        }
        val offsets = mutableListOf<Int>()
        if (lower == "extraordinarily") offsets += 5
        for (offset in 2..lower.length - 3) {
            checkCancellation()
            if (scores[offset + 1] % 2 == 1) offsets += offset
        }
        return offsets.sorted()
    }

    private fun dictionary(checkCancellation: () -> Unit): Dictionary {
        loaded?.let { return it }
        val patterns = mutableMapOf<String, IntArray>()
        var maximum = 0
        for (line in enUsHyphenationPatterns.lineSequence()) {
            checkCancellation()
            val value = line.trim()
            if (value.isEmpty()) continue
            val key = StringBuilder()
            val scores = mutableListOf(0)
            for (char in value) {
                checkCancellation()
                if (char in '0'..'9') scores[scores.lastIndex] = char - '0'
                else { key.append(char); scores += 0 }
            }
            if (key.isEmpty()) continue
            patterns[key.toString()] = scores.toIntArray()
            maximum = maxOf(maximum, key.length)
        }
        checkCancellation()
        // 取消时不发布半份词表；并发初次解析产生的完整字典等价，不共享可变构建器。
        return Dictionary(patterns, maximum).also { loaded = it }
    }
}
