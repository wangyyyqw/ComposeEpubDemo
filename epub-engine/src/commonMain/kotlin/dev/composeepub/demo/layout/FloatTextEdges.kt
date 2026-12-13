package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.StyledElement

/** 冻结引擎按整章选择浮动分页；该路径保留完整行距，不能先裁掉浮动之前的标题。 */
internal fun StyledElement.hasFloatFlow(checkCancellation: () -> Unit): Boolean {
    checkCancellation()
    if (style.display == CssDisplay.None || style.outOfFlowPosition) return false
    return style.float != CssFloat.None || children.any {
        it is StyledElement && it.hasFloatFlow(checkCancellation)
    }
}
