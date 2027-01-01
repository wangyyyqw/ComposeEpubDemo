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
    fun 双向嵌入声明与方向各自解析且非法值被忽略() {
        assertEquals(CssDeclaration(CssProperty.UnicodeBidi, true), parseCssDeclarations("unicode-bidi:embed").single())
        assertTrue(parseCssDeclarations("unicode-bidi:bogus").isEmpty())
        assertEquals(CssDirection.Rtl, style("direction:rtl; unicode-bidi:embed").direction)
    }

    @Test
    fun 固定与滚动背景附着分别级联并保留重复和尺寸() {
        for ((attachment, expected) in listOf("fixed" to CssBackgroundAttachment.Fixed, "scroll" to CssBackgroundAttachment.Scroll)) {
            assertEquals(expected, parseCssDeclarations("background-attachment:$attachment").single().value)
            val plain = style("background-repeat:no-repeat; background-size:12px 15px")
            val withAttachment = style("background-repeat:no-repeat; background-attachment:$attachment; background-size:12px 15px")
            assertEquals(expected, withAttachment.backgroundAttachment)
            assertEquals(plain.backgroundRepeat, withAttachment.backgroundRepeat)
            assertEquals(plain.backgroundSize, withAttachment.backgroundSize)
        }
        val gradient = "linear-gradient(red, blue)"
        val layers = style("background:$gradient fixed, $gradient scroll, $gradient local").backgroundLayers
        assertEquals(listOf(CssBackgroundAttachment.Fixed, CssBackgroundAttachment.Scroll, CssBackgroundAttachment.Local),
            layers.map { it.attachment })
        assertEquals(CssBackgroundAttachment.Scroll, style("background-attachment:fixed;background:$gradient").backgroundAttachment)
        assertTrue(parseCssDeclarations("background-attachment:fixed, unknown").isEmpty())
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
