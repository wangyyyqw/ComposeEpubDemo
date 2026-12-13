package dev.composeepub.engine

import androidx.compose.ui.graphics.decodeToImageBitmap
import dev.composeepub.demo.ui.iosFonts
import okio.Path

/** 使用 iOS 字体解析器，缓存目录由宿主选定。 */
fun iosEpubEngine(imageCache: Path): EpubEngine = EpubEngine(
    iosFonts, imageCache,
    decodeImage = { bytes ->
        try { bytes.decodeToImageBitmap() } catch (_: Exception) { null }
    },
)
