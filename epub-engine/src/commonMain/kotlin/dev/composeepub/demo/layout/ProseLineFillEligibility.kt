package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledNode

/** 保留在段落与所有续片内的真实块资格，不由阅读覆盖对象是否存在推断。 */
internal data class ProseLineFillOwner(val eligible: Boolean)

internal fun StyledElement.allowsLineFill(checkCancellation: () -> Unit): Boolean {
    fun excludes(node: StyledNode, visibleParent: Boolean): Boolean {
        checkCancellation()
        if (node !is StyledElement || node.source != StyledElementSource.Document) return false
        // 即使隐藏，真实块仍分隔正文。只有可见的浮动会改变可用行宽。
        if (node.tag in PROSE_BLOCK_TAGS || node.flowRole(0) != FlowRole.Inline) return true
        val visible = visibleParent && node.style.display != CssDisplay.None
        if (visible && node.style.float != CssFloat.None) return true
        return node.children.any { excludes(it, visible) }
    }
    return children.none { child ->
        if (child is StyledElement && child.source != StyledElementSource.Document) {
            checkCancellation()
            child.style.display != CssDisplay.None && ProseText(checkCancellation).collect(child).isNotEmpty()
        } else excludes(child, true)
    }
}
