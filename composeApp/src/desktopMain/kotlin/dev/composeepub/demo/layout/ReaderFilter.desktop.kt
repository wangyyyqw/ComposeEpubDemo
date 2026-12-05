package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter

private fun blurPaint(sigma: Float): Paint = Paint().apply {
    val radius = sigma.coerceAtLeast(0f)
    asFrameworkPaint().imageFilter = ImageFilter.makeBlur(radius, radius, FilterTileMode.DECAL)
}

internal actual fun drawBlurFilterLayer(
    scope: DrawScope,
    bounds: Rect,
    sigma: Float,
    body: DrawScope.() -> Unit,
) {
    scope.drawIntoCanvas { it.saveLayer(bounds, blurPaint(sigma)) }
    try {
        body(scope)
    } finally {
        scope.drawIntoCanvas { it.restore() }
    }
}
