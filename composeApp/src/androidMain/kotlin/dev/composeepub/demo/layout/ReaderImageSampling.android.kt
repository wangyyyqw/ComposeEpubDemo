package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope

internal actual fun DrawScope.drawSampledImage(bitmap: ImageBitmap, rect: Rect): Boolean = false
