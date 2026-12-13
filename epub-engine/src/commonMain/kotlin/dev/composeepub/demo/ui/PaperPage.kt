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
        // 作者背景按 CSS 像素解析整纸；局部缩放不改变 DrawScope.size，因此显式传入逻辑边界。
        val authorBounds = Rect(0f, 0f, size.width / density, size.height / density)
        scale(density, pivot = Offset.Zero) {
            drawAuthorPageBackground(
                page.authorPageBackground, page.authorPageGradient, page.authorPageBackgroundImage, page.authorPageOpacity,
                bounds = authorBounds,
            )
        }
        val fullPageBounds = Rect(
            -inset.x / density, -inset.y / density,
            (size.width - inset.x) / density, (size.height - inset.y) / density,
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
