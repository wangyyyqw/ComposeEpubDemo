package dev.composeepub.demo.css

import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.epub.ChapterDocumentIndex
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.hasEpubUriScheme
import java.io.BufferedWriter
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import java.util.HexFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import okio.Path.Companion.toPath

class CssRuntimeProbeTest {
    @Test
    fun 章节运行时追踪仅记录真正装入和命中的规则() {
        val chapter = EpubChapter(0, "Text/a.xhtml", EpubElement("p", mapOf("class" to "media"), emptyList()), listOf(
            EpubStyleSheet("Text/author.css", """
                @import 'imported.css' screen;
                .media { color:green }
                @media screen { @media (min-width:400px) { .media { color:red } } }
                @media screen { @media (max-width:400px), print { .media { background-color:#ddeeff } } }
            """.trimIndent()),
            EpubStyleSheet("Text/print.css", ".media {color:blue}", "print"),
        ))
        for (width in 399..401) {
            val trace = RuntimeTrace(showsValues = true, maxEvents = 50)
            val result = ChapterDocumentIndex(chapter, {}).prepareStyles(
                ChapterStyleOptions(viewport = CssViewport(IntSize(width, 812)), runtimeObserver = trace),
                { if (it == "Text/imported.css") ".unused { color:blue }".encodeToByteArray() else null }, {},
            )
            assertEquals(if (width >= 400) 0xFFFF0000u else 0xFF008000u, result.root.style.color)
            assertEquals(if (width <= 400) 0xFFDDEEFFu else null, result.root.style.backgroundColor)
            assertEquals(if (width == 400) 3 else 2, trace.hits.values.sumOf(RuleHits::matches))
            assertTrue(trace.rows.any { it.first() == "sheet" && "media-skipped" in it })
            assertTrue(trace.rows.any { it.first() == "sheet" && "Text/imported.css" in it })
            assertTrue(trace.rows.any { it.first() == "rule" && ".unused" in it })
        }
    }

    @Test
    fun 真书章节计数使用EpubBook实际装入结果() {
        val input = System.getenv("COMPOSE_EPUB_CSS_CHAPTERS_INPUT") ?: return
        val output = checkNotNull(System.getenv("COMPOSE_EPUB_CSS_CHAPTERS_OUTPUT"))
        Files.newBufferedWriter(Path.of(output)).use { writer ->
            Files.newBufferedReader(Path.of(input)).useLines { lines ->
                lines.forEach { line ->
                    val (id, encodedPath) = line.split('\t')
                    val path = Base64.getDecoder().decode(encodedPath).toString(Charsets.UTF_8)
                    val count = try {
                        val book = EpubBook.open(path.toPath())
                        try { book.chapters.size } finally { book.close() }
                    } catch (_: Exception) {
                        // 无法打开的书保留为首章作业，由正式采集记录其失败状态。
                        0
                    }
                    writer.write("$id\t$count")
                    writer.newLine()
                }
            }
        }
    }

    @Test
    fun `批量采集 EPUB 章节装入与匹配结果`() {
        val input = System.getenv("COMPOSE_EPUB_CSS_RUNTIME_INPUT") ?: return
        val output = checkNotNull(System.getenv("COMPOSE_EPUB_CSS_RUNTIME_OUTPUT"))
        Files.newBufferedWriter(Path.of(output)).use { writer ->
            Files.newBufferedReader(Path.of(input)).useLines { lines ->
                lines.forEach { line -> writer.capture(RuntimeRequest.from(line)) }
            }
        }
    }
}

private data class RuntimeRequest(
    val id: String, val path: String, val index: Int, val viewport: CssViewport, val showValues: Boolean,
    val checkpoints: Int, val events: Int,
) {
    companion object {
        fun from(line: String): RuntimeRequest {
            val values = line.split('\t')
            val path = Base64.getDecoder().decode(values[1]).toString(Charsets.UTF_8)
            return RuntimeRequest(values[0], path, values[2].toInt(),
                CssViewport(IntSize(values[3].toInt(), values[4].toInt()), values[5] == "1"),
                values[6] == "1", values[7].toInt(), values[8].toInt())
        }
    }
}

private fun BufferedWriter.capture(request: RuntimeRequest) {
    val trace = RuntimeTrace(request.showValues, request.events)
    var checkpoints = 0
    fun checkBudget() { if (++checkpoints > request.checkpoints) throw ProbeLimit("checkpoints") }
    val status = try {
        val book = EpubBook.open(request.path.toPath())
        try {
            trace.capture(book, request, ::checkBudget)
            listOf("complete")
        } finally {
            book.close()
        }
    } catch (error: ProbeLimit) {
        listOf("limited", error.message.orEmpty())
    } catch (error: Exception) {
        listOf("failed", error.javaClass.simpleName)
    }
    for (row in trace.rows) runtimeRow(request.id, row)
    for ((rule, hits) in trace.hits) runtimeRow(request.id, listOf("hits", "$rule", "${hits.matches}", "${hits.elements}"))
    runtimeRow(request.id, listOf("status", "$checkpoints") + status)
}

private fun RuntimeTrace.capture(book: EpubBook, request: RuntimeRequest, checkBudget: () -> Unit) {
    row("publication", token(book.opfPath.orEmpty()), "${book.chapters.size}")
    val packageIssues = book.issues.map { issue ->
        row("archive", "package", issue.code, token(issue.path), issue.level.name)
        issue.code to issue.path
    }.toSet()
    val chapter = book.loadChapterWithCancellation(request.index, checkBudget)
    row("chapter", token(chapter.path), "${chapter.spineIndex}")
    val result = ChapterDocumentIndex(chapter, checkBudget).prepareStyles(
        ChapterStyleOptions(viewport = request.viewport, runtimeObserver = this),
        { book.readResource(it, MAX_IMPORTED_SHEET_BYTES.toLong()) }, checkBudget,
    )
    for (issue in book.issues) {
        if ((issue.code to issue.path) !in packageIssues) row("archive", "chapter", issue.code, token(issue.path), issue.level.name)
    }
    for (font in book.fonts) resource(chapter, "opf-font", font.path, token(chapter.path))
    for (face in result.fontFaces) fonts(chapter, face)
    styledSources(book, chapter, result.root, checkBudget)
}

private fun RuntimeTrace.fonts(chapter: EpubChapter, face: CssFontFace) {
    val family = token(face.family)
    row("font-face", token(face.basePath), family, face.style.name, face.weight.toString())
    for (source in face.sources) when (source) {
        is CssFontSource.Resource -> resource(chapter, "font-face", source.path, family)
        is CssFontSource.Local -> row("resource", "font-local", token(source.name), "unverified", family)
    }
}

private fun RuntimeTrace.styledSources(book: EpubBook, chapter: EpubChapter, root: StyledElement, checkBudget: () -> Unit) {
    val stack = ArrayDeque<StyledElement>()
    stack.add(root)
    val requested = linkedSetOf<String>()
    while (stack.isNotEmpty()) {
        checkBudget()
        val node = stack.removeLast()
        if (node.style.display == CssDisplay.None) continue
        for (family in node.style.fontFamilies) if (requested.add(family)) row("requested-font", token(family), "unverified")
        if (showsValues && "media" in node.attributes["class"].orEmpty().split(' ')) row("media-style",
            node.sourcePath.orEmpty().joinToString("/"), node.style.color.hex(), node.style.backgroundColor.hex())
        for (image in node.style.backgroundLayers) image.url?.let { resource(chapter, "background", it) }
        node.style.borderImage?.url?.let { resource(chapter, "border-image", it) }
        node.style.listStyleImage?.let { resource(chapter, "list-image", it) }
        val raw = node.attributes["src"].takeIf { node.tag in setOf("img", "image") }
        if (raw != null) resource(chapter, "image", book.resolveResourcePath(chapter.path, raw) ?: raw)
        for (child in node.children.asReversed()) if (child is StyledElement) stack.add(child)
    }
}

private class RuntimeTrace(val showsValues: Boolean, private val maxEvents: Int) : CssRuntimeObserver {
    val rows = mutableListOf<List<String>>()
    private val resources = mutableSetOf<List<String>>()
    val hits = linkedMapOf<Int, RuleHits>()
    private val rules = mutableMapOf<Int, Int>()

    override fun record(event: CssRuntimeEvent) {
        when (event) {
            is CssRuntimeEvent.Sheet -> row("sheet", token(event.path), event.state, token(event.parent.orEmpty()),
                token(event.media), event.text?.let(::digest).orEmpty())
            is CssRuntimeEvent.Condition -> row("condition", token(event.path), event.kind, token(event.expression), "${event.matched}")
            is CssRuntimeEvent.Rule -> {
                val group = rows.size
                row("rule", "$group", token(event.path), token(event.selector), event.state, "${event.count}",
                    token(event.media.joinToString(" / ")), event.properties.joinToString(","))
                for (index in event.first until event.first + event.count) rules[index] = group
            }
            is CssRuntimeEvent.Inline -> row("inline", event.path.joinToString("/"), event.properties.joinToString(","))
        }
    }

    override fun matched(rule: Int, path: List<Int>) {
        val group = rules[rule] ?: return
        val count = hits.getOrPut(group) { RuleHits() }
        count.matches++
        if (count.last != path) {
            count.elements++
            count.last = path
        }
    }

    fun resource(chapter: EpubChapter, kind: String, path: String, source: String = "") {
        val state = when {
            path.startsWith("data:", ignoreCase = true) -> "embedded-data"
            hasEpubUriScheme(path) -> "external"
            chapter.resourcePaths?.containsExact(path) == true -> "archive-entry"
            else -> "unresolved"
        }
        row("resource", kind, token(path), state, source)
    }

    fun row(vararg values: String) {
        val value = values.toList()
        if (value.first() == "resource" && !resources.add(value)) return
        if (rows.size >= maxEvents) throw ProbeLimit("events")
        rows.add(value)
    }

    fun token(value: String): String = when {
        value.isEmpty() -> value
        showsValues && !value.startsWith("data:", ignoreCase = true) && value.length <= 256 -> value
        else -> "sha256:${digest(value)}"
    }
}

private data class RuleHits(var matches: Int = 0, var elements: Int = 0, var last: List<Int>? = null)
private class ProbeLimit(kind: String) : RuntimeException(kind)

private fun digest(value: String): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()))
private fun UInt?.hex(): String = this?.toString(16)?.padStart(8, '0').orEmpty()
private fun BufferedWriter.runtimeRow(id: String, row: List<String>) {
    append(id).append('\t').append(row.joinToString("\t") { Base64.getEncoder().encodeToString(it.encodeToByteArray()) })
    newLine()
}
