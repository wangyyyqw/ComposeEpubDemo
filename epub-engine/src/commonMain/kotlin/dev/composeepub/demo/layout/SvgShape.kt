package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import dev.composeepub.demo.css.CssKeyword
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssTransform
import dev.composeepub.demo.css.CssTransformKind
import dev.composeepub.demo.css.cssColor
import dev.composeepub.demo.css.cssOpacity
import dev.composeepub.demo.css.cssSplit
import dev.composeepub.demo.epub.svgLength

private val svgProperties = listOf("fill", "color", "fill-rule", "fill-opacity", "stroke", "stroke-width",
    "stroke-opacity", "stroke-linejoin", "stroke-linecap", "display", "visibility", "opacity")

/** 内联样式优先于呈现属性。只解析静态绘图属性，不请求资源。 */
internal fun svgStyle(parent: Map<String, String>, attribute: (String) -> String?): Map<String, String> {
    val result = parent.toMutableMap()
    for (key in svgProperties) attribute(key)?.trim()?.takeIf { it.isNotEmpty() }?.let { result[key] = it }
    for (entry in attribute("style").orEmpty().cssSplit(";")) {
        val key = entry.substringBefore(':').trim().lowercase()
        if (key in svgProperties) result[key] = entry.substringAfter(':').trim()
    }
    return result
}

internal class SvgShape(
    private val path: Path,
    private val paints: List<Paint>,
    private val transform: Matrix? = null,
) {
    constructor(path: Path, color: Color) : this(path, listOf(Paint().also { it.color = color }))

    fun draw(canvas: Canvas): Boolean {
        if (transform != null) {
            canvas.save()
            canvas.concat(transform)
        }
        for (paint in paints) canvas.drawPath(path, paint)
        if (transform != null) canvas.restore()
        return paints.isNotEmpty()
    }
}

internal fun svgShape(
    path: Path,
    style: Map<String, String>,
    line: Boolean = false,
    currentColor: UInt? = null,
    transform: Matrix? = null,
): SvgShape? {
    if (style["fill-rule"] == "evenodd") path.fillType = PathFillType.EvenOdd
    val opacity = style["opacity"]?.let(::cssOpacity) ?: 1f
    val paints = mutableListOf<Paint>()
    for (key in listOf("fill", "stroke")) {
        if (key == "fill" && line) continue
        val value = style[key] ?: if (key == "fill") "black" else continue
        if (value == "none") continue
        val color = svgColor(value, currentColor, style["color"]) ?: return null
        val paint = Paint()
        paint.color = Color(color.toInt())
        paint.alpha *= opacity * (style["$key-opacity"]?.let(::cssOpacity) ?: 1f)
        if (key == "stroke") {
            val width = svgLength(style["stroke-width"] ?: "1") ?: return null
            if (width <= 0f) continue
            paint.applyStroke(width, style)
        }
        paints += paint
    }
    return SvgShape(path, paints, transform)
}

private fun svgColor(value: String, current: UInt?, declared: String?): UInt? = when (val parsed = cssColor(value)) {
    is UInt -> parsed
    CssKeyword.CurrentColor -> current ?: cssColor(declared ?: "black") as? UInt
    else -> null
}

private fun Paint.applyStroke(width: Float, values: Map<String, String>) {
    style = PaintingStyle.Stroke
    strokeWidth = width
    strokeJoin = when (values["stroke-linejoin"]) {
        "round" -> StrokeJoin.Round
        "bevel" -> StrokeJoin.Bevel
        else -> StrokeJoin.Miter
    }
    strokeCap = when (values["stroke-linecap"]) {
        "round" -> StrokeCap.Round
        "square" -> StrokeCap.Square
        else -> StrokeCap.Butt
    }
}

private val transformPattern = Regex("""(matrix|translate|scale|rotate)\s*\(([^()]*)\)""")
private val transformSeparators = Regex("""[\s,]+""")

/** SVG 平移使用视框坐标，旋转可直接给出中心。按 CSS 绘制端的顺序合并为一次变换。 */
internal fun svgTransform(value: String): Matrix? {
    var at = 0
    val transforms = mutableListOf<CssTransform>()
    for (match in transformPattern.findAll(value)) {
        if (value.substring(at, match.range.first).trim(' ', ',').isNotEmpty()) return null
        val args = match.groupValues[2].trim().split(transformSeparators)
            .map { it.toFloatOrNull()?.takeIf(Float::isFinite) ?: return null }
        if (!transforms.appendSvgTransform(match.groupValues[1], args)) return null
        at = match.range.last + 1
    }
    if (at != value.length) return null
    return readerTransformMatrix(transforms, Rect.Zero, CssLength(0f), CssLength(0f))
}

private fun MutableList<CssTransform>.appendSvgTransform(name: String, args: List<Float>): Boolean {
    fun translate(x: Float, y: Float) = add(CssTransform(CssTransformKind.Translate, x = CssLength(x), y = CssLength(y)))
    val x = args.first()
    return when (name) {
        "matrix" -> args.size == 6 && add(CssTransform(CssTransformKind.Matrix, values = args))
        "translate" -> args.size <= 2 && translate(x, args.getOrElse(1) { 0f })
        "scale" -> args.size <= 2 && add(CssTransform(CssTransformKind.Scale, sx = x, sy = args.getOrNull(1)))
        "rotate" -> {
            if (args.size != 1 && args.size != 3) return false
            if (args.size == 3) translate(args[1], args[2])
            add(CssTransform(CssTransformKind.Rotate, angleDeg = x))
            if (args.size == 3) translate(-args[1], -args[2])
            true
        }
        else -> false
    }
}
