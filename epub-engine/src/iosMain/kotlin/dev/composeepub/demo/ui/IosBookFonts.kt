package dev.composeepub.demo.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font

internal val iosFonts = ReaderFontPlatform(::createFontFamilyResolver) { it.inMemory(::Font) }

@Composable
actual fun rememberReaderFontPlatform(useBundledFonts: Boolean): ReaderFontPlatform = iosFonts
