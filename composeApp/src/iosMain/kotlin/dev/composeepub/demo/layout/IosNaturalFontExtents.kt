package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult

// iOS 继续使用同一 TextLayoutResult 的原生自然范围。
internal actual fun platformNaturalFontExtents(input: TextLayoutInput): NaturalFontExtents? = null

internal actual fun platformUnderline(layout: TextLayoutResult, text: AnnotatedString): ReaderUnderline? = null
