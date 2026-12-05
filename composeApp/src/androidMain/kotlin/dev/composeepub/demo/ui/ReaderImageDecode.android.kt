package dev.composeepub.demo.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.roundToInt

/** 目标来自封页显示盒；先原生采样，再收敛到精确宽度，兼容 minSdk 24。 */
internal fun decodeReaderImageAtWidth(bytes: ByteArray, targetWidthPx: Int): ImageBitmap? {
    if (bytes.isEmpty() || targetWidthPx <= 0) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true; inScaled = false }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val width = targetWidthPx.coerceAtMost(bounds.outWidth)
    val height = (bounds.outHeight.toDouble() * width / bounds.outWidth).roundToInt().coerceIn(1, bounds.outHeight)
    var sample = 1
    while (bounds.outWidth / sample / 2 >= width && bounds.outHeight / sample / 2 >= height) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample; inScaled = false }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
    var result: Bitmap? = null
    try {
        val output = if (decoded.width == width && decoded.height == height) decoded
            else Bitmap.createScaledBitmap(decoded, width, height, true)
        result = output
        return output.asImageBitmap()
    } finally {
        // 仅回收私有中间图；返回的图片及页面持有的图片绝不在此回收。
        if (result !== decoded) decoded.recycle()
    }
}
