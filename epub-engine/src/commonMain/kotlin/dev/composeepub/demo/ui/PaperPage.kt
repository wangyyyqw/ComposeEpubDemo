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
    translate(shift) { drawPaperContent(page, inset, paint, highlights, Color(0xFFFFC107).copy(alpha = 0.35f)) }
}

internal fun DrawScope.drawPaperContent(
    page: ReaderPage, inset: Offset, paint: ReaderPagePaint, highlights: List<Rect>, highlightColor: Color,
) {
    // 整纸底色先合成一次；作者根背景也覆盖正文边距。
    drawRect(paint.palette.background)
    val bounds = paint.paperBounds ?: Rect(Offset.Zero, size)
    // 作者页底与出血页使用整张纸；窗口适配图仍可限制在安全区内。
    val authorBounds = Rect(0f, 0f, bounds.width / density, bounds.height / density)
    val fullPageBounds = Rect(
        (bounds.left - inset.x) / density, (bounds.top - inset.y) / density,
        (bounds.right - inset.x) / density, (bounds.bottom - inset.y) / density,
    )
    val fixedPaperViewport = paint.fixedBackgroundViewport?.translate(-fullPageBounds.left, -fullPageBounds.top)
    // 横向负外边距以纸面为限，保留上下安全区和背景定位区域。
    val contentClip = if (page.hasImageMarginOverflow && paint.paperBounds != null)
        fullPageBounds.copy(left = -inset.x / density, right = (size.width - inset.x) / density)
    else fullPageBounds
    translate(bounds.left, bounds.top) {
        scale(density, pivot = Offset.Zero) {
            drawAuthorPageBackground(page, authorBounds, fixedPaperViewport)
        }
    }
    translate(inset.x, inset.y) {
        // 分页使用密度 1 的逻辑像素；出血按方向放开，普通内容和高亮保留视口裁剪。
        scale(density, pivot = Offset.Zero) {
            drawReaderPage(page, paint, paintAuthorBackground = false, fullPageBounds = contentClip)
            clipRect(right = page.viewportWidth.toFloat(), bottom = page.viewportHeight.toFloat()) {
                for (rect in highlights) drawRect(highlightColor, rect.topLeft, rect.size)
            }
        }
    }
}
