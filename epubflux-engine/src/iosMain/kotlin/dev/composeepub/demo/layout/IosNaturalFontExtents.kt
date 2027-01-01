package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import platform.Foundation.NSRecursiveLock

// iOS 继续使用同一 TextLayoutResult 的原生自然范围。
internal actual fun platformNaturalFontExtents(input: TextLayoutInput, familyProbe: Boolean): NaturalFontExtents? = null

internal actual fun platformUnderlines(layout: TextLayoutResult, text: AnnotatedString): List<ReaderUnderline> = emptyList()

actual fun DrawScope.drawReaderDecoration(rect: Rect, color: Color, blend: BlendMode) {
    drawRect(color, rect.topLeft, rect.size, blendMode = blend)
}

internal actual fun DrawScope.drawWhiteLinkLayer(paper: Rect, plainText: String?, content: DrawScope.() -> Unit): Boolean = false

internal actual fun DrawScope.drawReaderSolidRect(rect: Rect, color: Color, blend: BlendMode, strokeWidth: Float): Boolean = false

internal actual fun DrawScope.drawReaderSolidLine(start: Offset, end: Offset, color: Color, width: Float): Boolean = false

// Compose 1.9.3 的原生段落构建与重绘会修改同一份文字样式缓存。
private val textStyleMonitor = NSRecursiveLock()

internal actual inline fun <T> withTextStyleCache(block: () -> T): T {
    textStyleMonitor.lock()
    return try {
        block()
    } finally {
        textStyleMonitor.unlock()
    }
}

// Skia 段落接收设备像素的标准差，CSS 模糊半径是标准差的两倍。
internal actual fun textShadowBlur(radius: Float, density: Float): Float = radius * density * .5f
