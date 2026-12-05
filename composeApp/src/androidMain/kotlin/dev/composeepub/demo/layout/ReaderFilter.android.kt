package dev.composeepub.demo.layout

import android.graphics.BlurMaskFilter
import androidx.compose.ui.graphics.Paint

/** Android Canvas Paint 没有图像模糊，使用 mask blur 近似 CSS blur。 */
internal actual fun filterBlurPaint(sigma: Float): Paint = Paint().apply {
    asFrameworkPaint().maskFilter = BlurMaskFilter(sigma.coerceAtLeast(0f), BlurMaskFilter.Blur.NORMAL)
}
