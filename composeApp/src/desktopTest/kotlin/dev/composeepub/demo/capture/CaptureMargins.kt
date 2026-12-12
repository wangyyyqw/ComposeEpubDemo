package dev.composeepub.demo.capture

import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.resolveBoxWidth
import dev.composeepub.demo.layout.FlowRole
import dev.composeepub.demo.layout.flowRole
import dev.composeepub.demo.layout.retainsFlowRole

/** 在采集坐标系重建冻结章节的水平投影。保留容器以内容框替换累计值，列表缩进仅由列表项消费。 */
internal data class CaptureMargins(
    private val page: Double,
    private val origin: Double = 0.0,
    private val width: Double = page,
    private val left: Double = 0.0,
    private val right: Double = 0.0,
    private val indent: Double = 0.0,
) {
    fun descendants(node: StyledElement): CaptureMargins {
        val css = node.style
        if (css.display == CssDisplay.TableCell || css.display == CssDisplay.InlineBlock) return CaptureMargins(width)
        if (node.tag == "html" || node.tag == "li") return this
        val insetLeft = css.margin.left.px() + css.padding.left.px()
        val insetRight = css.margin.right.px() + css.padding.right.px()
        if (node.tag == "ul" || node.tag == "ol") return copy(indent = indent + insetLeft + css.border.left.effectiveWidth.decimal())
        return container(node, insetLeft, insetRight)
    }

    private fun container(node: StyledElement, insetLeft: Double, insetRight: Double): CaptureMargins {
        val css = node.style
        val body = node.tag == "body"
        val retained = if (body) css.writingMode == CssWritingMode.HorizontalTb
            else node.retainsFlowRole(node.flowRole(0) == FlowRole.PromotedBlock)
        if (!body && !retained) return copy(left = left + insetLeft, right = right + insetRight)
        val start = insetLeft + css.border.left.effectiveWidth.decimal()
        val end = insetRight + css.border.right.effectiveWidth.decimal()
        if (!retained) return copy(left = left + start, right = right + end)
        val x = origin + start
        val available = if (css.width == null && css.minWidth == null && css.maxWidth == null)
            (width - (start + end)).coerceAtLeast(0.0)
        else css.resolveBoxWidth(width.toFloat()).decimal()
        return copy(origin = x, width = available, left = x, right = page - x - available)
    }

    fun project(node: StyledElement): List<Double>? {
        val css = node.style
        if (css.position == CssPosition.Absolute || css.position == CssPosition.Fixed ||
            css.display == CssDisplay.TableCell || css.display == CssDisplay.InlineBlock) return null
        val inset = left + if (css.display == CssDisplay.ListItem) indent else 0.0
        if (inset <= 0 && right <= 0) return null
        val m = css.margin
        return listOf(m.left.px() + inset.coerceAtLeast(0.0), m.top.px(),
            m.right.px() + right.coerceAtLeast(0.0), m.bottom.px())
    }

    private fun CssLength.px(): Double = resolve(width.toFloat()).decimal()

    // 从采集 JSON 同一精度的 CSS 数值开始，用双精度计算页面剩余宽度。
    private fun Float.decimal(): Double = toString().toDouble()
}
