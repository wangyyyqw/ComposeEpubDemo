package dev.composeepub.demo.css

/** 同一层只能使用一种连接词。语法错误和不支持的能力分开处理，避免取反时启用无效规则。 */
internal fun matchesCssSupports(source: String, checkCancellation: () -> Unit): Boolean =
    CssCursor(source, checkCancellation).condition() == true

private fun CssCursor.condition(): Boolean? {
    skipSpace()
    val negate = text.startsWith("not", position, ignoreCase = true) &&
        text.getOrNull(position + 3)?.let { it in CSS_SPACE } == true
    if (negate) identifier()
    var matched = feature() ?: return null
    var operator: String? = null
    while (true) {
        val spaced = skipSpace()
        if (next == null) return if (negate) !matched else matched
        if (!spaced || negate) return null
        val word = identifier()?.lowercase() ?: return null
        if (word != "and" && word != "or" || operator != null && word != operator || !skipSpace()) return null
        operator = word
        val other = feature() ?: return null
        matched = if (word == "and") matched && other else matched || other
    }
}

private fun CssCursor.feature(): Boolean? {
    skipSpace()
    val name = identifier()
    val body = group('(', ')') ?: return null
    if (name != null) {
        return name.equals("selector", true) && parseCssSelectors(body, checkCancellation)?.size == 1
    }
    val cursor = CssCursor(body, checkCancellation)
    cursor.skipSpace()
    if (cursor.identifier() != null) {
        cursor.skipSpace()
        if (cursor.next == ':') {
            if (body.cssSplit(";", checkCancellation).size != 1) return false
            return parseCssDeclarations(body, checkCancellation).any { it !is CssAlignmentTypo }
        }
    }
    return CssCursor(body, checkCancellation).condition()
}
