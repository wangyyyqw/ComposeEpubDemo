package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssKeyword
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.cssColor
import dev.composeepub.demo.epub.svgBounds

/** 仅把直接由填充路径组成的图标作为替换元素，内嵌 image 的 SVG 封面仍由原有逻辑处理。 */
internal fun StyledElement.isPathIcon(): Boolean =
    children.any { it is StyledElement && it.tag == "path" } && children.all {
        when (it) {
            is StyledText -> it.text.isBlank()
            is StyledElement -> it.tag == "path" || it.tag == "title" || it.tag == "desc"
        }
    }

internal class SvgPathIcon(
    val viewBox: Rect,
    val paths: List<Pair<Path, Color>>,
    val preserveAspectRatio: String = "",
)

internal fun StyledElement.svgViewBox(): Rect? {
    val raw = attributes.entries.firstOrNull { it.key.equals("viewBox", true) }?.value ?: return null
    return svgBounds(raw)
}

internal fun StyledElement.svgPathIcon(): SvgPathIcon? {
    val viewBox = svgViewBox() ?: return null
    val paths = children.filterIsInstance<StyledElement>().mapNotNull { it.filledPath(attributes["fill"]) }
    val fit = attributes.entries.firstOrNull { it.key.equals("preserveAspectRatio", true) }?.value.orEmpty()
    return SvgPathIcon(viewBox, paths, fit.trim())
}

private fun StyledElement.filledPath(inheritedFill: String?): Pair<Path, Color>? {
    if (tag != "path" || style.display == CssDisplay.None || style.visibility != CssVisibility.Visible) return null
    val data = attributes["d"] ?: return null
    val color = when (val fill = cssColor(attributes["fill"] ?: inheritedFill ?: "black")) {
        is UInt -> Color(fill.toInt())
        CssKeyword.CurrentColor -> style.color?.let { Color(it.toInt()) } ?: Color.Black
        else -> return null
    }
    val path = try {
        PathParser().parsePathString(data).toPath()
    } catch (_: IllegalArgumentException) {
        // 损坏的路径不能中断整章排版，保留图标占位。
        return null
    }
    if (attributes["fill-rule"] == "evenodd") path.fillType = PathFillType.EvenOdd
    return path to color
}

/** 内嵌路径和独立 SVG 共用视框映射，裁切范围由调用方的内容盒决定。 */
internal fun Canvas.fitSvg(box: Rect, width: Float, height: Float, fit: String) {
    val sx = width / box.width
    val sy = height / box.height
    if (fit == "none") scale(sx, sy) else {
        val factor = if (fit.endsWith("slice")) maxOf(sx, sy) else minOf(sx, sy)
        fun position(axis: String) = when {
            "${axis}Min" in fit -> 0f
            "${axis}Max" in fit -> 1f
            else -> .5f
        }
        val x = position("x")
        val y = position("Y")
        translate((width - box.width * factor) * x, (height - box.height * factor) * y)
        scale(factor, factor)
    }
    translate(-box.left, -box.top)
}

internal fun DrawScope.drawSvgPathIcon(icon: SvgPathIcon, rect: Rect) {
    clipRect(rect.left, rect.top, rect.right, rect.bottom) {
        withTransform({ translate(rect.left, rect.top) }) {
            drawContext.canvas.fitSvg(icon.viewBox, rect.width, rect.height, icon.preserveAspectRatio)
            for ((path, color) in icon.paths) drawPath(path, color)
        }
    }
}
