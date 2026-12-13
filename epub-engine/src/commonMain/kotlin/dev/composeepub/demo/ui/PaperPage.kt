package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import dev.composeepub.demo.layout.ReaderPagePaint
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.drawAuthorPageBackground
import dev.composeepub.demo.layout.drawReaderPage

fun DrawScope.drawPaperPage(page: ReaderPage, shift: Float, inset: Offset, paint: ReaderPagePaint, highlights: List<Rect> = emptyList()) {
    // 整纸底色先合成一次；真实 body 背景也覆盖正文边距，用户配色不伪装成作者背景。
    translate(shift) {
        drawRect(paint.palette.background)
        val bounds = paint.paperBounds ?: Rect(Offset.Zero, size)
        // 普通页沿用安全区内的作者背景和整页图尺寸，翻页位移作用于整张纸。
        val authorBounds = Rect(0f, 0f, bounds.width / density, bounds.height / density)
        translate(bounds.left, bounds.top) {
            scale(density, pivot = Offset.Zero) {
                drawAuthorPageBackground(
                    page.authorPageBackground, page.authorPageGradient, page.authorPageBackgroundImage, page.authorPageOpacity,
                    bounds = authorBounds,
                )
            }
        }
        val fullPageBounds = Rect(
            (bounds.left - inset.x) / density, (bounds.top - inset.y) / density,
            (bounds.right - inset.x) / density, (bounds.bottom - inset.y) / density,
        )
        translate(inset.x, inset.y) {
            // 分页使用密度 1 的逻辑像素；仅整页图可出血至整纸，普通内容和高亮保留视口裁剪。
            scale(density, pivot = Offset.Zero) {
                drawReaderPage(page, paint, paintAuthorBackground = false, fullPageBounds = fullPageBounds)
                clipRect(right = page.viewportWidth.toFloat(), bottom = page.viewportHeight.toFloat()) {
                    for (rect in highlights) drawRect(Color(0xFFFFC107).copy(alpha = 0.35f), rect.topLeft, rect.size)
                }
            }
        }
    }
}
