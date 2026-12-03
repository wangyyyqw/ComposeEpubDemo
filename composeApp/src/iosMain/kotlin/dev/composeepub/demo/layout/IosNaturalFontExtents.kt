package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextLayoutInput

// iOS 继续使用同一 TextLayoutResult 的原生自然范围。
internal actual fun platformNaturalFontExtents(input: TextLayoutInput): NaturalFontExtents? = null
