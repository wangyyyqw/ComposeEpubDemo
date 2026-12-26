package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CssParsingProbeTest {
    @Test
    fun 批量导出真实解析结果() {
        val input = System.getenv("COMPOSE_EPUB_CSS_PROBE_INPUT") ?: return
        val output = checkNotNull(System.getenv("COMPOSE_EPUB_CSS_PROBE_OUTPUT"))
        Files.newBufferedWriter(Path.of(output)).use { writer ->
            Files.newBufferedReader(Path.of(input)).useLines { lines ->
                lines.forEach { line ->
                    val (id, kind, key, value) = line.split('\t', limit = 4)
                    val result = try {
                        parse(kind, key.decode(), value.decode())
                    } catch (error: Exception) {
                        listOf("exception", error.javaClass.name, error.message.orEmpty())
                    }
                    writer.append(id).append('\t').append(result.joinToString("\t", transform = String::encode))
                    writer.newLine()
                }
            }
        }
    }

    @Test
    fun 双向嵌入声明降级时同组方向仍生效() {
        assertTrue(parseCssDeclarations("unicode-bidi:embed").isEmpty())
        assertEquals(CssDirection.Rtl, style("direction:rtl; unicode-bidi:embed").direction)
    }

    @Test
    fun 固定与滚动背景附着降级时仍保留重复和尺寸() {
        for (attachment in listOf("fixed", "scroll")) {
            assertTrue(parseCssDeclarations("background-attachment:$attachment").isEmpty())
            val plain = style("background-repeat:no-repeat; background-size:12px 15px")
            val withAttachment = style("background-repeat:no-repeat; background-attachment:$attachment; background-size:12px 15px")
            assertEquals(plain.backgroundRepeat, withAttachment.backgroundRepeat)
            assertEquals(plain.backgroundSize, withAttachment.backgroundSize)
        }
    }

    @Test
    fun 无效着重号简写保留前一条芝麻和色值() {
        assertTrue(parseCssDeclarations("text-emphasis:circle bogus").isEmpty())
        val fallback = style("text-emphasis:sesame #0066cc; text-emphasis:circle bogus")
        assertEquals(CssTextEmphasisStyle.Sesame, fallback.textEmphasisStyle)
        assertEquals(0xFF0066CCu, fallback.textEmphasisColor)
    }

    private fun parse(kind: String, key: String, value: String): List<String> = when (kind) {
        "declaration", "control" -> describe(declarations(key, value))
        "alias" -> {
            val result = declarations(key, "inherit")
            describe(result) + listOf(CSS_PROPERTY_ALIASES[key] ?: key, (result == declarations(value, "inherit")).toString())
        }
        "selector" -> {
            val parsed = parseCssSelectors(key).orEmpty()
            if (parsed.isEmpty()) listOf("rejected") else listOf("accepted", *parsed.map { selector ->
                val (ids, classes, types) = selector.specificity
                "${selector.source?.name ?: "FirstLine"},$ids,$classes,$types"
            }.toTypedArray())
        }
        else -> error("未知探针类型 $kind")
    }

    private fun describe(parsed: List<CssParsedDeclaration>): List<String> = listOf(
        if (parsed.isEmpty()) "rejected" else "accepted",
        parsed.joinToString(";") { declaration ->
            val name = declaration.property?.name ?: (declaration as CssCustomDeclaration).name
            "$name,${declaration.value::class.simpleName},${declaration.important}"
        },
    )

    private fun declarations(property: String, value: String) =
        parseCssDeclarations("$property: $value", basePath = "EPUB/style.css")

    private fun style(declarations: String): CssStyle {
        val root = EpubElement("p", emptyMap(), listOf(EpubText("示例")))
        return styleChapter(EpubChapter(0, "p.xhtml", root, listOf(EpubStyleSheet("p.css", "p {$declarations}")))).style
    }
}

private fun String.encode(): String = Base64.getEncoder().encodeToString(toByteArray(Charsets.UTF_8))
private fun String.decode(): String = Base64.getDecoder().decode(this).toString(Charsets.UTF_8)
