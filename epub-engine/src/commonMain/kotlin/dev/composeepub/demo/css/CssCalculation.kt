package dev.composeepub.demo.css

/** 已绑定字体度量的长度计算；百分比到包含块尺寸已知后才求值。 */
class CssCalculation internal constructor(
    private val expression: CssCalcExpression,
    private val fontSize: Float,
    private val rootFontSize: Float,
    private val nonNegative: Boolean = false,
) {
    internal val hasPercent: Boolean get() = expression.hasPercent
    internal fun resolve(percentBase: Float): Float? = expression.evaluate(fontSize, rootFontSize, percentBase)
        ?.let { if (nonNegative) it.coerceAtLeast(0f) else it }
    internal fun nonNegative(): CssCalculation = CssCalculation(expression, fontSize, rootFontSize, true)
    override fun equals(other: Any?): Boolean = other is CssCalculation && expression == other.expression &&
        fontSize == other.fontSize && rootFontSize == other.rootFontSize && nonNegative == other.nonNegative
    override fun hashCode(): Int = 31 * (31 * (31 * expression.hashCode() + fontSize.hashCode()) + rootFontSize.hashCode()) + nonNegative.hashCode()
    override fun toString(): String = "CssCalculation($expression, $fontSize, $rootFontSize, $nonNegative)"
}

internal sealed interface CssCalcExpression {
    fun evaluate(font: Float, root: Float, percent: Float): Float?
    val hasPercent: Boolean
    // 长度的指数。乘除叠加量纲，加减要求一致，最终由属性决定是否接受无单位结果。
    val lengthPower: Int get() = 1

    data class Number(val amount: Float, val unit: String) : CssCalcExpression {
        override val hasPercent: Boolean get() = unit == "%"
        override val lengthPower: Int get() = if (unit.isEmpty()) 0 else 1
        override fun evaluate(font: Float, root: Float, percent: Float): Float? = when (unit) {
            "em" -> amount * font
            "rem" -> amount * root
            "ex" -> amount * font * .5f
            "%" -> if (percent == 0f) null else amount * percent / 100f
            else -> amount * when (unit) {
                "pt" -> 96f / 72f
                "pc" -> 16f
                "in" -> 96f
                "cm" -> 96f / 2.54f
                "mm" -> 96f / 25.4f
                else -> 1f
            }
        }?.takeIf(Float::isFinite)
    }

    data class Operation(val left: CssCalcExpression, val operator: Char, val right: CssCalcExpression) : CssCalcExpression {
        override val hasPercent: Boolean = left.hasPercent || right.hasPercent
        override val lengthPower: Int = when (operator) {
            '*' -> left.lengthPower + right.lengthPower
            '/' -> left.lengthPower - right.lengthPower
            else -> left.lengthPower
        }
        override fun evaluate(font: Float, root: Float, percent: Float): Float? {
            val first = left.evaluate(font, root, percent) ?: return null
            val second = right.evaluate(font, root, percent) ?: return null
            return when (operator) {
                '+' -> first + second
                '-' -> first - second
                '*' -> first * second
                else -> if (second == 0f) return null else first / second
            }.takeIf(Float::isFinite)
        }
    }
}

internal fun parseCssCalculation(source: String, checkCancellation: () -> Unit = {}): CssCalcExpression? {
    if (!source.startsWith("calc(") || !source.endsWith(')')) return null
    return CssCalcParser(source.substring(5, source.lastIndex), checkCancellation).parse()
}

private val CALC_NUMBER = Regex("""([+-]?(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)(?:e[+-]?[0-9]+)?)(px|pt|pc|in|cm|mm|em|rem|ex|%)?""")
private val CONTEXT_LENGTH_NUMBER = Regex("-?(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+)(?:em|rem|ex)\\b", RegexOption.IGNORE_CASE)

/** 背景的百分比在实际绘制框确定后求值；其余调用沿用零基准。 */
internal fun resolveCssLengthTokens(
    source: String, font: Float, rootFont: Float, checkCancellation: () -> Unit, deferPercentage: Boolean,
): String = buildString {
    val cursor = CssCursor(source, checkCancellation)
    // 半径的负计算值要在使用时钳到零，不能提前变成语法无效的负长度字面量。
    val preserveCalc = deferPercentage && ('%' in source || source.contains("radial-gradient(", ignoreCase = true))
    while (cursor.next != null) {
        checkCancellation()
        val start = cursor.position
        if (cursor.next == '\'' || cursor.next == '"') {
            cursor.string()
            append(source, start, cursor.position)
            continue
        }
        val relative = CONTEXT_LENGTH_NUMBER.matchAt(source, cursor.position)
        if (relative != null) {
            repeat(relative.value.length) { cursor.take() }
            val value = cssMeasure(relative.value.lowercase())?.length(font, rootFont)?.value
            append(value?.let { "${it}px" } ?: relative.value)
            continue
        }
        val identifier = cursor.identifier()
        if (identifier != null) {
            when {
                identifier.equals("url", true) && cursor.next == '(' -> cursor.group('(', ')')
                !preserveCalc && identifier.equals("calc", true) && cursor.next == '(' -> {
                    val inner = cursor.group('(', ')')
                    val expression = inner?.let { parseCssCalculation("calc(${it.lowercase()})", checkCancellation) }
                    val result = expression?.evaluate(font, rootFont, 0f)
                    when {
                        result == null -> append("invalid-calc")
                        expression.lengthPower == 1 -> append(result).append("px")
                        expression.lengthPower == 0 -> append(result)
                        else -> append("invalid-calc")
                    }
                    continue
                }
            }
            append(source, start, cursor.position)
            continue
        }
        append(cursor.take())
    }
}

private class CssCalcParser(private val source: String, private val checkCancellation: () -> Unit) {
    private var position = 0

    fun parse(): CssCalcExpression? = expression()?.takeIf { space(); position == source.length }

    private fun expression(): CssCalcExpression? {
        var left = term() ?: return null
        while (true) {
            space()
            val operator = source.getOrNull(position)?.takeIf { it == '+' || it == '-' } ?: return left
            val next = source.getOrNull(position + 1) ?: return null
            if (source[position - 1] !in CSS_SPACE || next !in CSS_SPACE) return null
            position++
            val right = term() ?: return null
            if (left.lengthPower != right.lengthPower) return null
            left = CssCalcExpression.Operation(left, operator, right)
        }
    }

    private fun term(): CssCalcExpression? {
        var left = factor() ?: return null
        while (true) {
            space()
            val operator = source.getOrNull(position)?.takeIf { it == '*' || it == '/' } ?: return left
            position++
            left = CssCalcExpression.Operation(left, operator, factor() ?: return null)
        }
    }

    private fun factor(): CssCalcExpression? {
        space()
        val nested = source.startsWith("calc(", position)
        if (nested || source.getOrNull(position) == '(') {
            position += if (nested) 5 else 1
            val result = expression() ?: return null
            space()
            if (source.getOrNull(position++) != ')') return null
            return result
        }
        val number = CALC_NUMBER.matchAt(source, position) ?: return null
        position = number.range.last + 1
        val amount = number.groupValues[1].toFloatOrNull()?.takeIf(Float::isFinite) ?: return null
        return CssCalcExpression.Number(amount, number.groupValues[2])
    }

    private fun space() {
        checkCancellation()
        while (source.getOrNull(position)?.let { it in CSS_SPACE } == true) {
            checkCancellation()
            position++
        }
    }
}
