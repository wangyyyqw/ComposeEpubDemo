package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubStyleSheet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import okio.Path

/** 只共享同一内容版本的作者规则，不缓存级联输出、归档、字体或读取回调。 */
internal class AuthorStyleCache {
    private class Edition(val file: Path, val revision: String, val rules: AuthorRules)
    private val recent = MutableStateFlow<Edition?>(null)

    fun forBook(file: Path, revision: String?): AuthorRules {
        if (revision.isNullOrBlank()) return AuthorRules()
        val entry = recent.value
        if (entry != null && entry.file == file && entry.revision == revision) return entry.rules
        val next = Edition(file, revision, AuthorRules())
        recent.value = next
        return next.rules
    }
}

internal class AuthorRules {
    private class Entry(val sheets: List<EpubStyleSheet>, val viewport: CssViewport, val parsed: CssAuthorStyles)
    private val entries = MutableStateFlow<List<Entry>>(emptyList())
    private val empty = CssAuthorStyles(emptyList(), emptyList())

    fun read(sheets: List<EpubStyleSheet>, viewport: CssViewport, parse: () -> CssAuthorStyles): CssAuthorStyles {
        if (sheets.isEmpty()) return empty
        val cached = entries.value.firstOrNull {
            it.viewport.size == viewport.size && it.viewport.dark == viewport.dark && it.sheets == sheets
        }
        if (cached != null) return cached.parsed
        val parsed = parse()
        if (parsed.cacheable && sheets.sumOf { it.text.length.toLong() } <= 256 * 1024 &&
            parsed.rules.size + parsed.fontFaces.size <= 2048
        ) {
            val entry = Entry(sheets, viewport, parsed)
            entries.update { listOf(entry) + it.take(3) }
        }
        return parsed
    }
}
