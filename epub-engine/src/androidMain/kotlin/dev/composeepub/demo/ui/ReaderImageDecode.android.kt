package dev.composeepub.demo.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize

internal actual fun usesNativeImageSampling(planner: ((ByteArray, Int?) -> ReaderImageDecodePlan?)?): Boolean =
    planner == ::planReaderImageDecode

/** 目标来自封页显示盒；先原生采样，再收敛到精确宽度，兼容 minSdk 24。 */
fun decodeReaderImageAtWidth(bytes: ByteArray, targetWidthPx: Int): ImageBitmap? {
    return planReaderImageDecode(bytes, targetWidthPx)?.decode(bytes)
}

/** 完整原字节只探测 bounds；像素分配由已核对、已预留的任务稍后执行。 */
fun planReaderImageDecode(bytes: ByteArray, targetWidthPx: Int?): ReaderImageDecodePlan? {
    if (bytes.isEmpty() || targetWidthPx != null && targetWidthPx <= 0) return null
    val bounds = readerBitmapOptions().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val request = readerImageDecodeRequest(IntSize(bounds.outWidth, bounds.outHeight), targetWidthPx, nativeSampling = true) ?: return null
    return object : ReaderImageDecodePlan {
        override val sourceSize = request.expectedSourceSize
        override val outputSize = request.outputSize
        override val peakEstimatedPixelBytes = request.peakEstimatedPixelBytes
        override fun decode(bytes: ByteArray): ImageBitmap? = decodeReaderImagePlan(bytes, request)
    }
}

private fun readerBitmapOptions() = BitmapFactory.Options().apply {
    inScaled = false
    inDensity = 0
    inTargetDensity = 0
    inBitmap = null
}

private fun decodeReaderImagePlan(bytes: ByteArray, request: ReaderImageDecodeRequest): ImageBitmap? {
    val options = readerBitmapOptions().apply { inSampleSize = request.sampleSize }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
    val width = request.outputSize.width
    val height = request.outputSize.height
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
