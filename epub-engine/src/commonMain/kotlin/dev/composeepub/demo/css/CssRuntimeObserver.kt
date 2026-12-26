package dev.composeepub.demo.css

/** 单次章节准备期收集日志。关闭时不保留匹配或来源数据。 */
internal interface CssRuntimeObserver {
    fun record(event: CssRuntimeEvent)
    fun matched(rule: Int, path: List<Int>)
}

internal sealed class CssRuntimeEvent {
    internal data class Sheet(
        val path: String, val state: String, val parent: String? = null, val media: String = "", val text: String? = null,
    ) : CssRuntimeEvent()

    internal data class Condition(val path: String, val kind: String, val expression: String, val matched: Boolean) : CssRuntimeEvent()

    internal data class Rule(
        val path: String, val selector: String, val media: List<String>, val state: String,
        val first: Int, val count: Int, val properties: List<String>,
    ) : CssRuntimeEvent()

    internal data class Inline(val path: List<Int>, val properties: List<String>) : CssRuntimeEvent()
}

internal fun List<CssParsedDeclaration>.runtimePropertyNames(): List<String> =
    map { declaration -> declaration.property?.name ?: "--*" }
