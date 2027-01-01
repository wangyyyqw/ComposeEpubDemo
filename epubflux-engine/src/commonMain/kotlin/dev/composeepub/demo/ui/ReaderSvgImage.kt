package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.PathParser
import com.fleeksoft.ksoup.nodes.Element
import dev.composeepub.demo.epub.localName
import dev.composeepub.demo.epub.readSvgDocument
import dev.composeepub.demo.epub.readSvgHeader
import dev.composeepub.demo.epub.svgLength
import dev.composeepub.demo.layout.fitSvg
import dev.composeepub.demo.layout.svgShape
import dev.composeepub.demo.layout.svgStyle
import dev.composeepub.demo.layout.svgTransform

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
            canvas.fitSvg(box, sourceSize.width.toFloat(), sourceSize.height.toFloat(), root.attr("preserveAspectRatio").trim())
            val renderer = SvgRenderer(canvas, box)
            return bitmap.takeIf { renderer.render(root, emptyMap()) && renderer.painted }
        }
    }
}

private val separators = Regex("""[\s,]+""")

/** 只解释本地静态图元。不执行脚本、不取外部资源，不能呈现的复合图交给缺图降级。 */
private class SvgRenderer(private val canvas: Canvas, private val box: Rect) {
    var painted = false
        private set

    fun render(node: Element, parent: Map<String, String>): Boolean {
        val tag = node.localName()
        if (tag == "title" || tag == "desc" || tag == "metadata" || tag == "defs") return true
        val style = svgStyle(parent) { node.attr(it) }
        if (style["display"] == "none" || style["visibility"] == "hidden") return true
        if (node.hasAttr("clip-path") || node.hasAttr("mask") || node.hasAttr("filter")) return false
        val transform = node.attr("transform").trim().takeIf { it.isNotEmpty() }?.let {
            svgTransform(it) ?: return false
        }
        canvas.save()
        if (transform != null) canvas.concat(transform)
        val supported = when (tag) {
            "svg", "g" -> node.children().all { render(it, style) }
            else -> shape(node, tag, style)
        }
        canvas.restore()
        return supported
    }

    private fun shape(node: Element, tag: String, style: Map<String, String>): Boolean {
        val path = path(node, tag) ?: return false
        if (path.isEmpty) return false
        val shape = svgShape(path, style, line = tag == "line") ?: return false
        if (shape.draw(canvas)) painted = true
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
