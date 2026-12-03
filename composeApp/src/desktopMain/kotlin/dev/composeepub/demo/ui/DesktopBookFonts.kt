package dev.composeepub.demo.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font

private val desktopFonts = ReaderFontPlatform(::createFontFamilyResolver) { it.inMemory(::Font) }

@Composable
internal actual fun rememberReaderFontPlatform(): ReaderFontPlatform = desktopFonts
