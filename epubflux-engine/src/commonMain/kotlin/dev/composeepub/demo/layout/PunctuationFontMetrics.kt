package dev.composeepub.demo.layout

import androidx.compose.ui.text.SpanStyle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 简单 TrueType 字形的 advance 与两侧墨迹留白，比例相对于 unitsPerEm。 */
public data class FontPunctuationGlyphMetrics(
    val advanceRatio: Float,
    val leftBearingRatio: Float,
    val rightBearingRatio: Float,
)

/** 跟随已选字体来源保存的不可变标点指标，不使用全局 family/alias 表。 */
public class PunctuationFontFace private constructor(
    private val os2Weight: Int,
    private val italic: Boolean,
    glyphs: Map<Int, FontPunctuationGlyphMetrics>,
) {
    private val glyphs = glyphs.toMap()

    /** 已选中的真实 face 不匹配斜体时拒绝，普通 face 也不借给合成粗体。 */
    public fun metrics(codePoint: Int, requestedWeight: Int, italic: Boolean): FontPunctuationGlyphMetrics? {
        if (italic != this.italic || (requestedWeight >= 600 && os2Weight < 600)) return null
        return glyphs[codePoint]
    }

    public companion object {
        /** 只接受静态 sfnt TrueType；CFF、布局表、变化轴和不可确定轮廓均不参与。 */
        public fun parse(bytes: ByteArray): PunctuationFontFace? = runCatching {
            val tables = readTables(bytes)
            val head = tables.getValue("head").read(bytes)
            val hhea = tables.getValue("hhea").read(bytes)
            val maxp = tables.getValue("maxp").read(bytes)
            val hmtx = tables.getValue("hmtx").read(bytes)
            val loca = tables.getValue("loca").read(bytes)
            val glyf = tables.getValue("glyf").read(bytes)
            require(head.size >= 54 && hhea.size >= 36 && maxp.size >= 6 && u32(head, 12) == 0x5F0F3CF5)
            val units = u16(head, 18)
            val glyphCount = u16(maxp, 4)
            val metricCount = u16(hhea, 34)
            val locaFormat = i16(head, 50)
            require(units in 16..16384 && glyphCount > 0 && metricCount in 1..glyphCount && locaFormat in 0..1)
            require(loca.size >= (glyphCount + 1) * if (locaFormat == 0) 2 else 4)
            require(hmtx.size >= metricCount * 4 + (glyphCount - metricCount) * 2)
            val os2 = tables["OS/2"]?.read(bytes)
            require(os2 == null || os2.size >= 64)
            val macStyle = u16(head, 44)
            val weight = os2?.let { u16(it, 4) } ?: if (macStyle and 1 != 0) 700 else 400
            val italic = os2?.let { u16(it, 62) and 1 != 0 } ?: (macStyle and 2 != 0)
            require(weight in 1..1000 && (os2 == null || u16(os2, 62) and 0x200 == 0))
            val cmap = parseCmap(tables.getValue("cmap").read(bytes), uniformCompressionPunctuation.map { it.code }.toSet())
            val metrics = linkedMapOf<Int, FontPunctuationGlyphMetrics>()
            for ((codePoint, id) in cmap) {
                if (id <= 0 || id >= glyphCount) continue
                val start = glyphOffset(loca, locaFormat, id)
                val end = glyphOffset(loca, locaFormat, id + 1)
                require(end >= start && end <= glyf.size)
                if (start == end) continue
                val glyph = glyf.copyOfRange(start, end)
                if (glyph.size < 10) continue
                val contours = i16(glyph, 0)
                if (contours <= 0) continue // 空字形或复合字形
                validateSimpleGlyph(glyph, contours)
                val width = i16(glyph, 6) - i16(glyph, 2)
                require(width > 0 && i16(glyph, 8) > i16(glyph, 4))
                val metric = min(id, metricCount - 1)
                val advance = u16(hmtx, metric * 4)
                val bearingAt = if (id < metricCount) id * 4 + 2 else metricCount * 4 + (id - metricCount) * 2
                val left = i16(hmtx, bearingAt)
                if (advance > 0) metrics[codePoint] = FontPunctuationGlyphMetrics(
                    advance.toFloat() / units,
                    left.toFloat() / units,
                    (advance - left - width).toFloat() / units,
                )
            }
            require(metrics.isNotEmpty())
            PunctuationFontFace(weight, italic, metrics)
        }.getOrNull()
    }
}

/** 使用原生 normal/halt advance；仅在不支持 halt 时查询已选中静态 face 的轮廓。 */
internal object PunctuationFontMetrics {
    fun measure(
        char: String,
        style: SpacingStyle,
        advanceOf: (SpanStyle) -> Float,
        face: PunctuationFontFace? = null,
    ): PunctuationMetrics {
        val normal = advanceOf(style.text)
        val explicitHalt = style.text.hasHaltFeature()
        if (explicitHalt) return PunctuationMetrics(normal, 0f, false)
        val halt = advanceOf(style.text.copy(fontFeatureSettings = withHalt(style.text.fontFeatureSettings.orEmpty())))
        val em = style.text.fontSize.value
        val reduction = normal - halt
        if (em > 0f && normal >= em * .9f && reduction > .01f && halt >= normal * .4f) {
            return PunctuationMetrics(normal, reduction, true)
        }
        val hasExplicitFeatures = !style.text.fontFeatureSettings.isNullOrEmpty()
        if (face == null || em <= 0f || normal < em * .9f || style.css.letterSpacing < 0f ||
            hasExplicitFeatures || style.css.fontStretch != 100f) return PunctuationMetrics(normal, 0f, false)
        val glyph = face.metrics(codePoint(char), style.css.fontWeight, style.css.italic)
            ?: return PunctuationMetrics(normal, 0f, false)
        if (abs(glyph.advanceRatio * em - normal) > em * .01f) return PunctuationMetrics(normal, 0f, false)
        val side = min(glyph.leftBearingRatio, glyph.rightBearingRatio)
        return PunctuationMetrics(normal, max(0f, (side - .04f) * em * 2f), false)
    }

    private fun withHalt(features: String): String =
        (features.split(',').map(String::trim).filter { it.substringBefore(' ').trim() != "halt" } + "halt")
            .filter(String::isNotEmpty).joinToString(", ")

    private fun codePoint(value: String): Int {
        if (value.length >= 2 && value[0].isHighSurrogate() && value[1].isLowSurrogate()) {
            return 0x10000 + ((value[0].code - 0xD800) shl 10) + (value[1].code - 0xDC00)
        }
        return value.firstOrNull()?.code ?: 0
    }
}

private data class SfntTable(val offset: Int, val length: Int) {
    fun read(bytes: ByteArray) = bytes.copyOfRange(offset, offset + length)
}

private val excludedSfntTables = setOf("GSUB", "GPOS", "kern", "fvar", "gvar", "avar", "HVAR", "MVAR", "cvar", "CFF ", "CFF2")

private fun readTables(bytes: ByteArray, metrics: Boolean = true): Map<String, SfntTable> {
    val version = u32(bytes, 0)
    require(version == 0x00010000 || version == 0x74727565 || (!metrics && version == 0x4f54544f))
    val count = u16(bytes, 4)
    val directoryEnd = 12 + count * 16
    require(count > 0 && directoryEnd <= bytes.size)
    val tables = linkedMapOf<String, SfntTable>()
    val ranges = mutableListOf<IntRange>()
    repeat(count) { index ->
        val at = 12 + index * 16
        val tag = buildString { repeat(4) { append(bytes[at + it].toInt().and(0xff).toChar()) } }
        val offset = u32(bytes, at + 8)
        val length = u32(bytes, at + 12)
        require(offset <= bytes.size && length <= bytes.size - offset)
        require(!tables.containsKey(tag) && offset >= directoryEnd)
        val table = SfntTable(offset.toInt(), length.toInt())
        tables[tag] = table
        if (length > 0) ranges += table.offset until (table.offset + table.length)
    }
    ranges.sortBy { it.first }
    for (index in 1 until ranges.size) require(ranges[index - 1].last < ranges[index].first)
    if (metrics) require(tables.keys.none { it in excludedSfntTables })
    return tables
}

private fun glyphOffset(loca: ByteArray, format: Int, id: Int): Int =
    if (format == 0) u16(loca, id * 2) * 2 else u32(loca, id * 4)

private fun validateSimpleGlyph(glyph: ByteArray, contours: Int) {
    var previous = -1
    for (index in 0 until contours) {
        val end = u16(glyph, 10 + index * 2)
        require(end > previous)
        previous = end
    }
    var cursor = 10 + contours * 2
    val instructions = u16(glyph, cursor)
    cursor += 2 + instructions
    require(cursor <= glyph.size)
    var points = 0
    var coordinateBytes = 0
    while (points <= previous) {
        require(cursor < glyph.size)
        val flag = glyph[cursor++].toInt() and 0xff
        val repeat = if (flag and 8 == 0) 1 else {
            require(cursor < glyph.size)
            1 + (glyph[cursor++].toInt() and 0xff)
        }
        points += repeat
        require(points <= previous + 1)
        val each = (if (flag and 2 != 0) 1 else if (flag and 16 != 0) 0 else 2) +
            (if (flag and 4 != 0) 1 else if (flag and 32 != 0) 0 else 2)
        coordinateBytes += repeat * each
    }
    require(cursor + coordinateBytes <= glyph.size)
}

/** 平台未提供原生字形查询时，仅随字体租约保留 cmap 子表。 */
internal fun fontCoverage(bytes: ByteArray): ((Int) -> Boolean)? = runCatching {
    val tables = readTables(bytes, metrics = false)
    val maps = unicodeMaps(tables.getValue("cmap").read(bytes))
    val count = u16(tables.getValue("maxp").read(bytes), 4)
    val covers: (Int) -> Boolean = { point -> maps.any { it(point) in 1 until count } }
    covers
}.getOrNull()

private fun parseCmap(data: ByteArray, wanted: Set<Int>): Map<Int, Int> {
    val maps = unicodeMaps(data)
    return wanted.associateWith { point ->
        val glyph = maps.first()(point)
        require(maps.all { it(point) == glyph })
        glyph
    }
}

private fun unicodeMaps(data: ByteArray): List<(Int) -> Int> {
    require(data.size >= 4)
    val count = u16(data, 2)
    require(data.size >= 4 + count * 8)
    val maps = mutableMapOf<Int, (Int) -> Int>()
    repeat(count) { index ->
        val at = 4 + index * 8
        val platform = u16(data, at)
        val encoding = u16(data, at + 2)
        if (platform != 0 && !(platform == 3 && (encoding == 1 || encoding == 10))) return@repeat
        val offset = u32(data, at + 4)
        require(offset in (4 + count * 8)..(data.size - 2))
        if (offset in maps) return@repeat
        when (u16(data, offset)) {
            4 -> maps[offset] = format4(data, offset)
            12 -> maps[offset] = format12(data, offset)
        }
    }
    require(maps.isNotEmpty())
    return maps.values.toList()
}

private inline fun segmentAt(code: Int, count: Int, end: (Int) -> Int): Int {
    var lower = 0
    var upper = count
    while (lower < upper) {
        val middle = (lower + upper) ushr 1
        if (end(middle) < code) lower = middle + 1 else upper = middle
    }
    return lower
}

private fun format4(data: ByteArray, offset: Int): (Int) -> Int {
    val length = u16(data, offset + 2)
    require(length >= 16 && offset + length <= data.size)
    val doubled = u16(data, offset + 6)
    require(doubled > 0 && doubled % 2 == 0)
    val count = doubled / 2
    val ends = offset + 14
    val starts = ends + count * 2 + 2
    val deltas = starts + count * 2
    val ranges = deltas + count * 2
    require(ranges + count * 2 <= offset + length)
    var previous = -1
    for (index in 0 until count) {
        val end = u16(data, ends + index * 2)
        val start = u16(data, starts + index * 2)
        require(start <= end && start > previous)
        val range = u16(data, ranges + index * 2)
        if (range != 0) require(ranges + index * 2 + range + (end - start) * 2 + 2 <= offset + length)
        previous = end
    }
    require(previous == 0xffff)
    return { code ->
        val segment = segmentAt(code, count) { u16(data, ends + it * 2) }
        if (segment == count || code < u16(data, starts + segment * 2)) 0 else {
            val delta = i16(data, deltas + segment * 2)
            val range = u16(data, ranges + segment * 2)
            if (range == 0) (code + delta) and 0xffff else {
                val address = ranges + segment * 2 + range + (code - u16(data, starts + segment * 2)) * 2
                val glyph = u16(data, address)
                if (glyph == 0) 0 else (glyph + delta) and 0xffff
            }
        }
    }
}

private fun format12(data: ByteArray, offset: Int): (Int) -> Int {
    val length = u32(data, offset + 4)
    val count = u32(data, offset + 12)
    require(length >= 16 && offset.toLong() + length <= data.size && count > 0 && count <= (length - 16) / 12)
    var previous = -1
    repeat(count) { index ->
        val at = offset + 16 + index * 12
        val start = u32(data, at); val end = u32(data, at + 4)
        require(start <= end && start > previous && end <= 0x10ffff)
        previous = end
    }
    return { code ->
        val index = segmentAt(code, count) { u32(data, offset + 20 + it * 12) }
        val at = offset + 16 + index * 12
        if (index == count || code < u32(data, at)) 0 else u32(data, at + 8) + code - u32(data, at)
    }
}

private fun u16(bytes: ByteArray, offset: Int): Int {
    require(offset >= 0 && offset + 2 <= bytes.size)
    return ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)
}
private fun i16(bytes: ByteArray, offset: Int): Int = u16(bytes, offset).let { if (it and 0x8000 == 0) it else it - 0x10000 }
private fun u32(bytes: ByteArray, offset: Int): Int {
    require(offset >= 0 && offset + 4 <= bytes.size)
    return ((bytes[offset].toInt() and 0xff) shl 24) or ((bytes[offset + 1].toInt() and 0xff) shl 16) or
        ((bytes[offset + 2].toInt() and 0xff) shl 8) or (bytes[offset + 3].toInt() and 0xff)
}
