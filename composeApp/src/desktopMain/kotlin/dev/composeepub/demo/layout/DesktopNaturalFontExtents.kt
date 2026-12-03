package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextLayoutInput

// 桌面光标范围已经保留 Skia 的小数字体度量。
internal actual fun platformNaturalFontExtents(input: TextLayoutInput): NaturalFontExtents? = null
