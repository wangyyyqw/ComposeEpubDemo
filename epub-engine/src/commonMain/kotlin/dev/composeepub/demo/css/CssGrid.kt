package dev.composeepub.demo.css

import dev.composeepub.demo.css.CssProperty.*

// 书内 repeat 和行号都来自外部输入，先限制展开数量，避免巨大重复数占满内存。
internal const val GRID_TRACK_LIMIT = 1000

internal data class CssGridTrack(
    val min: CssMeasure? = null,
    val max: CssMeasure? = null,
    val fraction: Float? = null,
)

internal data class CssGridTemplate(
    val tracks: List<CssGridTrack> = emptyList(),
    val repeat: IntRange = IntRange.EMPTY,
    val fit: Boolean = false,
)

internal data class CssGridLine(val number: Int = 0, val span: Boolean = false, val name: String? = null)
internal data class CssGridFlow(val column: Boolean = false, val dense: Boolean = false)
internal data class CssGridAxis(
    val template: CssGridTemplate,
    val implicit: List<CssGridTrack>,
    val start: CssGridLine,
    val end: CssGridLine,
    val gap: CssLength?,
)

internal data class CssGrid(
    val columns: CssGridAxis,
    val rows: CssGridAxis,
    val flow: CssGridFlow,
    val areas: CssGridAreas,
    val justifyContent: CssAlignContent,
    val justifyItems: CssAlignItems,
    val justifySelf: CssAlignItems?,
    val font: Float,
    val root: Float,
)

internal val CssStyle.grid get() = components.box.grid

internal fun cssGridFlow(value: String): CssGridFlow? {
    val parts = value.cssWords()
    if (parts.size !in 1..2 || parts.any { it != "row" && it != "column" && it != "dense" }) return null
    if (parts.size == 2 && parts.count { it == "dense" } != 1) return null
    return CssGridFlow("column" in parts, "dense" in parts)
}

internal fun cssGridLine(value: String): CssGridLine? {
    val words = value.lowercase().cssWords()
    if (words.size == 1 && words.first() != "auto" && words.first() != "span" && gridName.matches(value.cssTrim())) {
        return CssGridLine(name = value.cssTrim())
    }
    if (words == listOf("auto")) return CssGridLine()
    if (words == listOf("span")) return CssGridLine(1, true)
    val span = words.size == 2 && "span" in words
    val number = (if (span) words.singleOrNull { it != "span" } else words.singleOrNull())?.toIntOrNull() ?: return null
    if (number == 0 || number !in -GRID_TRACK_LIMIT..GRID_TRACK_LIMIT || span && number < 1) return null
    return CssGridLine(number, span)
}

internal fun gridPlacement(name: String, value: String, important: Boolean, keyword: CssKeyword?): List<CssDeclaration> {
    val keys = when (name) {
        "grid-column" -> listOf(GridColumnStart, GridColumnEnd)
        "grid-row" -> listOf(GridRowStart, GridRowEnd)
        else -> listOf(GridRowStart, GridColumnStart, GridRowEnd, GridColumnEnd)
    }
    val parts = value.cssSplit("/")
    if (parts.size > keys.size) return emptyList()
    val lines = parts.map { cssGridLine(it) ?: return emptyList() }
    return keys.mapIndexed { i, property ->
        val fallback = if (i == 3) lines.getOrNull(1) ?: lines.first() else lines.first()
        val line = keyword ?: lines.getOrNull(i) ?: fallback.takeIf { it.name != null } ?: CssGridLine()
        CssDeclaration(property, line, important)
    }
}

private fun String.gridLength() = cssMeasure(this)?.takeIf { it.value >= 0f }

private fun gridTrack(raw: String): CssGridTrack? {
    if (raw == "auto") return CssGridTrack()
    if (raw.endsWith("fr")) {
        val factor = raw.dropLast(2).toFloatOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return null
        return CssGridTrack(fraction = factor)
    }
    if (raw.startsWith("minmax(") && raw.endsWith(')')) {
        val pair = raw.substring(7, raw.lastIndex).cssSplit(",").map { it.cssTrim() }
        if (pair.size != 2 || pair[1].startsWith("minmax(")) return null
        val min = if (pair[0] == "auto") null else pair[0].gridLength() ?: return null
        return gridTrack(pair[1])?.copy(min = min)
    }
    val size = raw.gridLength() ?: return null
    return CssGridTrack(size, size)
}

internal fun cssGridTemplate(value: String, implicit: Boolean = false): CssGridTemplate? {
    if (value == "none" && !implicit) return CssGridTemplate()
    val tracks = mutableListOf<CssGridTrack>()
    var range = IntRange.EMPTY
    var fit = false
    for (part in value.cssWords()) {
        if (tracks.size >= GRID_TRACK_LIMIT) return null
        if (!implicit && part.startsWith("repeat(") && part.endsWith(')')) {
            val args = part.substring(7, part.lastIndex).cssSplit(",")
            if (args.size != 2) return null
            val pattern = args[1].cssWords().map { gridTrack(it) ?: return null }
            if (pattern.isEmpty()) return null
            val count = when (val amount = args[0].cssTrim()) {
                "auto-fit", "auto-fill" -> {
                    if (!range.isEmpty() || pattern.any { it.min == null && it.max == null }) return null
                    fit = amount == "auto-fit"
                    range = tracks.size until tracks.size + pattern.size
                    1
                }
                else -> amount.toIntOrNull() ?: return null
            }
            if (count !in 1..(GRID_TRACK_LIMIT - tracks.size) / pattern.size) return null
            repeat(count) { tracks.addAll(pattern) }
        } else tracks += gridTrack(part) ?: return null
    }
    if (tracks.isEmpty() || !range.isEmpty() && tracks.any { it.min == null && it.max == null }) return null
    return CssGridTemplate(tracks, range, fit)
}

private val gridName = Regex("-?[_a-zA-Z\u0080-\uFFFF][_a-zA-Z0-9\u0080-\uFFFF-]*")
internal data class CssGridArea(val columns: IntRange, val rows: IntRange)
internal data class CssGridAreas(
    val columns: Int = 0, val rows: Int = 0, val names: Map<String, CssGridArea> = emptyMap(),
)

private fun String.quotedRow() = length >= 2 && (first() == '"' || first() == '\'') && last() == first()

/** 同名区域必须填满一个矩形，凹形或断开的声明整体无效。 */
internal fun cssGridAreas(value: String): CssGridAreas? {
    if (value.equals("none", ignoreCase = true)) return CssGridAreas()
    val rows = value.cssWords()
    if (rows.size !in 1..GRID_TRACK_LIMIT) return null
    val names = mutableMapOf<String, CssGridArea>()
    var columns = 0
    var occupied = 0
    for ((y, row) in rows.withIndex()) {
        if (!row.quotedRow()) return null
        val cells = row.substring(1, row.lastIndex).cssWords()
        if (y == 0) columns = cells.size
        if (columns !in 1..GRID_TRACK_LIMIT || cells.size != columns) return null
        for ((x, name) in cells.withIndex()) {
            if (name.all { it == '.' }) continue
            if (!gridName.matches(name)) return null
            val old = names[name]
            val left = minOf(old?.columns?.first ?: x, x)
            val right = maxOf(old?.columns?.last ?: x, x)
            names[name] = CssGridArea(left..right, (old?.rows?.first ?: y)..y)
            occupied++
        }
    }
    val covered = names.values.sumOf { it.columns.count().toLong() * it.rows.count() }
    return if (covered == occupied.toLong()) CssGridAreas(columns, rows.size, names) else null
}

internal fun gridShorthand(name: String, value: String, important: Boolean, keyword: CssKeyword?): List<CssDeclaration> {
    val properties = mutableListOf(GridTemplateRows, GridTemplateColumns, GridTemplateAreas)
    if (name == "grid") properties.addAll(listOf(GridAutoRows, GridAutoColumns, GridAutoFlow))
    if (keyword != null || value.equals("none", true)) {
        return properties.map { CssDeclaration(it, keyword ?: CssKeyword.Initial, important) }
    }
    val axes = value.cssSplit("/").map { it.cssTrim() }
    if (axes.size !in 1..2) return emptyList()
    val parts = axes.first().cssWords()
    val areas = parts.filter { it.quotedRow() }
    val rows = if (areas.isEmpty()) {
        if (axes.size != 2) return emptyList()
        axes.first()
    } else {
        val sizes = mutableListOf<String>()
        var i = 0
        while (i < parts.size) {
            if (!parts[i++].quotedRow()) return emptyList()
            sizes += if (i < parts.size && !parts[i].quotedRow()) parts[i++] else "auto"
        }
        sizes.joinToString(" ")
    }
    val values = listOf(
        cssGridTemplate(rows.lowercase()) ?: return emptyList(),
        cssGridTemplate(axes.getOrElse(1) { "none" }.lowercase()) ?: return emptyList(),
        if (areas.isEmpty()) CssGridAreas() else cssGridAreas(areas.joinToString(" ")) ?: return emptyList(),
    )
    return properties.mapIndexed { i, key -> CssDeclaration(key, values.getOrElse(i) { CssKeyword.Initial }, important) }
}
