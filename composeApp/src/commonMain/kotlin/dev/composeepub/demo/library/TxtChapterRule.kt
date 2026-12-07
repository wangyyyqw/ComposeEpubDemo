package dev.composeepub.demo.library

/** 个人规则只用于显式预览；自动开关不会改变现有 TXT 导入行为。 */
internal data class TxtChapterRule(
    val id: String,
    val name: String,
    val pattern: String,
    val volumePattern: String? = null,
    val caseSensitive: Boolean = true,
    val autoEnabled: Boolean = false,
) {
    fun validate() { compile() }

    internal fun compile(): CompiledTxtChapterRule {
        if (id.isBlank()) throw TxtChapterRuleException("规则 ID 不能为空")
        if (name.isBlank()) throw TxtChapterRuleException("规则名称不能为空")
        return CompiledTxtChapterRule(
            compilePattern(pattern, caseSensitive, "章节"),
            volumePattern?.let { compilePattern(it, caseSensitive, "分卷") },
        )
    }
}

internal class TxtChapterRuleException(message: String) : IllegalArgumentException(message)

internal data class CompiledTxtChapterRule(val chapter: Regex, val volume: Regex?)

private fun compilePattern(pattern: String, caseSensitive: Boolean, label: String): Regex {
    if (pattern.isBlank()) throw TxtChapterRuleException("${label}正则不能为空")
    val expression = try {
        Regex(pattern, if (caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE))
    } catch (_: IllegalArgumentException) {
        throw TxtChapterRuleException("${label}正则无效")
    }
    if (expression.matches("")) throw TxtChapterRuleException("${label}正则不能匹配空行")
    return expression
}
