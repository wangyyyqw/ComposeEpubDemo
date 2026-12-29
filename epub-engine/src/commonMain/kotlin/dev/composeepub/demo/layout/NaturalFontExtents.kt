package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult

/** 实际塑形字体的自然范围，单位为布局像素；两侧向外为正，不含行距和整数取整。 */
internal data class NaturalFontExtents(val ascent: Float, val descent: Float, val shaped: Boolean = false)

/** 无法等价复现输入的字体、跨度或平台塑形时返回 null，继续使用原排版结果。 */
internal expect fun platformNaturalFontExtents(input: TextLayoutInput, familyProbe: Boolean = false): NaturalFontExtents?

/** 仅当实际字体和线位可确认时替换原生下划线，其他情况仍由段落绘制。 */
internal expect fun platformUnderlines(layout: TextLayoutResult, text: AnnotatedString): List<ReaderUnderline>

expect fun DrawScope.drawReaderDecoration(rect: Rect, color: Color, blend: BlendMode)

internal expect fun DrawScope.drawWhiteLinkLayer(paper: Rect, plainText: String?, content: DrawScope.() -> Unit): Boolean

/** 在桌面端和 iOS 串行访问测量和绘制共享的文字样式缓存。 */
internal expect inline fun <T> withTextStyleCache(block: () -> T): T
