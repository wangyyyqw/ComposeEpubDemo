package dev.composeepub.demo.css

import androidx.compose.ui.unit.IntSize

/** 视口长度以正文为基准。用 CSS 游标跳过长资源和引号，避免按字符递归匹配内嵌图片。 */
internal class CssViewport(val size: IntSize, val dark: Boolean = false) {
    fun resolve(text: String, checkCancellation: () -> Unit = {}): String {
        var match = viewportUnit.find(text) ?: return text
        val cursor = CssCursor(text, checkCancellation)
        return buildString {
            var start = 0
            while (true) {
                checkCancellation()
                val pos = cursor.position
                when {
                    cursor.next == '"' || cursor.next == '\'' -> cursor.string()
                    text.startsWith("/*", pos) -> {
                        val end = text.indexOf("*/", pos + 2)
                        if (end < 0) break
                        repeat(end + 2 - pos) { cursor.take() }
                    }
                    text.startsWith("url(", pos, ignoreCase = true) -> {
                        repeat(3) { cursor.take() }
                        cursor.group('(', ')')
                    }
                    pos > match.range.first -> match = viewportUnit.find(text, pos) ?: break
                    pos == match.range.first -> {
                        appendRange(text, start, pos)
                        append(match.groupValues[1].toFloat() / 100f * base(match.groupValues[2])).append("px")
                        repeat(match.value.length) { cursor.take() }
                        start = cursor.position
                        match = viewportUnit.find(text, start) ?: break
                    }
                    else -> cursor.take()
                }
            }
            appendRange(text, start, text.length)
        }
    }

    // 阅读纸面没有浏览器工具栏，大小视口与动态视口均使用本次实测尺寸。
    private fun base(unit: String) = when (unit.lowercase().dropWhile { it != 'v' }) {
        "vw" -> size.width
        "vh" -> size.height
        "vmin" -> minOf(size.width, size.height)
        else -> maxOf(size.width, size.height)
    }
}

internal val viewportUnit = Regex(
    """(?i)(?<![\w.-])([-+]?(?:\d+(?:\.\d+)?|\.\d+))([sld]?v(?:min|max|h|w))\b""",
)
