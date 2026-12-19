package dev.composeepub.demo.css

/** 读入章节时只排除恒不适用的样式，视口相关条件留到级联时再计算。 */
internal fun matchesReadingMedia(
    value: String, viewport: CssViewport?, checkCancellation: () -> Unit, retainDynamic: Boolean = false,
): Boolean {
    checkCancellation()
    if (value.cssTrim().isEmpty()) return true
    val media = ReadingMedia(viewport, checkCancellation)
    return value.cssSplit(",", checkCancellation).any { query ->
        val result = media.clause(query.lowercase().cssWords(checkCancellation))
        result == Match.Yes || retainDynamic && result == Match.Pending
    }
}

// 未知特性取反后仍未知。尚未获得视口的有效条件需要留到排版时求值。
private enum class Match {
    Yes, No, Unknown, Pending;

    operator fun not() = when (this) {
        Yes -> No
        No -> Yes
        else -> this
    }

    fun combine(other: Match, any: Boolean): Match {
        val decisive = if (any) Yes else No
        return when {
            this == decisive || other == decisive -> decisive
            this == Pending || other == Pending -> Pending
            this == Unknown || other == Unknown -> Unknown
            else -> !decisive
        }
    }
}

private fun match(value: Boolean) = if (value) Match.Yes else Match.No

private class ReadingMedia(private val viewport: CssViewport?, private val checkCancellation: () -> Unit) {
    fun clause(words: List<String>, depth: Int = 0): Match {
        val negate = words.firstOrNull() == "not"
        val index = if (negate || words.firstOrNull() == "only") 1 else 0
        val first = words.getOrNull(index) ?: return Match.Unknown
        val result = if (first.startsWith('(')) {
            if (words.first() == "only" || negate && words.size != 2) return Match.Unknown
            conditions(words, index, depth, any = words.getOrNull(index + 1) == "or")
        } else {
            if (depth != 0) return Match.Unknown
            typedClause(words, index)
        }
        return if (negate) !result else result
    }

    private fun typedClause(words: List<String>, index: Int): Match {
        val screen = when (words[index]) {
            "screen", "all" -> Match.Yes
            "print", "speech", "handheld", "aural" -> Match.No
            else -> return Match.Unknown
        }
        return when {
            index + 1 == words.size -> screen
            words[index + 1] != "and" -> Match.Unknown
            else -> screen.combine(conditions(words, index + 2, 0, any = false), any = false)
        }
    }

    private fun conditions(words: List<String>, start: Int, depth: Int, any: Boolean): Match {
        if ((words.size - start) % 2 == 0) return Match.Unknown
        val join = if (any) "or" else "and"
        var result = match(!any)
        for (index in start until words.size step 2) {
            checkCancellation()
            if (index > start && words[index - 1] != join) return Match.Unknown
            val token = words[index]
            if (!token.startsWith('(') || !token.endsWith(')')) return Match.Unknown
            val body = token.substring(1, token.lastIndex).cssTrim()
            val part = if (body.startsWith('(') || body.startsWith("not ")) {
                if (depth >= 32) return Match.Unknown
                clause(body.cssWords(checkCancellation), depth + 1)
            } else feature(body)
            result = result.combine(part, any)
        }
        return result
    }

    private fun feature(body: String): Match {
        if (':' !in body) return when (body) {
            "prefers-color-scheme", "orientation" -> if (viewport == null) Match.Pending else Match.Yes
            "width", "height", "aspect-ratio" -> compare(body, ">", "0")
            else -> range(body)
        }
        val key = body.substringBefore(':').cssTrim()
        val value = body.substringAfter(':').cssTrim()
        return when (key) {
            "prefers-color-scheme" -> when (value) {
                "dark", "light" -> viewport?.let { match(it.dark == (value == "dark")) } ?: Match.Pending
                else -> Match.Unknown
            }
            "orientation" -> when (value) {
                "portrait", "landscape" -> viewport?.let {
                    match((it.size.height >= it.size.width) == (value == "portrait"))
                } ?: Match.Pending
                else -> Match.Unknown
            }
            else -> when {
                key.startsWith("min-") -> compare(key.drop(4), ">=", value)
                key.startsWith("max-") -> compare(key.drop(4), "<=", value)
                else -> compare(key, "=", value)
            }
        }
    }

    private fun range(body: String): Match {
        val first = comparison.find(body) ?: return Match.Unknown
        val left = body.substring(0, first.range.first).cssTrim()
        val last = first.next()
        if (last == null) {
            val right = body.substring(first.range.last + 1).cssTrim()
            return if (left in dimensions) compare(left, first.value, right)
            else compare(right, first.value, left, reversed = true)
        }
        if (first.value == "=" || first.value.first() != last.value.first() || last.next() != null) return Match.Unknown
        val name = body.substring(first.range.last + 1, last.range.first).cssTrim()
        val right = body.substring(last.range.last + 1).cssTrim()
        return compare(name, first.value, left, reversed = true).combine(compare(name, last.value, right), any = false)
    }

    private fun lengthLimit(value: String): Float? {
        val length = viewport?.resolve(value, checkCancellation) ?: value
        val measure = cssMeasure(length) ?: return null
        if (measure.unit == CssUnit.Percent) return null
        if (measure.calculation != null && measure.calculation.lengthPower() != 1) return null
        return measure.length(16f, 16f).value
    }

    private fun compare(name: String, op: String, value: String, reversed: Boolean = false): Match {
        if (name !in dimensions) return Match.Unknown
        val limit = if (name == "aspect-ratio") {
            cssRatio(value) ?: return Match.Unknown
        } else {
            if (viewport == null && viewportUnit.containsMatchIn(value)) return Match.Pending
            lengthLimit(value) ?: return Match.Unknown
        }
        val size = viewport?.size ?: return Match.Pending
        val actual = when (name) {
            "width" -> size.width.toFloat()
            "height" -> size.height.toFloat()
            else -> size.width.toFloat() / size.height
        }
        return if (reversed) compareValues(limit, op, actual) else compareValues(actual, op, limit)
    }

    private fun compareValues(left: Float, op: String, right: Float): Match {
        return match(when (op) {
            "<" -> left < right
            "<=" -> left <= right
            ">" -> left > right
            ">=" -> left >= right
            else -> left == right
        })
    }
}

// 媒体宽高只接受长度。乘除叠加量纲，加减要求量纲一致，百分比没有参照物。
private fun CssCalcExpression.lengthPower(): Int? {
    return when (this) {
        is CssCalcExpression.Number -> when (unit) {
            "%" -> null
            "" -> 0
            else -> 1
        }
        is CssCalcExpression.Operation -> {
            val a = left.lengthPower() ?: return null
            val b = right.lengthPower() ?: return null
            when (operator) {
                '*' -> a + b
                '/' -> a - b
                else -> a.takeIf { a == b }
            }
        }
        else -> null
    }
}

private val comparison = Regex("[<>]=?|=")
private val dimensions = setOf("width", "height", "aspect-ratio")
