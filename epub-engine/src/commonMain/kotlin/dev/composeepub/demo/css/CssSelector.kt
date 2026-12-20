package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubText

internal data class CssSpecificity(
    val ids: Int = 0,
    val classes: Int = 0,
    val types: Int = 0,
) : Comparable<CssSpecificity> {
    override fun compareTo(other: CssSpecificity): Int = when {
        ids != other.ids -> ids.compareTo(other.ids)
        classes != other.classes -> classes.compareTo(other.classes)
        else -> types.compareTo(other.types)
    }

    operator fun plus(other: CssSpecificity) =
        CssSpecificity(ids + other.ids, classes + other.classes, types + other.types)
}

internal class CssElementContext(
    val element: EpubElement,
    val parent: CssElementContext? = null,
    val previous: CssElementContext? = null,
    val siblingCount: Int = 1,
    val isHovered: Boolean = false,
    val isSiblingMember: Boolean = true,
    val checkCancellation: () -> Unit = parent?.checkCancellation ?: {},
) {
    val siblingIndex: Int = (previous?.siblingIndex ?: 0) + 1
    val tag: String = element.tag.lowercase()
    val id: String? = element.attributes["id"]
    val classes: Set<String> = element.attributes["class"]?.cssClassSet().orEmpty()
    private var children: List<CssElementContext>? = null
    private var types: TypePositions? = null
    private var positions: MutableMap<List<CssSelector>, IntArray>? = null

    /** 前向查询按需建立元素兄弟链，不让文本与伪元素参与索引。 */
    fun selectorChildren(): List<CssElementContext> {
        children?.let { return it }
        val count = element.children.count { checkCancellation(); it is EpubElement }
        val result = ArrayList<CssElementContext>(count)
        for (child in element.children) {
            checkCancellation()
            if (child is EpubElement) result.add(CssElementContext(child, this, result.lastOrNull(), count))
        }
        children = result
        return result
    }

    // 同类序号由父元素持有。普通正文和独生子节点无需建立索引。
    private fun childTypes(count: Int): TypePositions =
        types ?: TypePositions(this, count).also { types = it }

    fun typeSiblingIndex(): Int =
        if (siblingCount == 1 || parent == null) 1 else parent.childTypes(siblingCount).indices[siblingIndex - 1]

    fun typeSiblingCount(): Int =
        if (siblingCount == 1 || parent == null) 1 else parent.childTypes(siblingCount).countOf(tag)

    /** 同一父元素只筛选一次。首项存匹配总数，其余项按原始元素序号保存筛选后的序号。 */
    fun filteredIndex(filter: List<CssSelector>, reverse: Boolean): Int {
        val owner = parent ?: return if (filter.any { it.matches(this) }) 1 else 0
        val cache = owner.positions ?: mutableMapOf<List<CssSelector>, IntArray>().also { owner.positions = it }
        val indices = cache.getOrPut(filter) {
            val siblings = owner.selectorChildren()
            val result = IntArray(siblings.size + 1)
            for (candidate in siblings) {
                checkCancellation()
                if (filter.any { it.matches(candidate) }) result[candidate.siblingIndex] = ++result[0]
            }
            result
        }
        val index = indices.getOrNull(siblingIndex) ?: 0
        return if (reverse && index != 0) indices[0] + 1 - index else index
    }
}

/** 只遍历原始子元素，不额外构造兄弟上下文。取消时丢弃未完成的统计。 */
private class TypePositions(owner: CssElementContext, count: Int) {
    private class Counter(var total: Int = 0)

    val indices = IntArray(count)
    private val counts = mutableMapOf<String, Counter>()

    fun countOf(tag: String): Int = counts.getValue(tag).total

    init {
        var index = 0
        for (child in owner.element.children) {
            owner.checkCancellation()
            if (child is EpubElement) {
                val counter = counts.getOrPut(child.tag.lowercase()) { Counter() }
                indices[index++] = ++counter.total
            }
        }
    }
}

internal data class CssSelector(
    val compounds: List<List<CssSelectorTest>>,
    val combinators: List<Char>,
    val specificity: CssSpecificity,
    /** ::first-line 只参与行内排版，不生成节点，故没有元素来源。 */
    val source: StyledElementSource?,
) {
    // 仅当前目标 compound 的限定用于区分局部组件和容器内正文基准。
    val locallyScoped: Boolean get() = compounds.last().any { it.locallyScoped }

    // 仅供注释精简树恢复冻结样式身份；不改变正文的规则匹配或缓存。
    val usesTreePosition: Boolean get() = combinators.any { it == '+' || it == '~' } ||
        compounds.any { tests -> tests.any { it.usesTreePosition } }

    // 仅最右侧复合选择器中的直接约束可用于排除规则，优先使用 ID，其次类名和标签。
    val candidate = compounds.last().maxByOrNull { if (it.candidateName == null) UNIVERSAL else it.specificity }
        ?.takeIf { it.candidateName != null }

    fun isRuleCandidate(element: CssElementContext): Boolean = candidate?.matches?.invoke(element) ?: true

    fun matches(element: CssElementContext): Boolean = matchesAt(compounds.lastIndex, element)

    private fun matchesAt(index: Int, element: CssElementContext): Boolean {
        if (!compounds[index].all { it.matches(element) }) return false
        if (index == 0) return true
        val left = index - 1
        return when (combinators[left]) {
            '>' -> element.parent?.let { matchesAt(left, it) } == true
            '+' -> element.previous?.let { matchesAt(left, it) } == true
            '~' -> generateSequence(element.previous) { it.previous }.any { matchesAt(left, it) }
            else -> generateSequence(element.parent) { it.parent }.any { matchesAt(left, it) }
        }
    }
}

internal class CssSelectorTest(
    val specificity: CssSpecificity,
    val locallyScoped: Boolean = true,
    val usesTreePosition: Boolean = false,
    val candidateName: String? = null,
    val matches: (CssElementContext) -> Boolean,
)

internal fun parseCssSelectors(source: String, checkCancellation: () -> Unit = {}): List<CssSelector>? =
    parseSelectorList(source, checkCancellation, insideHas = false)

private fun parseSelectorList(
    source: String, checkCancellation: () -> Unit, insideHas: Boolean, forgiving: Boolean = false,
): List<CssSelector>? = source.cssSplit(",", checkCancellation).mapNotNull {
    checkCancellation()
    val selector = CssSelectorParser(it, checkCancellation, insideHas).parse()
    if (forgiving) selector?.takeIf { it.source == StyledElementSource.Document } else selector ?: return null
}

private class CssSelectorParser(source: String, checkCancellation: () -> Unit, private val insideHas: Boolean) {
    private val cursor = CssCursor(source, checkCancellation)
    private var pseudoElement: StyledElementSource? = StyledElementSource.Document

    fun parse(): CssSelector? {
        val compounds = mutableListOf<List<CssSelectorTest>>()
        val combinators = mutableListOf<Char>()
        cursor.skipSpace()
        while (true) {
            cursor.checkCancellation()
            compounds.add(compound() ?: return null)
            val spaced = cursor.skipSpace()
            val next = cursor.next ?: break
            if (pseudoElement != StyledElementSource.Document) return null
            combinators.add(when (next) {
                '>', '+', '~' -> cursor.take() ?: return null
                else -> if (spaced) ' ' else return null
            })
            cursor.skipSpace()
        }
        val pseudoSpecificity = if (pseudoElement == StyledElementSource.Document) CssSpecificity() else TYPE
        val specificity = compounds.fold(pseudoSpecificity) { sum, tests ->
            cursor.checkCancellation()
            tests.fold(sum) { score, test -> cursor.checkCancellation(); score + test.specificity }
        }
        cursor.checkCancellation()
        return CssSelector(compounds, combinators, specificity, pseudoElement)
    }

    private fun compound(): List<CssSelectorTest>? {
        val tests = mutableListOf<CssSelectorTest>()
        val universal = cursor.next == '*'
        if (universal) cursor.take() else cursor.identifier()?.lowercase()?.let { tag ->
            tests.add(CssSelectorTest(TYPE, locallyScoped = false, candidateName = tag) { it.tag == tag })
        }
        while (pseudoElement == StyledElementSource.Document) {
            cursor.checkCancellation()
            val test = when (cursor.next) {
                '#' -> identifierTest(ID) { element, id -> element.id == id }
                '.' -> identifierTest(CLASS) { element, name -> name in element.classes }
                '[' -> cursor.group('[', ']')?.let { attributeTest(it, cursor.checkCancellation) }
                ':' -> pseudoTest()
                else -> break
            } ?: return null
            tests.add(test)
        }
        return tests.takeIf { universal || it.isNotEmpty() || pseudoElement != StyledElementSource.Document }
    }

    private fun identifierTest(
        specificity: CssSpecificity,
        matches: (CssElementContext, String) -> Boolean,
    ): CssSelectorTest? {
        cursor.take()
        val name = cursor.identifier() ?: return null
        return CssSelectorTest(specificity, candidateName = name) { matches(it, name) }
    }

    private fun pseudoTest(): CssSelectorTest? {
        cursor.take()
        val doubleColon = cursor.next == ':'
        if (doubleColon) cursor.take()
        val name = cursor.identifier()?.lowercase() ?: return null
        if (name == "first-line") {
            pseudoElement = null
            return CssSelectorTest(CssSpecificity()) { true }
        }
        val source = when (name) {
            "before" -> StyledElementSource.Before
            "after" -> StyledElementSource.After
            "first-letter" -> StyledElementSource.FirstLetter
            else -> null
        }
        if (source != null) {
            pseudoElement = source
            return CssSelectorTest(CssSpecificity()) { true }
        }
        if (doubleColon) return null
        return if (cursor.next == '(') {
            val arguments = cursor.group('(', ')') ?: return null
            functionalPseudo(name, arguments, cursor.checkCancellation, insideHas)
        } else simplePseudo(name)
    }
}

private val ID = CssSpecificity(ids = 1)
private val UNIVERSAL = CssSpecificity()
private val CLASS = CssSpecificity(classes = 1)
private val TYPE = CssSpecificity(types = 1)

private fun attributeTest(source: String, checkCancellation: () -> Unit): CssSelectorTest? {
    val cursor = CssCursor(source, checkCancellation)
    cursor.skipSpace()
    val name = cursor.identifier() ?: return null
    val key = if (cursor.next == '|' && cursor.remainder.getOrNull(1) != '=') {
        cursor.take()
        "$name:${cursor.identifier() ?: return null}"
    } else name
    cursor.skipSpace()
    if (cursor.next == null) return CssSelectorTest(CLASS) { key in it.element.attributes }
    val operator = cursor.take() ?: return null
    if (operator != '=' && (operator !in "~|^$*" || cursor.take() != '=')) return null
    cursor.skipSpace()
    val expected = cursor.string() ?: cursor.identifier() ?: return null
    cursor.skipSpace()
    val flag = cursor.identifier()?.lowercase()
    cursor.skipSpace()
    if (cursor.next != null || (flag != null && flag != "i" && flag != "s")) return null
    val needle = if (flag == "i") expected.asciiLowercase() else expected
    checkCancellation()
    return CssSelectorTest(CLASS) { element ->
        val value = element.element.attributes[key]
        value != null && matchCssAttribute(if (flag == "i") value.asciiLowercase() else value, operator, needle)
    }
}

private fun matchCssAttribute(value: String, operator: Char, expected: String): Boolean = when (operator) {
    '=' -> value == expected
    '|' -> value == expected || value.startsWith("$expected-")
    '~' -> value.hasCssToken(expected)
    '^' -> expected.isNotEmpty() && value.startsWith(expected)
    '$' -> expected.isNotEmpty() && value.endsWith(expected)
    else -> expected.isNotEmpty() && expected in value
}

private fun simplePseudo(name: String): CssSelectorTest? = when (name) {
    "root" -> CssSelectorTest(CLASS) { it.parent == null }
    "first-child" -> positionTest { it.siblingIndex == 1 }
    "last-child" -> positionTest { it.siblingIndex == it.siblingCount }
    "only-child" -> positionTest { it.siblingCount == 1 }
    "first-of-type" -> positionTest { it.typeSiblingIndex() == 1 }
    "last-of-type" -> positionTest { it.typeSiblingIndex() == it.typeSiblingCount() }
    "only-of-type" -> positionTest { it.typeSiblingCount() == 1 }
    "empty" -> CssSelectorTest(CLASS) { context ->
        context.element.children.all { it is EpubText && it.text.isEmpty() }
    }
    "link", "any-link" -> CssSelectorTest(CLASS) { (it.tag == "a" || it.tag == "area") && "href" in it.element.attributes }
    "hover" -> CssSelectorTest(CLASS) { it.isHovered }
    "active", "focus", "focus-visible", "focus-within", "visited", "target" -> CssSelectorTest(CLASS) { false }
    else -> null
}

private fun positionTest(matches: (CssElementContext) -> Boolean) =
    CssSelectorTest(CLASS, usesTreePosition = true) { it.isSiblingMember && matches(it) }

private fun functionalPseudo(
    name: String, arguments: String, checkCancellation: () -> Unit, insideHas: Boolean,
): CssSelectorTest? {
    checkCancellation()
    val test = when (name) {
        "is", "not", "where" -> selectorListTest(name, arguments, checkCancellation, insideHas)
        "lang" -> languageTest(arguments, checkCancellation)
        "has" -> if (insideHas) null else relativeTest(arguments, checkCancellation)
        "nth-child", "nth-last-child", "nth-of-type", "nth-last-of-type" ->
            nthChildTest(name, arguments, checkCancellation, insideHas)
        else -> null
    }
    checkCancellation()
    return test
}

private fun selectorListTest(
    name: String, arguments: String, checkCancellation: () -> Unit, insideHas: Boolean,
): CssSelectorTest? {
    // :is 和 :where 丢弃无效项。全部丢弃时仍是有效选择器，匹配空集，权重为零。
    val targets = parseSelectorList(arguments, checkCancellation, insideHas, forgiving = name != "not") ?: return null
    if (name == "not" && targets.any { it.source != StyledElementSource.Document }) return null
    if (targets.isEmpty()) return CssSelectorTest(UNIVERSAL) { false }
    val specificity = if (name == "where") UNIVERSAL else targets.maxOf { checkCancellation(); it.specificity }
    checkCancellation()
    return CssSelectorTest(specificity, usesTreePosition = targets.any { it.usesTreePosition }) { element ->
        targets.any { it.matches(element) } != (name == "not")
    }
}

private fun languageTest(arguments: String, checkCancellation: () -> Unit): CssSelectorTest? {
    val ranges = arguments.cssSplit(",", checkCancellation).map {
        val cursor = CssCursor(it.cssTrim(), checkCancellation)
        val range = cursor.string() ?: cursor.identifier() ?: return null
        if (cursor.next != null) return null
        range.asciiLowercase().split('-')
    }
    return CssSelectorTest(CLASS) { context ->
        // 空语言声明明确结束继承，只有缺少声明才继续向上寻找。
        val language = generateSequence(context) { it.parent }.firstNotNullOfOrNull {
            it.element.attributes["xml:lang"] ?: it.element.attributes["lang"]
        }
        val tag = language.orEmpty().asciiLowercase().split('-')
        ranges.any { languageMatches(tag, it) }
    }
}

private fun languageMatches(tag: List<String>, range: List<String>): Boolean {
    if (tag.first().isEmpty()) return range.singleOrNull() == ""
    if (range.first() != "*" && range.first() != tag.first()) return false
    var next = 1
    for (i in 1 until range.size) {
        if (range[i] == "*") continue
        while (next < tag.size && tag[next] != range[i]) {
            if (tag[next].length == 1) return false
            next++
        }
        if (next == tag.size) return false
        next++
    }
    return true
}

private fun relativeTest(arguments: String, checkCancellation: () -> Unit): CssSelectorTest? {
    val relatives = arguments.cssSplit(",", checkCancellation).map { raw ->
        val part = raw.cssTrim()
        val relation = part.firstOrNull()?.takeIf { it in ">+~" } ?: ' '
        val selector = CssSelectorParser(if (relation == ' ') part else part.drop(1), checkCancellation, insideHas = true)
            .parse()
            ?: return null
        if (selector.source != StyledElementSource.Document) return null
        relation to selector
    }
    return CssSelectorTest(relatives.maxOf { it.second.specificity }, usesTreePosition = true) { anchor ->
        relatives.any { (relation, selector) -> selector.matchFrom(anchor, relation, 0) }
    }
}

/** 从锚点按组合符逐步向前，避免把锚点以外的祖先纳入相对选择器。 */
private fun CssSelector.matchFrom(anchor: CssElementContext, relation: Char, index: Int): Boolean {
    fun matchesStep(candidate: CssElementContext): Boolean {
        anchor.checkCancellation()
        return compounds[index].all { it.matches(candidate) } &&
            (index == compounds.lastIndex || matchFrom(candidate, combinators[index], index + 1))
    }
    return when (relation) {
        '>' -> anchor.selectorChildren().any(::matchesStep)
        '+', '~' -> {
            if (!anchor.isSiblingMember || anchor.siblingIndex == anchor.siblingCount) return false
            val siblings = anchor.parent?.selectorChildren() ?: return false
            val end = if (relation == '+') anchor.siblingIndex + 1 else siblings.size
            (anchor.siblingIndex until end).any { matchesStep(siblings[it]) }
        }
        else -> anchor.selectorChildren().any { matchesStep(it) || matchFrom(it, ' ', index) }
    }
}

private val NTH_EXPRESSION = Regex("([+-]?\\d*)n(?: *([+-]) *(\\d+))?")

private val NTH_OF = Regex("[$CSS_SPACE][Oo][Ff][$CSS_SPACE]")

private fun nthChildTest(
    name: String, arguments: String, checkCancellation: () -> Unit, insideHas: Boolean,
): CssSelectorTest? {
    val typed = name.endsWith("of-type")
    val reverse = name.startsWith("nth-last-")
    val of = NTH_OF.find(arguments)
    val filter = if (of == null) null else {
        if (typed) return null
        val list = parseSelectorList(arguments.substring(of.range.last + 1), checkCancellation, insideHas) ?: return null
        if (list.any { it.source != StyledElementSource.Document }) return null
        list
    }
    val pattern = if (of == null) arguments else arguments.substring(0, of.range.first)
    val value = pattern.cssTrim().lowercase().map { if (it in CSS_SPACE) ' ' else it }.joinToString("")
    val (factor, offset) = when (value) {
        "odd" -> 2 to 1
        "even" -> 2 to 0
        else -> parseNthExpression(value) ?: return null
    }
    val specificity = CLASS + (filter?.maxOf { it.specificity } ?: CssSpecificity())
    return CssSelectorTest(specificity, usesTreePosition = true) {
        if (!it.isSiblingMember) return@CssSelectorTest false
        val index = when {
            filter != null -> it.filteredIndex(filter, reverse)
            typed && reverse -> it.typeSiblingCount() + 1 - it.typeSiblingIndex()
            typed -> it.typeSiblingIndex()
            reverse -> it.siblingCount + 1 - it.siblingIndex
            else -> it.siblingIndex
        }
        if (index == 0) return@CssSelectorTest false
        val distance = index.toLong() - offset
        if (factor == 0) distance == 0L else distance % factor == 0L && distance / factor >= 0L
    }
}

private fun parseNthExpression(value: String): Pair<Int, Int>? {
    value.toIntOrNull()?.let { return 0 to it }
    val parts = NTH_EXPRESSION.matchEntire(value)?.groupValues ?: return null
    val factor = when (parts[1]) {
        "", "+" -> 1
        "-" -> -1
        else -> parts[1].toIntOrNull() ?: return null
    }
    val offset = (parts[2] + parts[3]).ifEmpty { "0" }.toIntOrNull() ?: return null
    return factor to offset
}

private val cssSpaces = charArrayOf(' ', '\t', '\n', '\r', '\u000C')

private fun String.cssClassSet(): Set<String> {
    if (indexOfAny(cssSpaces) < 0) return setOf(this)
    return split(*cssSpaces).toSet()
}

/** 按 CSS 空白逐词匹配，单次查询不构造子串或类名列表。 */
internal fun String?.hasCssToken(token: String): Boolean {
    if (this == null || length < token.length || token.isEmpty()) return false
    var start = 0
    while (start <= length - token.length) {
        val end = indexOfAny(cssSpaces, start).let { if (it < 0) length else it }
        if (end - start == token.length && regionMatches(start, token, 0, token.length)) return true
        start = end + 1
    }
    return false
}

private fun String.asciiLowercase(): String = map { if (it in 'A'..'Z') it.lowercaseChar() else it }.joinToString("")
