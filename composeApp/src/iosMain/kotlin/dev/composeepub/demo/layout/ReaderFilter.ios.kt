package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Paint
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter

internal actual fun filterBlurPaint(sigma: Float): Paint = Paint().apply {
    val radius = sigma.coerceAtLeast(0f)
    asFrameworkPaint().imageFilter = ImageFilter.makeBlur(radius, radius, FilterTileMode.DECAL)
}
