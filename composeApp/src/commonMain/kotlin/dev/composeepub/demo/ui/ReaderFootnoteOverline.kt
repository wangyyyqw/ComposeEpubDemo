package dev.composeepub.demo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import dev.composeepub.demo.layout.drawReaderDecoration

internal const val ReaderFootnoteOverlineTag = "reader-footnote-solid-overline"
internal data class ReaderFootnoteOverline(val rect: Rect, val color: Color)

/** 复用正式Text的布局、语义及字体租约；平台只返回本次布局对应的不可变绘制数据。 */
@Composable
internal fun ReaderFootnoteStyledText(text: AnnotatedString) {
    val style = MaterialTheme.typography.bodyLarge
    val density = LocalDensity.current
    val resolver = LocalFontFamilyResolver.current
    var lines by remember(text, style, density, resolver) { mutableStateOf(emptyList<ReaderFootnoteOverline>()) }
    Text(text, Modifier.fillMaxWidth().drawWithContent {
        drawContent()
        lines.forEach { drawReaderDecoration(it.rect, it.color, BlendMode.SrcOver) }
    }, style = style, color = MaterialTheme.colorScheme.onSurface,
        onTextLayout = { lines = readerFootnoteOverlines(it) })
}

internal expect fun readerFootnoteOverlines(layout: TextLayoutResult): List<ReaderFootnoteOverline>
