package dev.composeepub.engine

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextDecoration
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderSourceAlias
import dev.composeepub.demo.layout.ReaderSourceMarker
import dev.composeepub.demo.layout.ReaderSourceRun
import dev.composeepub.demo.layout.ReaderVerticalGlyph
import dev.composeepub.demo.layout.ReaderVerticalRuby
import dev.composeepub.demo.layout.sourceBoundary

enum class EpubWritingMode { HorizontalTb, VerticalRl, VerticalLr }
enum class EpubMarkerKind { Image, HardBreak, InlineBox }

/** 一条正文行或竖排列。坐标相对正文页或滚动切片，偏移均为 UTF-16 半开区间。 */
class EpubLine internal constructor(private val line: ReaderLine) {
    val firstOffset: Int get() = line.firstOffset
    val endOffset: Int get() = line.endOffset
    val firstCfi: String? get() = line.firstCfi
    val endCfi: String? get() = line.endCfi
    val rect: Rect get() = line.rect
    val baseline: Float get() = line.baseline
    val hardBreak: Boolean get() = line.hardBreak
    val writingMode: EpubWritingMode = EpubWritingMode.valueOf(line.writingMode.name)
    /** CSS 声明的基础字族，实际绘制还可能使用字形回退。 */
    val baseFontFamilies: List<String>? = line.baseFontFamilies?.toList()
    val textLayout: TextLayoutResult get() = line.textLayout
    val layoutOrigin: Offset get() = line.layoutOrigin
    val layoutStart: Int get() = line.layoutStart
    val layoutEnd: Int get() = line.layoutEnd
    /** 行显示片段。排版插入的字符与原文可能不同，原文定位应使用来源映射。 */
    val text: String get() = line.originalDisplayText?.text
        ?: textLayout.layoutInput.text.text.substring(layoutStart, layoutEnd)
    val sourceRuns: List<EpubSourceRun> by lazy { line.sourceRuns.map(::EpubSourceRun) }
    val sourceMarkers: List<EpubSourceMarker> by lazy { line.sourceMarkers.map(::EpubSourceMarker) }
    val verticalGlyphs: List<EpubVerticalGlyph> by lazy { line.verticalGlyphs.map(::EpubVerticalGlyph) }
    val verticalRubies: List<EpubVerticalRuby> by lazy { line.verticalRubies.map(::EpubVerticalRuby) }
}

/** 段落测量区间、章内原文区间和 DOM 文本节点区间的对应关系。 */
class EpubSourceRun internal constructor(private val run: ReaderSourceRun) {
    val layoutStart: Int get() = run.layoutStart
    val layoutEnd: Int get() = run.layoutEnd
    val firstOffset: Int get() = run.firstOffset
    val endOffset: Int get() = run.endOffset
    val sourcePath: List<Int> = run.domPath.toList()
    val nodeStart: Int get() = run.domStart
    val nodeEnd: Int get() = run.domEnd
    val aliases: List<EpubSourceAlias> = run.aliases.map(::EpubSourceAlias)

    /** 将段落内的测量边界换算为章内偏移。展开字符的右端点可传 ceiling = true。 */
    fun sourceOffset(layoutOffset: Int, ceiling: Boolean = false): Int? =
        if (layoutOffset in layoutStart..layoutEnd) firstOffset + run.sourceBoundary(layoutOffset, ceiling) else null
}

/** 同一个折叠空格对应的其他原文片段。 */
class EpubSourceAlias internal constructor(alias: ReaderSourceAlias) {
    val layoutOffset: Int = alias.layoutOffset
    val sourcePath: List<Int> = alias.domPath.toList()
    val nodeStart: Int = alias.domStart
    val nodeEnd: Int = alias.domEnd
}

class EpubSourceMarker internal constructor(marker: ReaderSourceMarker) {
    val kind: EpubMarkerKind = EpubMarkerKind.valueOf(marker.kind.name)
    val layoutOffset: Int = marker.layoutOffset
    val firstOffset: Int = marker.firstOffset
    val endOffset: Int = marker.endOffset
    val sourcePath: List<Int>? = marker.domPath?.toList()
    val nodeStart: Int? = marker.domStart
    val nodeEnd: Int? = marker.domEnd
}

/** 竖排字形的占位格、绘制原点与局部变换。 */
class EpubVerticalGlyph internal constructor(glyph: ReaderVerticalGlyph) {
    val layoutStart: Int = glyph.layoutStart
    val layoutEnd: Int = glyph.layoutEnd
    val rect: Rect = glyph.rect
    val layout: TextLayoutResult = glyph.layout
    val origin: Offset = glyph.origin
    val rotationDegrees: Float = glyph.rotationDegrees
    val scale: Float = glyph.scale
    val combined: Boolean = glyph.combined
    val decoration: TextDecoration? = glyph.decoration
}

/** 基文区间属于正文段落，字形区间属于注音串。 */
class EpubVerticalRuby internal constructor(ruby: ReaderVerticalRuby) {
    val baseStart: Int = ruby.baseStart
    val baseEnd: Int = ruby.baseEnd
    val glyphs: List<EpubVerticalGlyph> = ruby.glyphs.map(::EpubVerticalGlyph)
}
