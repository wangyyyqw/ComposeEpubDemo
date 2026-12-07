package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderSourceMarkerKind
import kotlin.math.PI
import kotlin.math.cos

/** 接续翻页的一条安全裁剪带；bounds 保留该带实际覆盖的正文范围。 */
internal data class PageTurnContinuationPart(val clip: Rect, val bounds: Rect)

/** 正文行之间错峰接续的几何；复杂绘制效果保守使用整页单带。 */
internal data class PageTurnContinuationGeometry(
    val body: Rect,
    val parts: List<PageTurnContinuationPart>,
    val vertical: Boolean,
) {
    /** 将页面 CSS 坐标转换为当前 DrawScope 像素坐标，density 只在此处应用一次。 */
    fun progressFor(
        part: PageTurnContinuationPart,
        progress: Float,
        outgoing: Boolean,
        direction: Float,
    ): Float {
        val rank = (if (vertical) {
            val column = if (direction < 0f) {
                1f - ((if (outgoing) part.bounds.right else part.bounds.left) - body.left) / body.width
            } else {
                ((if (outgoing) part.bounds.left else part.bounds.right) - body.left) / body.width
            }
            (if (outgoing) 0f else 0.5f) + 0.5f * column.coerceIn(0f, 1f)
        } else {
            ((if (outgoing) part.bounds.top else part.bounds.bottom) - body.top) / body.height
        }).coerceIn(0f, 1f)

        val start = 0.02f + 0.18f * rank
        val local = ((progress.coerceIn(0f, 1f) - start) / 0.8f).coerceIn(0f, 1f)
        return ((1f - cos(local.toDouble() * PI).toFloat()) * 0.5f).coerceIn(0f, 1f)
    }

    companion object {
        fun resolve(
            page: ReaderPage?,
            size: Size,
            contentOrigin: Offset,
            density: Float,
        ): PageTurnContinuationGeometry {
            val sheet = Rect(0f, 0f, size.width, size.height)
            fun whole(body: Rect = sheet) = PageTurnContinuationGeometry(
                body = body,
                parts = listOf(PageTurnContinuationPart(sheet, body)),
                vertical = false,
            )

            if (page == null || size.width <= 0f || size.height <= 0f ||
                !size.width.isFinite() || !size.height.isFinite() ||
                !contentOrigin.x.isFinite() || !contentOrigin.y.isFinite() ||
                !density.isFinite() || density <= 0f || page.viewportWidth <= 0 || page.viewportHeight <= 0
            ) return whole()

            val body = Rect(
                contentOrigin.x,
                contentOrigin.y,
                contentOrigin.x + page.viewportWidth * density,
                contentOrigin.y + page.viewportHeight * density,
            )
            if (!body.left.isFinite() || !body.top.isFinite() ||
                !body.right.isFinite() || !body.bottom.isFinite() ||
                body.width <= 0f || body.height <= 0f
            ) return whole()

            fun wholePage() = whole(body)
            if (page.lines.isEmpty() || page.tableLines.isNotEmpty() ||
                page.images.isNotEmpty() || page.backgrounds.isNotEmpty() || page.borders.isNotEmpty() ||
                page.paintGroups.isNotEmpty() || page.rubies.isNotEmpty() || page.galleries.isNotEmpty() ||
                page.authorPageBackground != null || page.authorPageGradient != null ||
                page.authorPageBackgroundImage != null || page.authorPageOpacity != 1f
            ) return wholePage()

            val lines = page.lines
            if (lines.any {
                    it.paintGroupId != null || it.emphasisRuns.isNotEmpty() ||
                        it.verticalRubies.isNotEmpty() || !it.continuationSafe ||
                        it.sourceMarkers.any { marker -> marker.kind == ReaderSourceMarkerKind.Image }
                }) return wholePage()

            val vertical = lines.all { it.writingMode != CssWritingMode.HorizontalTb }
            if (!vertical && lines.any { it.writingMode != CssWritingMode.HorizontalTb }) return wholePage()

            val extent = if (vertical) size.width else size.height
            val bands = ArrayList<Band>(lines.size)
            for (line in lines) {
                val rect = if (vertical) line.rect else line.continuationBounds ?: return wholePage()
                if (!rect.left.isFinite() || !rect.top.isFinite() ||
                    !rect.right.isFinite() || !rect.bottom.isFinite() ||
                    rect.width <= 0f || rect.height <= 0f
                ) return wholePage()
                val start = if (vertical) contentOrigin.x + rect.left * density
                else contentOrigin.y + rect.top * density
                val end = if (vertical) contentOrigin.x + rect.right * density
                else contentOrigin.y + rect.bottom * density
                if (!start.isFinite() || !end.isFinite()) return wholePage()
                val clippedStart = start.coerceIn(0f, extent)
                val clippedEnd = end.coerceIn(0f, extent)
                if (clippedEnd > clippedStart) bands += Band(clippedStart, clippedEnd)
            }
            if (bands.isEmpty()) return wholePage()

            bands.sortBy(Band::start)
            val merged = ArrayList<Band>(bands.size)
            for (band in bands) {
                val previous = merged.lastOrNull()
                if (previous != null && band.start <= previous.end + ADJACENT_EPSILON) {
                    merged[merged.lastIndex] = Band(previous.start, maxOf(previous.end, band.end))
                } else {
                    merged += band
                }
            }

            val parts = ArrayList<PageTurnContinuationPart>(merged.size)
            var clipStart = 0f
            for (index in merged.indices) {
                val band = merged[index]
                val clipEnd = if (index == merged.lastIndex) extent else {
                    ((band.end + merged[index + 1].start) * 0.5f).coerceIn(clipStart, extent)
                }
                val clip = if (vertical) Rect(clipStart, 0f, clipEnd, size.height)
                else Rect(0f, clipStart, size.width, clipEnd)
                val bounds = if (vertical) Rect(band.start, body.top, band.end, body.bottom)
                else Rect(body.left, band.start, body.right, band.end)
                if (clip.width <= 0f || clip.height <= 0f ||
                    bounds.width <= 0f || bounds.height <= 0f ||
                    !bounds.left.isFinite() || !bounds.top.isFinite() ||
                    !bounds.right.isFinite() || !bounds.bottom.isFinite()
                ) return wholePage()
                parts += PageTurnContinuationPart(clip, bounds)
                clipStart = clipEnd
            }
            return PageTurnContinuationGeometry(body, parts, vertical)
        }

        private const val ADJACENT_EPSILON = 0.01f
    }
}

private data class Band(val start: Float, val end: Float)
