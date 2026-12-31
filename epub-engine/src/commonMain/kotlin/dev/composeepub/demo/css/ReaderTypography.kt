package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.layout.isDuokanGallery
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.engine.EpubTextOverlay
import dev.composeepub.engine.ReaderTypography

internal data class ReaderTextPiece(val range: IntRange, val overlay: EpubTextOverlay?)

private class ResolvedOverlay(val start: DocumentPoint, val end: DocumentPoint, val style: EpubTextOverlay) {
    fun local(path: List<Int>, text: String): IntRange? {
        val from = start.offsetIn(path, text.length)
        val until = end.offsetIn(path, text.length)
        if (from >= until) return null
        // 不能在代理对或 CRLF 内部切开样式，否则同一原文字符会产生两次度量。
        fun boundary(i: Int): Int {
            if (i <= 0 || i >= text.length) return i
            val pair = text[i].isLowSurrogate() && text[i - 1].isHighSurrogate()
            return if (pair || text[i] == '\n' && text[i - 1] == '\r') i + 1 else i
        }
        return (boundary(from) until boundary(until)).takeUnless { it.isEmpty() }
    }
}

private fun DocumentPoint.offsetIn(path: List<Int>, length: Int): Int {
    for (i in 0 until minOf(path.size, sourcePath.size)) {
        if (sourcePath[i] != path[i]) return if (sourcePath[i] < path[i]) 0 else length
    }
    if (sourcePath.size != path.size) return if (sourcePath.size < path.size) 0 else length
    return (offset ?: 0).coerceIn(0, length)
}

private fun StyledText.project(overlays: List<ResolvedOverlay>): StyledText {
    val path = sourcePath ?: return this
    if (overlays.isEmpty()) return this
    val hits = overlays.mapNotNull { item -> item.local(path, text)?.let { ReaderTextPiece(it, item.style) } }
    if (hits.isEmpty()) return this
    val edges = mutableSetOf(0, text.length)
    for (piece in hits) {
        edges.add(piece.range.first)
        edges.add(piece.range.last + 1)
    }
    val pieces = edges.sorted().zipWithNext { start, end ->
        val matching = hits.mapNotNull { if (start in it.range) it.overlay else null }
        ReaderTextPiece(start until end, matching.reduceOrNull { earlier, later ->
            earlier.copy(
                fontSizeScale = later.fontSizeScale.takeUnless { it == 1f } ?: earlier.fontSizeScale,
                letterSpacingEm = later.letterSpacingEm ?: earlier.letterSpacingEm,
                fontWeight = later.fontWeight ?: earlier.fontWeight,
                italic = later.italic ?: earlier.italic,
                fontFamily = later.fontFamily ?: earlier.fontFamily,
            )
        })
    }
    return copy().also { it.pieces = pieces }
}

private val independentLayouts = setOf(CssDisplay.Table, CssDisplay.ListItem, CssDisplay.Flex, CssDisplay.Grid)

internal fun StyledChapter.withTypography(
    chapter: EpubChapter, settings: ReaderTypography, checkCancellation: () -> Unit,
): StyledChapter {
    val index = ChapterCfiIndex(chapter)
    val ranges = settings.overlays.mapNotNull { overlay ->
        checkCancellation()
        val start = index.resolve(overlay.startCfi) ?: return@mapNotNull null
        val end = index.resolve(overlay.endCfi, preferPrevious = true) ?: return@mapNotNull null
        ResolvedOverlay(start, end, overlay)
    }
    if (ranges.isEmpty() && settings.firstLineIndentEm == null && settings.letterSpacingEm == null) return this
    fun StyledElement.applyText(parentProse: Boolean, protected: Boolean): StyledElement {
        checkCancellation()
        if (style.display == CssDisplay.None || isRubyAnnotation) return this
        val keep = protected || style.float != CssFloat.None || style.position == CssPosition.Absolute ||
            style.position == CssPosition.Fixed || isDuokanGallery() || tag == "pre" ||
            style.display in independentLayouts
        if (keep && ranges.isEmpty()) return this
        val prose = !keep && (style.display == CssDisplay.Inline && parentProse ||
            style.display == CssDisplay.Block && isProseBlock(allowFrame = true, readingFlow = true))
        val spacing = settings.letterSpacingEm?.takeIf { prose }?.times(style.fontSize)
        val indent = settings.firstLineIndentEm?.takeIf { prose && tag == "p" }?.times(style.fontSize)
        val adjusted = if (spacing == null && indent == null) style else style.copy(
            letterSpacing = spacing ?: style.letterSpacing,
            textIndent = indent ?: style.textIndent,
            textIndentLength = indent?.let { CssLength(it) } ?: style.textIndentLength,
        )
        val nodes = children.map {
            when (it) {
                is StyledElement -> it.applyText(prose, keep)
                is StyledText -> it.project(ranges)
            }
        }
        if (style === adjusted && nodes.indices.all { nodes[it] === children[it] }) return this
        return copy(style = adjusted, children = nodes).also { it.excludedPointerPaths = excludedPointerPaths }
    }
    return copy(root = root.applyText(false, false))
}

internal fun CssStyle.overlaid(range: EpubTextOverlay): CssStyle {
    val size = fontSize * range.fontSizeScale
    return copy(
        fontSize = size, relativeFontSizePx = null,
        lineHeight = unitlessLineHeight?.let { (it * size).toFloat() } ?: lineHeight,
        fontWeight = range.fontWeight ?: fontWeight,
        italic = range.italic ?: italic,
        fontFamilies = range.fontFamily?.let { listOf(it.trim()) + fontFamilies } ?: fontFamilies,
        letterSpacing = range.letterSpacingEm?.times(size) ?: letterSpacing,
    )
}
