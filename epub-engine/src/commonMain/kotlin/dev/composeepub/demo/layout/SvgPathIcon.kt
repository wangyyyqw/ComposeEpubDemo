package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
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

/** 仅把直接由填充路径组成的图标作为替换元素，内嵌 image 的 SVG 封面仍由原有逻辑处理。 */
internal fun StyledElement.isPathIcon(): Boolean =
    children.any { it is StyledElement && it.tag == "path" } && children.all {
        when (it) {
            is StyledText -> it.text.isBlank()
            is StyledElement -> it.tag == "path" || it.tag == "title" || it.tag == "desc"
        }
    }

internal class SvgPathIcon(val viewBox: Rect, val paths: List<Pair<Path, Color>>)

internal fun StyledElement.svgViewBox(): Rect? {
    val raw = attributes.entries.firstOrNull { it.key.equals("viewBox", true) }?.value ?: return null
    val values = raw.trim().split(Regex("""[\s,]+"""), limit = 5)
        .map { it.toFloatOrNull()?.takeIf(Float::isFinite) ?: return null }
    if (values.size != 4 || values[2] <= 0f || values[3] <= 0f) return null
    return Rect(Offset(values[0], values[1]), Size(values[2], values[3]))
}

internal fun StyledElement.svgPathIcon(): SvgPathIcon? {
    val viewBox = svgViewBox() ?: return null
    val paths = children.filterIsInstance<StyledElement>().mapNotNull { it.filledPath(attributes["fill"]) }
    return SvgPathIcon(viewBox, paths)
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

/** 在实际内容盒中按 SVG 默认的 xMidYMid meet 等比绘制，不生成屏幕尺寸的临时位图。 */
internal fun DrawScope.drawSvgPathIcon(icon: SvgPathIcon, rect: Rect) {
    val box = icon.viewBox
    val factor = minOf(rect.width / box.width, rect.height / box.height)
    clipRect(rect.left, rect.top, rect.right, rect.bottom) {
        withTransform({
            translate(rect.center.x - box.center.x * factor, rect.center.y - box.center.y * factor)
            scale(factor, factor, Offset.Zero)
        }) {
            for ((path, color) in icon.paths) drawPath(path, color)
        }
    }
}
