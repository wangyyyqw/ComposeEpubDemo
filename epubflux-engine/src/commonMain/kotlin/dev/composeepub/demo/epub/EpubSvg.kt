package dev.composeepub.demo.epub

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.parser.Parser
import dev.composeepub.demo.css.CssUnit
import dev.composeepub.demo.css.cssMeasure
import kotlin.math.roundToInt
import okio.IOException

internal data class EpubSvgHeader(val size: IntSize, val viewBox: Rect?)

internal fun svgBounds(raw: String): Rect? {
    val values = raw.trim().split(Regex("""[\s,]+"""), limit = 5)
        .map { it.toFloatOrNull()?.takeIf(Float::isFinite) ?: return null }
    if (values.size != 4 || values[2] <= 0f || values[3] <= 0f) return null
    return Rect(Offset(values[0], values[1]), Size(values[2], values[3]))
}

internal fun svgLength(raw: String, reference: Float? = null): Float? {
    val measure = cssMeasure(raw, allowNumber = true) ?: return null
    return when (measure.unit) {
        CssUnit.Number -> measure.value
        CssUnit.Percent -> reference?.let { it * measure.value / 100f }
        else -> measure.length(16f, 16f).resolve(reference ?: 0f)
    }?.takeIf { it.isFinite() }
}

/** 只读 XML 根标签，跳过文件头和注释，不能把 HTML 里的 svg 当作独立图片。 */
internal fun readSvgHeader(bytes: ByteArray): EpubSvgHeader? {
    val end = minOf(bytes.size, EPUB_IMAGE_HEADER_BYTES)
    var first = 0
    if (end >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte()) first = 3
    while (first < end && bytes[first].toInt() in 1..32) first++
    if (first >= end || bytes[first].toInt() != '<'.code) return null
    val text = bytes.decodeToString(first, end)
    var start = 0
    while (start < text.length) {
        val close = when {
            text.startsWith("<?", start) -> "?>"
            text.startsWith("<!--", start) -> "-->"
            text.startsWith("<!DOCTYPE svg", start) -> ">"
            else -> break
        }
        val stop = text.indexOf(close, start + 2)
        if (stop < 0 || close == "-->" && text.indexOf("--", start + 4) != stop) return null
        start = stop + close.length
        while (start < text.length && text[start].isWhitespace()) start++
    }
    if (!text.startsWith("<svg", start)) return null
    val last = text.indexOf('>', start)
    if (last < 0) return null
    val tag = text.substring(start, last).trimEnd().removeSuffix("/") + "/>"
    val root = Parser.xmlParser().parseInput(tag, "").children().singleOrNull() ?: return null
    return root.svgHeader()
}

private fun Element.svgHeader(): EpubSvgHeader? {
    if (tagName() != "svg" || attr("xmlns") != "http://www.w3.org/2000/svg") return null
    val box = svgBounds(attr("viewBox"))
    val ratio = box?.let { it.width / it.height }
    val w = svgLength(attr("width"))
    val h = svgLength(attr("height"))
    // 与 Chrome 的自然尺寸一致。仅有比例时在默认 300 × 150 视口内等比适配。
    val width = w ?: if (ratio == null) 300f else if (h != null) h * ratio else minOf(300f, 150f * ratio)
    val height = h ?: if (ratio == null) 150f else width / ratio
    if (width !in .5f..Int.MAX_VALUE.toFloat() || height !in .5f..Int.MAX_VALUE.toFloat()) return null
    return EpubSvgHeader(IntSize(width.roundToInt(), height.roundToInt()), box)
}

internal fun readSvgDocument(bytes: ByteArray, header: EpubSvgHeader): Element? {
    val text = bytes.decodeToString().removePrefix("\uFEFF").normalizeMarkupNewlines()
    val document = try {
        Parser.xmlParser().setTrackPosition(true).parseEpubMarkup(text, "SVG")
    } catch (_: IOException) {
        return null
    }
    val root = document.children().singleOrNull() ?: return null
    return root.takeIf { it.svgHeader() == header && it.isExplicitlyClosedTree(text) }
}
