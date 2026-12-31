package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.StyledElement

/** 整章的浮动决定分页容差；段内浮图另按正文处理页边行距。 */
internal fun StyledElement.hasFloatFlow(checkCancellation: () -> Unit): Boolean {
    checkCancellation()
    if (style.display == CssDisplay.None || style.outOfFlowPosition) return false
    return style.float != CssFloat.None || children.any {
        it is StyledElement && it.hasFloatFlow(checkCancellation)
    }
}

internal fun StyledElement.hasInlineFloatImage(checkCancellation: () -> Unit): Boolean {
    checkCancellation()
    if (style.display == CssDisplay.None || style.outOfFlowPosition) return false
    return children.any { child ->
        child is StyledElement && (tag == "p" && child.style.float != CssFloat.None && child.isImage() &&
            child.style.display != CssDisplay.None || child.hasInlineFloatImage(checkCancellation))
    }
}
