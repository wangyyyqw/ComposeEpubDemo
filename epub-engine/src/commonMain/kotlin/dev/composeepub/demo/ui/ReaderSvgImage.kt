package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.vector.PathParser
import com.fleeksoft.ksoup.nodes.Element
import dev.composeepub.demo.css.CssKeyword
import dev.composeepub.demo.css.cssColor
import dev.composeepub.demo.css.cssSplit
import dev.composeepub.demo.epub.localName
import dev.composeepub.demo.epub.readSvgDocument
import dev.composeepub.demo.epub.readSvgHeader
import dev.composeepub.demo.epub.svgLength

/** 与位图共用尺寸报价和像素预留。只在实际解码时解析图元并创建目标位图。 */
internal fun planSvgImage(bytes: ByteArray, width: Int?, nativeSampling: Boolean): ReaderImageDecodePlan? {
    val header = readSvgHeader(bytes) ?: return null
    val request = readerImageDecodeRequest(header.size, width, nativeSampling) ?: return null
    return object : ReaderImageDecodePlan {
        override val sourceSize = header.size
        override val outputSize = request.outputSize
        override val peakEstimatedPixelBytes = request.peakEstimatedPixelBytes

        override fun decode(bytes: ByteArray): ImageBitmap? {
            val root = readSvgDocument(bytes, header) ?: return null
            val box = header.viewBox ?: Rect(0f, 0f, sourceSize.width.toFloat(), sourceSize.height.toFloat())
            val bitmap = ImageBitmap(outputSize.width, outputSize.height)
            val canvas = Canvas(bitmap)
            canvas.scale(outputSize.width.toFloat() / sourceSize.width, outputSize.height.toFloat() / sourceSize.height)
            canvas.fitSvg(box, sourceSize.width.toFloat(), sourceSize.height.toFloat(), root.attr("preserveAspectRatio"))
            val renderer = SvgRenderer(canvas, box)
            return bitmap.takeIf { renderer.render(root, emptyMap()) && renderer.painted }
        }
    }
}

private fun Canvas.fitSvg(box: Rect, width: Float, height: Float, fit: String) {
    val sx = width / box.width
    val sy = height / box.height
    if (fit.trim() == "none") scale(sx, sy) else {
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

private val svgProperties = listOf("fill", "color", "fill-rule", "fill-opacity", "stroke", "stroke-width",
    "stroke-opacity", "display", "visibility", "opacity")
private val transformPattern = Regex("""(translate|scale|rotate)\s*\(([^()]*)\)""")
private val separators = Regex("""[\s,]+""")

/** 只解释本地静态图元。不执行脚本、不取外部资源，不能呈现的复合图交给缺图降级。 */
private class SvgRenderer(private val canvas: Canvas, private val box: Rect) {
    var painted = false
        private set

    fun render(node: Element, parent: Map<String, String>): Boolean {
        val tag = node.localName()
        if (tag == "title" || tag == "desc" || tag == "metadata" || tag == "defs") return true
        val style = parent.toMutableMap()
        for (key in svgProperties) if (node.hasAttr(key)) style[key] = node.attr(key).trim()
        for (entry in node.attr("style").cssSplit(";")) {
            val key = entry.substringBefore(':').trim()
            if (key in svgProperties) style[key] = entry.substringAfter(':').trim()
        }
        if (style["display"] == "none" || style["visibility"] == "hidden") return true
        if (node.hasAttr("clip-path") || node.hasAttr("mask") || node.hasAttr("filter")) return false
        canvas.save()
        val supported = transform(node.attr("transform").trim()) && when (tag) {
            "svg", "g" -> node.children().all { render(it, style) }
            else -> shape(node, tag, style)
        }
        canvas.restore()
        return supported
    }

    private fun transform(value: String): Boolean {
        var at = 0
        for (match in transformPattern.findAll(value)) {
            if (value.substring(at, match.range.first).trim(' ', ',').isNotEmpty()) return false
            val args = match.groupValues[2].trim().split(separators)
                .map { it.toFloatOrNull()?.takeIf(Float::isFinite) ?: return false }
            val x = args.first()
            when (match.groupValues[1]) {
                "translate" -> if (args.size <= 2) canvas.translate(x, args.getOrElse(1) { 0f }) else return false
                "scale" -> if (args.size <= 2) canvas.scale(x, args.getOrElse(1) { x }) else return false
                "rotate" -> when (args.size) {
                    1 -> canvas.rotate(x)
                    3 -> {
                        canvas.translate(args[1], args[2])
                        canvas.rotate(x)
                        canvas.translate(-args[1], -args[2])
                    }
                    else -> return false
                }
            }
            at = match.range.last + 1
        }
        return at == value.length
    }

    private fun shape(node: Element, tag: String, style: Map<String, String>): Boolean {
        val path = path(node, tag) ?: return false
        if (path.isEmpty) return false
        if (style["fill-rule"] == "evenodd") path.fillType = PathFillType.EvenOdd
        val opacity = style["opacity"]?.toFloatOrNull() ?: 1f
        for (key in listOf("fill", "stroke")) {
            if (key == "fill" && tag == "line") continue
            val value = style[key] ?: if (key == "fill") "black" else continue
            if (value == "none") continue
            val color = when (val parsed = cssColor(value)) {
                is UInt -> parsed
                CssKeyword.CurrentColor -> cssColor(style["color"] ?: "black") as? UInt ?: return false
                else -> return false
            }
            val paint = Paint()
            paint.color = Color(color.toInt())
            val alpha = opacity * (style["$key-opacity"]?.toFloatOrNull() ?: 1f)
            paint.alpha = (paint.alpha * alpha).coerceIn(0f, 1f)
            if (key == "stroke") {
                paint.style = PaintingStyle.Stroke
                paint.strokeWidth = svgLength(style["stroke-width"] ?: "1") ?: return false
                if (paint.strokeWidth <= 0f) continue
            }
            canvas.drawPath(path, paint)
            painted = true
        }
        return true
    }

    private fun path(node: Element, tag: String): Path? {
        fun x(name: String) = svgLength(node.attr(name), box.width) ?: 0f
        fun y(name: String) = svgLength(node.attr(name), box.height) ?: 0f
        val path = Path()
        when (tag) {
            "path" -> return PathParser().parsePathString(node.attr("d")).toPath()
            "rect" -> {
                val left = x("x")
                val top = y("y")
                path.addRect(Rect(left, top, left + x("width"), top + y("height")))
            }
            "circle", "ellipse" -> {
                val cx = x("cx")
                val cy = y("cy")
                val rx = x(if (tag == "circle") "r" else "rx")
                val ry = if (tag == "circle") rx else y("ry")
                path.addOval(Rect(cx - rx, cy - ry, cx + rx, cy + ry))
            }
            "line" -> {
                path.moveTo(x("x1"), y("y1"))
                path.lineTo(x("x2"), y("y2"))
            }
            "polygon", "polyline" -> {
                val points = node.attr("points").trim().split(separators)
                    .map { it.toFloatOrNull()?.takeIf(Float::isFinite) ?: return null }
                if (points.size < 4 || points.size % 2 != 0) return null
                path.moveTo(points[0], points[1])
                for (i in 2 until points.size step 2) path.lineTo(points[i], points[i + 1])
                if (tag == "polygon") path.close()
            }
            else -> return null
        }
        return path
    }
}
