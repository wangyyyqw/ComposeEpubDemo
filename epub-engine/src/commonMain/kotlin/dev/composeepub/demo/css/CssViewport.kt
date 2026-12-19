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
                val numberStart = match.range.first + match.groupValues[1].length
                if (!cursor.advanceTo(numberStart)) break
                if (cursor.position == numberStart) {
                    appendRange(text, start, numberStart)
                    append(match.groupValues[2].toFloat() / 100f * base(match.groupValues[3])).append("px")
                    repeat(match.range.last + 1 - numberStart) { cursor.take() }
                    start = cursor.position
                }
                // 跳过字符串、注释或 URL 后，其闭合符可能正是下一个长度的左边界。
                match = viewportUnit.find(text, maxOf(cursor.position - 1, match.range.last + 1)) ?: break
            }
            appendRange(text, start, text.length)
        }
    }

    private fun CssCursor.advanceTo(target: Int): Boolean {
        while (position < target) {
            checkCancellation()
            when {
                next == '"' || next == '\'' -> string()
                text.startsWith("/*", position) -> {
                    val end = text.indexOf("*/", position + 2)
                    if (end < 0) return false
                    repeat(end + 2 - position) { take() }
                }
                text.startsWith("url(", position, ignoreCase = true) -> {
                    repeat(3) { take() }
                    group('(', ')')
                }
                else -> take()
            }
        }
        return true
    }

    // 阅读纸面没有浏览器工具栏，大小视口与动态视口均使用本次实测尺寸。
    private fun base(unit: String) = when (unit.lowercase().dropWhile { it != 'v' }) {
        "vw" -> size.width
        "vh" -> size.height
        "vmin" -> minOf(size.width, size.height)
        else -> maxOf(size.width, size.height)
    }
}

// 显式匹配左边界。Kotlin/Native 的负向后顾会在长样式表上反复扫描前缀。
internal val viewportUnit = Regex(
    """(?i)(^|[^\w.-])([-+]?(?:\d+(?:\.\d+)?|\.\d+))([sld]?v(?:min|max|h|w))\b""",
)
