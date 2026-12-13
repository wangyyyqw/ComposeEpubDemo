package dev.composeepub.demo.ui

import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.createFontFamilyResolver
import java.io.File

@Composable
actual fun rememberReaderFontPlatform(useBundledFonts: Boolean): ReaderFontPlatform {
    val context = LocalContext.current.applicationContext
    return remember(context, useBundledFonts) { androidReaderFontPlatform(context, useBundledFonts) }
}

internal fun androidReaderFontPlatform(context: Context, useBundledFonts: Boolean = false): ReaderFontPlatform = ReaderFontPlatform(
    { createFontFamilyResolver(context) },
    if (Build.VERSION.SDK_INT >= 29) androidBookFontChainBuilder(context) else null,
    if (useBundledFonts) applicationFontSupply(context.assets.open("reader-fonts/manifest.tsv").bufferedReader().use { it.readText() }) { path ->
        context.assets.open("reader-fonts/$path").use { it.readBytes() }
    }.also { it.assetsPool = AssetFontPool() } else null,
) { request ->
    val path = request.assetPath
    if (path != null) {
        val asset = "reader-fonts/$path"
        val font = if (Build.VERSION.SDK_INT >= 29) AndroidBookFont(context.assets, asset, request)
        else Font(asset, context.assets, request.weight, request.style, request.variations)
        LoadedBookFont(font) {}
    } else cacheBookFont(context.cacheDir, request.bytes) { file ->
        if (Build.VERSION.SDK_INT >= 29) AndroidBookFont(file, request) else {
            Font(file, request.weight, request.style, request.variations)
        }
    }
}

internal fun cacheBookFont(cacheDir: File, bytes: ByteArray, createFont: (File) -> Font): LoadedBookFont {
    val file = File.createTempFile("reader-font-", ".sfnt", cacheDir)
    try {
        file.writeBytes(bytes)
        return LoadedBookFont(createFont(file)) { file.delete() }
    } catch (error: Exception) {
        file.delete()
        throw error
    }
}
