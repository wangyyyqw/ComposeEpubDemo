package dev.composeepub.demo.css

internal const val CSS_SPACE = " \t\n\r\u000C"

internal fun String.cssTrim(): String = trim { it in CSS_SPACE }

internal fun String.cssSplit(delimiters: String, checkCancellation: () -> Unit = {}): List<String> = buildList {
    val cursor = CssCursor(this@cssSplit, checkCancellation)
    while (true) {
        add(cursor.readTo(delimiters))
        if (cursor.take() == null) break
    }
}

internal fun String.cssWords(checkCancellation: () -> Unit = {}): List<String> = buildList {
    val cursor = CssCursor(this@cssWords, checkCancellation)
    while (true) {
        cursor.skipSpace()
        if (cursor.next == null) break
        add(cursor.readTo(CSS_SPACE))
    }
}

/** 按 CSS 的引号、转义和分组查找顶层分隔符，供规则、声明及选择器共用。 */
internal class CssCursor(val text: String, val checkCancellation: () -> Unit = {}) {
    constructor(text: String, start: Int, checkCancellation: () -> Unit) : this(text, checkCancellation) {
        position = start
    }

    var position = 0
        private set
    val next: Char? get() = text.getOrNull(position)
    val remainder: String get() = text.substring(position)

    fun take(): Char? = next?.also { position++ }

    fun skipSpace(): Boolean {
        val start = position
        while (next?.let { it in CSS_SPACE } == true) {
            checkCancellation()
            position++
        }
        checkCancellation()
        return position != start
    }

    fun readTo(delimiters: String): String {
        val start = position
        var closers: ArrayDeque<Char>? = null
        while (true) {
            checkCancellation()
            val char = next ?: break
            if (closers.isNullOrEmpty() && char in delimiters) break
            when (char) {
                '\\' -> escape()
                '\'', '"' -> string()
                '(', '[', '{' -> {
                    if (closers == null) closers = ArrayDeque()
                    closers.addLast(when (char) {
                        '(' -> ')'
                        '[' -> ']'
                        else -> '}'
                    })
                    position++
                }
                else -> {
                    if (closers != null && closers.lastOrNull() == char) closers.removeLast()
                    position++
                }
            }
        }
        return text.substring(start, position)
    }

    fun group(open: Char, close: Char): String? {
        if (next != open) return null
        position++
        val content = readTo(close.toString())
        return if (take() == close) content else null
    }

    fun identifier(): String? {
        val start = next ?: return null
        if (start != '-' && start != '\\' && !start.isCssNameStart()) return null
        return buildString {
            while (true) {
                checkCancellation()
                val char = next ?: break
                when {
                    char == '\\' -> append(escape())
                    char.isCssNameStart() || char in '0'..'9' || char == '-' -> append(take())
                    else -> break
                }
            }
        }
    }

    fun string(): String? {
        val quote = next ?: return null
        if (quote != '\'' && quote != '"') return null
        position++
        val value = StringBuilder()
        while (true) {
            checkCancellation()
            when (val char = next) {
                null, '\n', '\r', '\u000C' -> return null
                quote -> {
                    position++
                    return value.toString()
                }
                '\\' -> value.append(escape())
                else -> {
                    value.append(char)
                    position++
                }
            }
        }
    }

    /** 读取已消费函数名之后的 url() 参数。 */
    fun urlArgument(): String? {
        val argument = CssCursor(group('(', ')')?.cssTrim() ?: return null, checkCancellation)
        if (argument.next == '\'' || argument.next == '"') {
            return argument.string()?.takeIf { argument.next == null }
        }
        return buildString {
            while (true) {
                checkCancellation()
                val char = argument.next ?: break
                when {
                    char in CSS_SPACE || char in "\"'()" || char < ' ' || char == '\u007f' -> return null
                    char == '\\' -> append(argument.escape())
                    else -> append(argument.take())
                }
            }
        }
    }

    private fun escape(): String {
        position++
        val first = take() ?: return "\uFFFD"
        val firstDigit = first.digitToIntOrNull(16)
        if (firstDigit == null) {
            if (first == '\r' && next == '\n') position++
            return if (first in "\r\n\u000C") "" else first.toString()
        }
        var code: Int = firstDigit
        for (index in 1..5) {
            val digit = next?.digitToIntOrNull(16) ?: break
            code = code * 16 + digit
            position++
        }
        val terminator = next
        if (terminator != null && terminator in CSS_SPACE) position++
        if (terminator == '\r' && next == '\n') position++
        return when (code) {
            in 1..0xD7FF, in 0xE000..0xFFFF -> code.toChar().toString()
            in 0x10000..0x10FFFF -> {
                val offset = code - 0x10000
                (0xD800 + (offset shr 10)).toChar().toString() + (0xDC00 + (offset and 0x3FF)).toChar()
            }
            else -> "\uFFFD"
        }
    }

    fun withoutComments(): String = buildString {
        while (true) {
            checkCancellation()
            val char = next ?: break
            val start = position
            when {
                char == '/' && text.getOrNull(position + 1) == '*' -> {
                    position += 2
                    while (position < text.length && !(next == '*' && text.getOrNull(position + 1) == '/')) {
                        checkCancellation()
                        position++
                    }
                    checkCancellation()
                    if (position == text.length) {
                        position = start
                        break
                    }
                    position += 2
                    continue
                }
                char == '\\' -> escape()
                char == '"' || char == '\'' -> string()
                else -> take()
            }
            appendRange(text, start, position)
        }
    }
}

private fun Char.isCssNameStart(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this == '_' || this >= '\u0080'
