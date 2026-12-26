package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssStyle

/** 内边距以直接包含块的宽度为基准，边框与内边距一起交给定位和测量。 */
internal class BoxInsets(style: CssStyle, containingWidth: Float) {
    val paddingLeft = style.padding.left.resolve(containingWidth)
    val paddingRight = style.padding.right.resolve(containingWidth)
    val left = paddingLeft + style.border.left.effectiveWidth
    val right = paddingRight + style.border.right.effectiveWidth
    val top = style.padding.top.resolve(containingWidth) + style.border.top.effectiveWidth
    val bottom = style.padding.bottom.resolve(containingWidth) + style.border.bottom.effectiveWidth
}
