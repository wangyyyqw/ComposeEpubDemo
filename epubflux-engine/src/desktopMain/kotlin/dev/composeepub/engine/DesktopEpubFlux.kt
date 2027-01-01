package dev.composeepub.engine

import androidx.compose.ui.graphics.toComposeImageBitmap
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import dev.composeepub.demo.ui.sampleDesktopFullPage
import okio.Path
import org.jetbrains.skia.Image

/** 使用平台字体和书内字体，不需要应用字体目录。 */
fun desktopEpubFlux(imageCache: Path): EpubFlux = EpubFlux(
    desktopReaderFontPlatform(), imageCache,
    decodeImage = { bytes ->
        try { Image.makeFromEncoded(bytes).toComposeImageBitmap() } catch (_: Exception) { null }
    },
    sampleFullPage = ::sampleDesktopFullPage,
)
