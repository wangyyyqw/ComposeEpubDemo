package dev.composeepub.engine

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asImageBitmap
import dev.composeepub.demo.ui.androidReaderFontPlatform
import dev.composeepub.demo.ui.decodeReaderImageAtWidth
import dev.composeepub.demo.ui.planReaderImageDecode
import okio.Path
import okio.Path.Companion.toPath

/** 只保留应用上下文。默认将图片缓存放在应用缓存目录。 */
fun androidEpubEngine(
    context: Context,
    imageCache: Path = context.cacheDir.absolutePath.toPath() / "epub-images",
): EpubEngine = EpubEngine(
    androidReaderFontPlatform(context.applicationContext), imageCache,
    decodeImage = { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() },
    sampleImage = ::decodeReaderImageAtWidth,
    planImageDecode = ::planReaderImageDecode,
)
