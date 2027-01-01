package dev.epubflux.engine

import androidx.compose.ui.graphics.decodeToImageBitmap
import dev.epubflux.ui.iosFonts
import okio.Path

/** 使用 iOS 字体解析器，缓存目录由宿主选定。 */
fun iosEpubFlux(imageCache: Path): EpubFlux = EpubFlux(
    iosFonts, imageCache,
    decodeImage = { bytes ->
        try { bytes.decodeToImageBitmap() } catch (_: Exception) { null }
    },
)
