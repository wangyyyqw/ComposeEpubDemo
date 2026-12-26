package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.StyledElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** HTML align 参与作者树计算，正式正文继续按结构块资格判断默认对齐和挤压。 */
class PresentationAlignProseDefaultsTest {
    private val harness = ProseSpacingDefaultsHarness()
    private val text = "甲乙丙丁戊己庚辛壬癸".repeat(6)
    private val punctuatedText = "甲乙，丙丁戊己庚辛癸".repeat(5)

    @Test
    fun `长正文align展示提示在正式分页中等价于显式justify与trimAll`() {
        for (reader in listOf(null, CssReaderStyle(fontSize = 20f, lineHeightMultiplier = null))) {
            for ((value, align) in listOf("left" to CssTextAlign.Left, "center" to CssTextAlign.Center,
                "right" to CssTextAlign.Right)) {
                val body = "<p align='$value'>$text</p>"
                val actual = harness.fixture(body, reader = reader)
                val authorStyle = paragraph(actual.styled).style
                assertEquals(align, authorStyle.textAlign, value)
                assertFalse(authorStyle.hasDeclaredTextAlign, value)
                val expected = harness.fixture(body,
                    "p{text-align:justify;text-spacing-trim:trim-all}", reader = reader)
                assertEquivalent(expected, actual, value)
                assertProseSpacingSource(actual, text)
            }
        }
    }

    @Test
    fun `居中提示在四十字到四十一字时切换正文默认并保留阅读间距`() {
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 2f, paragraphSpacing = 10f)
        for (preset in listOf(null, reader, reader.copy(justifyUnspecifiedProse = false))) {
            for (length in 40..41) {
                val source = punctuatedText.take(length)
                val actual = harness.fixture("<p align='center'>$source</p>", reader = preset)
                val align = if (length > 40 && preset?.justifyUnspecifiedProse != false) "justify" else "center"
                val trim = if (length > 40) "trim-all" else "trim-adjacent"
                val font = if (preset == null) "" else "body{font-size:25px;line-height:40px}"
                val expected = harness.fixture("<p>$source</p>",
                    "$font p{text-align:$align;text-spacing-trim:$trim}")
                assertEquivalent(expected, actual, "字数 $length，阅读预设 $preset")
                val style = paragraph(actual.styled).style
                assertEquals(0f, style.margin.top.value)
                assertEquals(0f, style.margin.bottom.value)
                assertProseSpacingSource(actual, source)
            }
        }
    }

    @Test
    fun `显式CSS居中继续保留对齐和标点挤压`() {
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = null)
        val actual = harness.fixture("<p align='center'>$punctuatedText</p>", "p{text-align:center}", reader = reader)
        val explicit = harness.fixture("<p>$punctuatedText</p>",
            "body{font-size:25px;line-height:40px}p{text-align:center;text-spacing-trim:trim-adjacent}")
        assertTrue(paragraph(actual.styled).style.hasDeclaredTextAlign)
        assertEquivalent(explicit, actual)
        assertProseSpacingSource(actual, punctuatedText)
    }

    @Test
    fun `Raw仍保留align提示而作者对齐继续屏蔽正式默认`() {
        val body = "<p align='center'>$text</p>"
        val raw = harness.fixture(body, contract = ChapterLayoutContract.RawViewport)
        val explicit = harness.fixture(body, "p{text-align:center}", contract = ChapterLayoutContract.RawViewport)
        assertEquivalent(explicit, raw)
        val publication = harness.fixture(body)
        assertTrue(raw.lines.first().rect.left > publication.lines.first().rect.left)
        val authored = harness.fixture(body, "p{text-align:left}")
        val expected = harness.fixture(body, "p{text-align:left;text-spacing-trim:trim-all}")
        assertTrue(paragraph(authored.styled).style.hasDeclaredTextAlign)
        assertEquivalent(expected, authored)
        assertProseSpacingSource(raw, text)
        assertProseSpacingSource(authored, text)
    }

    private fun paragraph(root: StyledElement): StyledElement = root.children.filterIsInstance<StyledElement>()
        .single { it.tag == "body" }.children.filterIsInstance<StyledElement>().single { it.tag == "p" }

    private fun assertEquivalent(expected: ProseSpacingFixture, actual: ProseSpacingFixture, message: String = "") {
        assertEquals(expected.pages.map { it.firstOffset to it.endOffset },
            actual.pages.map { it.firstOffset to it.endOffset }, message)
        assertEquals(expected.lines.map { Triple(it.firstOffset, it.endOffset, it.rect) },
            actual.lines.map { Triple(it.firstOffset, it.endOffset, it.rect) }, message)
        assertEquals(expected.lines.map { it.spacing?.fingerprint },
            actual.lines.map { it.spacing?.fingerprint }, message)
    }
}
