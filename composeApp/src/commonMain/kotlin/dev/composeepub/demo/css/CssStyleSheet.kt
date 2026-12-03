package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.decodeEpubText
import dev.composeepub.demo.epub.resolveEpubPath

internal enum class CssOrigin { UserAgent, Presentation, Author, Inline }

internal data class CssRule(val selector: CssSelector, val declarations: List<CssDeclaration>, val origin: CssOrigin)

internal data class CssAuthorStyles(val rules: List<CssRule>, val fontFaces: List<CssFontFace>)

private const val MAX_IMPORTED_SHEETS = 128
private const val MAX_IMPORTED_SHEET_BYTES = 2 * 1024 * 1024
private const val MAX_IMPORTED_TOTAL_BYTES = 8 * 1024 * 1024

internal class CssStyleSheets(private val loadResource: (String) -> ByteArray?) {
    private val rules = mutableListOf<CssRule>()
    private val fontFaces = mutableListOf<CssFontFace>()
    private val activePaths = mutableSetOf<String>()
    private var remainingFiles = MAX_IMPORTED_SHEETS
    private var remainingBytes = MAX_IMPORTED_TOTAL_BYTES

    fun readAuthor(sheets: List<EpubStyleSheet>): CssAuthorStyles {
        for (sheet in sheets) {
            if (matchesReadingMedia(sheet.media)) collect(sheet.path, sheet.text)
        }
        return CssAuthorStyles(rules.toList(), fontFaces.toList())
    }

    private fun collect(path: String, text: String) {
        activePaths.add(path)
        readSheet(text, CssOrigin.Author, { importSheet(path, it) }, rules) { block ->
            parseFontFace(path, block)?.let(fontFaces::add)
        }
        activePaths.remove(path)
    }

    private fun importSheet(base: String, href: String) {
        val path = resolveEpubPath(base, href) ?: return
        if (remainingFiles == 0 || remainingBytes == 0 || path in activePaths) return
        remainingFiles--
        val bytes = loadResource(path)
        if (bytes != null && bytes.size <= minOf(MAX_IMPORTED_SHEET_BYTES, remainingBytes)) {
            remainingBytes -= bytes.size
            collect(path, bytes.decodeEpubText())
        }
    }
}

private fun readSheet(
    source: String,
    origin: CssOrigin,
    importSheet: ((String) -> Unit)?,
    rules: MutableList<CssRule>,
    fontFace: ((String) -> Unit)? = null,
) {
    val cursor = CssCursor(CssCursor(source.removePrefix("\uFEFF")).withoutComments())
    readRules(cursor, origin, importSheet, rules, fontFace)
}

private fun readRules(
    cursor: CssCursor,
    origin: CssOrigin,
    importSheet: ((String) -> Unit)?,
    rules: MutableList<CssRule>,
    fontFace: ((String) -> Unit)?,
) {
    var importsAllowed = importSheet != null
    while (true) {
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
                if (importsAllowed && atRule == "import") parseImport(prelude)?.let { importSheet?.invoke(it) }
                if (atRule != "import" && atRule != "charset") importsAllowed = false
            }
            '{' -> {
                val block = cursor.group('{', '}') ?: break
                importsAllowed = false
                when (atRule) {
                    "media" -> if (prelude.isNotEmpty() && matchesReadingMedia(prelude)) {
                        readRules(CssCursor(block), origin, null, rules, fontFace)
                    }
                    "font-face" -> if (prelude.isEmpty()) fontFace?.invoke(block)
                    null -> if (next != '@') addRule(prelude, block, origin, rules)
                }
            }
            else -> break
        }
    }
}

private fun addRule(prelude: String, block: String, origin: CssOrigin, rules: MutableList<CssRule>) {
    val selectors = parseCssSelectors(prelude) ?: return
    val declarations = parseCssDeclarations(block)
    if (declarations.isEmpty()) return
    selectors.forEach { rules.add(CssRule(it, declarations, origin)) }
}

private fun parseImport(source: String): String? {
    val cursor = CssCursor(source)
    val href = cursor.string() ?: run {
        if (!cursor.identifier().equals("url", ignoreCase = true)) return null
        cursor.urlArgument()
    }
    return href?.takeIf { it.isNotEmpty() && matchesReadingMedia(cursor.remainder) }
}

private fun matchesReadingMedia(value: String): Boolean {
    if (value.cssTrim().isEmpty()) return true
    return value.cssSplit(",").any { query ->
        when (query.lowercase().cssWords().joinToString(" ")) {
            "all", "screen", "only all", "only screen", "not print", "not speech" -> true
            else -> false
        }
    }
}

// 阅读器容器控制默认页边距。章节声明仍可覆盖 HTML 的表现默认值。
internal val UA_RULES: List<CssRule> = buildList {
    readSheet(
        """
        html, body, address, article, aside, blockquote, center, dd, details, dialog, div, dl, dt,
        fieldset, figcaption, figure, footer, form, h1, h2, h3, h4, h5, h6, header, hgroup,
        hr, main, menu, nav, ol, p, pre, section, summary, ul { display: block }
        head, base, link, meta, title, style, script, noscript, template, area, param, rp, col, colgroup,
        [hidden], input[type=hidden i], dialog:not([open]) { display: none }
        p, dl, pre, ul, ol, menu { margin-block: 1em }
        blockquote, figure { margin: 1em 40px }
        ul, ol, menu { padding-inline-start: 40px }
        li { display: list-item }
        dd { margin-inline-start: 40px }
        table { display: table }
        thead, tbody, tfoot, tr, td, th, caption { display: block }
        td, th { padding: 1px; vertical-align: middle }
        caption, th, center { text-align: center }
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
        u, ins { text-decoration: underline }
        del, s, strike { text-decoration: line-through }
        abbr[title] { text-decoration: dotted underline }
        rt { font-size: 50%; text-indent: 0 }
        big { font-size: larger }
        h1, h2, h3, h4, h5, h6 { font-weight: bold }
        h1 { font-size: 2em; margin-block: .67em }
        h2 { font-size: 1.5em; margin-block: .83em }
        h3 { font-size: 1.17em; margin-block: 1em }
        h4 { font-size: 1em; margin-block: 1.33em }
        h5 { font-size: .83em; margin-block: 1.67em }
        h6 { font-size: .67em; margin-block: 2.33em }
        """.trimIndent(),
        CssOrigin.UserAgent,
        null,
        this,
    )
}
