package dev.composeepub.demo.css

/** 读入章节时只排除恒不适用的样式，视口相关条件留到级联时再计算。 */
internal fun matchesReadingMedia(
    value: String, viewport: CssViewport?, checkCancellation: () -> Unit, retainDynamic: Boolean = false,
): Boolean {
    checkCancellation()
    if (value.cssTrim().isEmpty()) return true
    return value.cssSplit(",", checkCancellation).any { query ->
        checkCancellation()
        val words = query.lowercase().cssWords(checkCancellation)
        mediaClause(words, viewport, checkCancellation) ?: retainDynamic
    }
}

private fun mediaClause(words: List<String>, viewport: CssViewport?, checkCancellation: () -> Unit): Boolean? {
    val negate = words.firstOrNull() == "not"
    var index = if (negate || words.firstOrNull() == "only") 1 else 0
    val first = words.getOrNull(index) ?: return false
    var matches = true
    var pending = false
    var needsAnd = !first.startsWith('(')
    if (needsAnd) {
        matches = when (first) {
            "screen", "all" -> true
            "print", "speech", "handheld", "aural" -> false
            else -> return false
        }
        index++
    }
    while (index < words.size) {
        checkCancellation()
        if (needsAnd && words[index++] != "and") return false
        if (index == words.size) return false
        needsAnd = true
        val feature = words[index++]
        if (!feature.startsWith('(') || !feature.endsWith(')')) return false
        val body = feature.substring(1, feature.lastIndex).cssTrim()
        when (mediaFeature(body, viewport)) {
            true -> Unit
            false -> matches = false
            null -> pending = true
        }
    }
    return if (pending && matches) null else matches != negate
}

private fun mediaFeature(feature: String, viewport: CssViewport?): Boolean? {
    if (feature == "prefers-color-scheme") return viewport?.let { true }
    val key = feature.substringBefore(':').cssTrim()
    val value = feature.substringAfter(':', "").cssTrim()
    return when (key) {
        "prefers-color-scheme" -> when (value) {
            "dark", "light" -> viewport?.let { it.dark == (value == "dark") }
            else -> false
        }
        "orientation" -> when (value) {
            "portrait", "landscape" -> viewport?.let { (it.size.height >= it.size.width) == (value == "portrait") }
            else -> false
        }
        "min-width", "max-width", "min-height", "max-height" -> {
            val measure = cssMeasure(value, allowNumber = true) ?: return false
            val limit = when (measure.unit) {
                CssUnit.Number, CssUnit.Px -> measure.value
                CssUnit.Em, CssUnit.Rem -> measure.value * 16f
                else -> return false
            }
            if (limit < 0f || !limit.isFinite()) return false
            val size = viewport?.size ?: return null
            val actual = if (key.endsWith("width")) size.width else size.height
            if (key.startsWith("min")) actual >= limit else actual <= limit
        }
        else -> false
    }
}
