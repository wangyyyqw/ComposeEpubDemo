package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubResourcePaths
import dev.composeepub.demo.epub.decodeEpubText
import dev.composeepub.demo.epub.resolveEpubPath

internal enum class CssOrigin { UserAgent, Presentation, Author, Inline }

/** Flutter 块树在 UA display 计算之后仍直接排除的 HTML 标签。 */
internal val BLOCK_TREE_HIDDEN_TAGS = setOf("basefont", "datalist", "noframes")

internal data class CssRule(val selector: CssSelector, val declarations: List<CssParsedDeclaration>, val origin: CssOrigin)

internal data class CssAuthorStyles(val rules: List<CssRule>, val fontFaces: List<CssFontFace>, val cacheable: Boolean = true)

private const val MAX_IMPORTED_SHEETS = 128
internal const val MAX_IMPORTED_SHEET_BYTES = 2 * 1024 * 1024
private const val MAX_IMPORTED_TOTAL_BYTES = 8 * 1024 * 1024

internal class CssStyleSheets(
    private val resourcePaths: EpubResourcePaths? = null,
    private val viewport: CssViewport? = null,
    private val observer: CssRuntimeObserver? = null,
    private val loadResource: (String) -> ByteArray?,
) {
    constructor(resourcePaths: EpubResourcePaths?, viewport: CssViewport?, loadResource: (String) -> ByteArray?) :
        this(resourcePaths, viewport, null, loadResource)

    private val rules = mutableListOf<CssRule>()
    private val fontFaces = mutableListOf<CssFontFace>()
    private val activePaths = mutableSetOf<String>()
    private var importsComplete = true
    private var remainingFiles = MAX_IMPORTED_SHEETS
    private var remainingBytes = MAX_IMPORTED_TOTAL_BYTES

    fun readAuthor(sheets: List<EpubStyleSheet>, checkCancellation: () -> Unit = {}): CssAuthorStyles {
        for (sheet in sheets) {
            checkCancellation()
            val active = matchesReadingMedia(sheet.media, viewport, checkCancellation)
            observer?.record(CssRuntimeEvent.Sheet(sheet.path, if (active) "loaded" else "media-skipped",
                media = sheet.media, text = sheet.text))
            if (active) collect(sheet.path, sheet.text, checkCancellation)
        }
        checkCancellation()
        val result = CssAuthorStyles(rules.toList(), fontFaces.toList(),
            importsComplete && MAX_IMPORTED_TOTAL_BYTES - remainingBytes <= 256 * 1024)
        checkCancellation()
        return result
    }

    private fun collect(path: String, text: String, checkCancellation: () -> Unit) {
        checkCancellation()
        activePaths.add(path)
        val cursor = CssCursor(viewport?.resolve(text, checkCancellation) ?: text, checkCancellation)
        val sheet = SheetContext(CssOrigin.Author, rules, path, resourcePaths, viewport, observer)
        sheet.readSheet(cursor, { importSheet(path, it, checkCancellation) }) { block ->
            parseFontFace(path, block, checkCancellation)?.let(fontFaces::add)
        }
        activePaths.remove(path)
        checkCancellation()
    }

    private fun importSheet(base: String, href: String, checkCancellation: () -> Unit) {
        checkCancellation()
        val path = if (resourcePaths == null) resolveEpubPath(base, href) else resourcePaths.resolve(base, href) ?: href
        if (path == null) {
            observer?.record(CssRuntimeEvent.Sheet(href, "unresolved", parent = base))
            return
        }
        checkCancellation()
        if (remainingFiles == 0 || remainingBytes == 0 || path in activePaths) {
            observer?.record(CssRuntimeEvent.Sheet(path, if (path in activePaths) "cycle" else "limited", parent = base))
            return
        }
        remainingFiles--
        val bytes = loadResource(path)
        checkCancellation()
        if (bytes != null && bytes.size <= minOf(MAX_IMPORTED_SHEET_BYTES, remainingBytes)) {
            remainingBytes -= bytes.size
            val text = bytes.decodeEpubText()
            checkCancellation()
            observer?.record(CssRuntimeEvent.Sheet(path, "loaded", parent = base, text = text))
            collect(path, text, checkCancellation)
        } else {
            observer?.record(CssRuntimeEvent.Sheet(path, if (bytes == null) "unavailable" else "limited", parent = base))
            importsComplete = false
        }
    }
}

private class SheetContext(
    val origin: CssOrigin,
    val rules: MutableList<CssRule>,
    val basePath: String? = null,
    val resourcePaths: EpubResourcePaths? = null,
    val viewport: CssViewport? = null,
    val observer: CssRuntimeObserver? = null,
)

private fun SheetContext.readSheet(
    source: CssCursor,
    importSheet: ((String) -> Unit)? = null,
    fontFace: ((String) -> Unit)? = null,
) {
    source.checkCancellation()
    val text = CssCursor(source.text.removePrefix("\uFEFF"), source.checkCancellation).withoutComments()
    val cursor = CssCursor(text, source.checkCancellation)
    readRules(cursor, importSheet, fontFace)
}

private fun SheetContext.readRules(
    cursor: CssCursor, importSheet: ((String) -> Unit)?, fontFace: ((String) -> Unit)?,
    media: List<String> = emptyList(),
) {
    var importsAllowed = importSheet != null
    while (true) {
        cursor.checkCancellation()
        cursor.skipSpace()
        val next = cursor.next ?: break
        if (next == ';' || next == '}') {
            cursor.take()
            continue
        }
        val atRule = if (next == '@') {
            cursor.take()
            cursor.identifier()?.lowercase()
        } else null
        val prelude = cursor.readTo(";{").cssTrim()
        when (cursor.next) {
            ';' -> {
                cursor.take()
                if (importsAllowed && atRule == "import") parseImport(prelude, cursor.checkCancellation)?.let { importSheet?.invoke(it) }
                if (atRule != "import" && atRule != "charset") importsAllowed = false
            }
            '{' -> {
                val block = cursor.group('{', '}') ?: break
                importsAllowed = false
                when (atRule) {
                    "media", "supports" -> if (matchesCondition(atRule, prelude, cursor.checkCancellation)) {
                        val parents = if (observer == null || atRule != "media") media else media + prelude
                        readRules(CssCursor(block, cursor.checkCancellation), null, fontFace, parents)
                    }
                    "font-face" -> if (prelude.isEmpty()) fontFace?.invoke(block)
                    null -> if (next != '@') addRule(prelude, block, media, cursor.checkCancellation)
                }
            }
            else -> break
        }
    }
}

private fun SheetContext.matchesCondition(kind: String, prelude: String, checkCancellation: () -> Unit): Boolean {
    val matched = if (kind == "supports") matchesCssSupports(prelude, checkCancellation)
        else prelude.isNotEmpty() && matchesReadingMedia(prelude, viewport, checkCancellation)
    observer?.record(CssRuntimeEvent.Condition(basePath.orEmpty(), kind, prelude, matched))
    return matched
}

private fun SheetContext.addRule(prelude: String, block: String, media: List<String>, checkCancellation: () -> Unit) {
    val first = rules.size
    val selectors = parseCssSelectors(prelude, checkCancellation)
    if (selectors == null) {
        observer?.record(CssRuntimeEvent.Rule(basePath.orEmpty(), prelude, media, "invalid-selector", first, 0, emptyList()))
        return
    }
    val declarations = parseCssDeclarations(block, checkCancellation, basePath, resourcePaths)
    if (declarations.isEmpty()) {
        observer?.record(CssRuntimeEvent.Rule(basePath.orEmpty(), prelude, media, "no-declarations", first, 0, emptyList()))
        return
    }
    selectors.forEach {
        checkCancellation()
        rules.add(CssRule(it, declarations, origin))
    }
    observer?.record(CssRuntimeEvent.Rule(basePath.orEmpty(), prelude, media, "parsed", first, rules.size - first,
        declarations.runtimePropertyNames()))
}

private fun SheetContext.parseImport(source: String, checkCancellation: () -> Unit): String? {
    val cursor = CssCursor(source, checkCancellation)
    val href = cursor.string() ?: run {
        if (!cursor.identifier().equals("url", ignoreCase = true)) return null
        cursor.urlArgument()
    }
    if (href.isNullOrEmpty()) return null
    val condition = cursor.remainder
    val matched = matchesReadingMedia(condition, viewport, checkCancellation)
    if (observer != null && condition.isNotBlank()) {
        observer.record(CssRuntimeEvent.Condition(basePath.orEmpty(), "import", condition.cssTrim(), matched))
    }
    return href.takeIf { matched }
}

// 阅读器容器控制默认页边距。章节声明仍可覆盖 HTML 的表现默认值。
internal val UA_RULES: List<CssRule> = buildList {
    SheetContext(CssOrigin.UserAgent, this).readSheet(
        CssCursor("""
        html, body, address, article, aside, blockquote, center, dd, details, dialog, div, dl, dt,
        fieldset, figcaption, figure, footer, form, h1, h2, h3, h4, h5, h6, header, hgroup,
        hr, main, menu, nav, ol, p, pre, section, summary, ul { display: block }
        head, base, link, meta, title, style, script, noscript, template, area, param, rp, col, colgroup, noembed,
        [hidden], input[type=hidden i], dialog:not([open]) { display: none }
        hr { border: 1px inset; margin-block: 0.5em }
        p, dl, pre, ul, ol, menu { margin-block: 1em }
        blockquote, figure { margin: 1em 40px }
        ul, ol, menu { padding-inline-start: 40px }
        li { display: list-item }
        ul { list-style-type: disc }
        ol { list-style-type: decimal }
        ul[type=none], ol[type=none] { list-style-type: none }
        ul[type=disc] { list-style-type: disc }
        ul[type=circle] { list-style-type: circle }
        ul[type=square] { list-style-type: square }
        ol[type=decimal] { list-style-type: decimal }
        ol[type=lower-roman] { list-style-type: lower-roman }
        ol[type=upper-roman] { list-style-type: upper-roman }
        ol[type=lower-alpha] { list-style-type: lower-alpha }
        ol[type=upper-alpha] { list-style-type: upper-alpha }
        dd { margin-inline-start: 40px }
        table { display: table; box-sizing: border-box; border-spacing: 2px; border-collapse: separate }
        thead { display: table-header-group }
        tbody { display: table-row-group }
        tfoot { display: table-footer-group }
        tr { display: table-row }
        td, th { display: table-cell; padding: 1px; vertical-align: middle }
        caption { display: table-caption; text-align: center }
        th, center { text-align: center }
        th, b, strong, dt { font-weight: bolder }
        i, em, cite, dfn, var, address { font-style: italic }
        pre, code, kbd, samp, tt { font-family: monospace }
        pre { white-space: pre }
        nobr { white-space: nowrap }
        mark { color: black; background-color: yellow }
        small { font-size: smaller }
        sub, sup { font-size: .83em }
        sub { vertical-align: sub }
        sup { vertical-align: super }
        sup a[href] { color: #0000ee; text-decoration: underline }
        u, ins { text-decoration: underline }
        del, s, strike { text-decoration: line-through }
        abbr[title] { text-decoration: dotted underline }
        q::before { content: open-quote }
        q::after { content: close-quote }
        rt { font-size: 50%; text-indent: 0 }
        big { font-size: larger }
        h1, h2, h3, h4, h5, h6 { font-weight: bold; page-break-after: avoid }
        h1 { font-size: 2em; margin-block: .67em }
        h2 { font-size: 1.5em; margin-block: .83em }
        h3 { font-size: 1.17em; margin-block: 1em }
        h4 { font-size: 1em; margin-block: 1.33em }
        h5 { font-size: .83em; margin-block: 1.67em }
        h6 { font-size: .67em; margin-block: 2.33em }
        """.trimIndent()),
    )
}
