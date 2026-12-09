package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssFontFeatureSetting
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import org.jetbrains.skia.FontFeature
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 从真实 EPUB 到最终 TLR，再用当前 Skiko 解析器核对原生四字节标签与有符号 32 位值。 */
class FontFeatureSettingsNativeTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `正式作者四字节标签穿过Compose分隔符后保持原字节`() {
        val authored = listOf(
            CssFontFeatureSetting("liga", 0),
            CssFontFeatureSetting("AB_1", 2),
            CssFontFeatureSetting("a=b?", -1),
            CssFontFeatureSetting("a,b ", 2147483648L),
            CssFontFeatureSetting("a b ", 4294967296L),
            CssFontFeatureSetting(",abc", Long.MAX_VALUE),
            CssFontFeatureSetting(" abc", Long.MIN_VALUE),
            CssFontFeatureSetting("    ", 1),
        )
        val declaration = authored.joinToString(", ") { "\"${it.tag}\" ${it.value}" }
        val fixture = fixture("<p id='target'>office AV fi</p>", "#target{font-feature-settings:$declaration}")
        assertEquals(authored.sortedBy { it.tag }, fixture.model("target"))
        val encoded = assertNotNull(fixture.layout.layoutInput.style.fontFeatureSettings)
        assertTrue(encoded.contains("liga"))
        assertTrue(encoded.contains("AB_1"))
        assertTrue(encoded.contains("a=b?"))
        val expected = mapOf("liga" to 0, "AB_1" to 2, "a=b?" to -1, "a,b " to Int.MIN_VALUE,
            "a b " to 0, ",abc" to -1, " abc" to 0, "    " to 1)
        assertEquals(expected, nativeSettings(encoded))
        assertEquals(expected, nativeSettings(fixture.settingsAt(0)))
    }

    @Test
    fun `正式作者Long边界按Flutter Paragraph的低32位送入Skiko`() {
        val cases = listOf(
            Long.MIN_VALUE to 0,
            -4294967297L to -1,
            -4294967296L to 0,
            -4294967295L to 1,
            -2147483649L to Int.MAX_VALUE,
            -2147483648L to Int.MIN_VALUE,
            -1L to -1,
            0L to 0,
            1L to 1,
            2147483647L to Int.MAX_VALUE,
            2147483648L to Int.MIN_VALUE,
            4294967295L to -1,
            4294967296L to 0,
            4294967297L to 1,
            Long.MAX_VALUE to -1,
        )
        for ((authored, native) in cases) {
            val fixture = fixture("<p id='target'>office AV fi</p>",
                "#target{font-feature-settings:\"liga\" $authored}")
            assertEquals(listOf(CssFontFeatureSetting("liga", authored)), fixture.model("target"))
            assertEquals(mapOf("liga" to native), nativeSettings(fixture.settingsAt(0)), "作者值 $authored")
            assertTrue(fixture.layout.getLineRight(0) > 0f)
        }
    }

    @Test
    fun `正式行内作者覆盖推导值且normal清除父段原生特性`() {
        val fixture = fixture("<p id='target'>A<span id='reset'>B</span><span id='override'>C</span>D</p>",
            "#target{font-variant-ligatures:none;font-kerning:none;font-feature-settings:\"liga\" on,\"kern\" on}" +
                "#reset{font-variant-ligatures:normal;font-kerning:auto;font-feature-settings:normal}" +
                "#override{font-feature-settings:\"liga\" off,\"ss01\" 4294967296}")
        assertEquals("ABCD", fixture.layout.layoutInput.text.text)
        assertEquals(mapOf("liga" to 1, "clig" to 0, "kern" to 1), nativeSettings(fixture.settingsAt(0)))
        assertEquals("", fixture.settingsAt(1), "空串必须在最终跨度清掉父段特性")
        assertTrue(nativeSettings(fixture.settingsAt(1)).isEmpty())
        assertEquals(mapOf("liga" to 0, "clig" to 0, "kern" to 0, "ss01" to 0),
            nativeSettings(fixture.settingsAt(2)))
        assertEquals(nativeSettings(fixture.settingsAt(0)), nativeSettings(fixture.settingsAt(3)))
        assertEquals(emptyList(), fixture.model("reset"))
        assertEquals(listOf(CssFontFeatureSetting("liga", 0), CssFontFeatureSetting("ss01", 4294967296L)),
            fixture.model("override"))
    }

    private fun nativeSettings(encoded: String): Map<String, Int> =
        FontFeature.parseW3(encoded).associate { it.tag to it.value }

    private fun fixture(body: String, css: String): Fixture {
        var result: Fixture? = null
        val base = "html,body,p{margin:0;padding:0}body{font:18px/28px serif}"
        withEpubBook(progressBookEntries(listOf(body), base + css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseLineHeight = null)
            val pages = paginateChapterWithImageMetadata(chapter, styled, 700, 300, measurer,
                trimTextEdges = false, checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication)
            result = Fixture(styled, pages.single().lines.single().textLayout)
        }
        return assertNotNull(result)
    }

    private data class Fixture(val styled: StyledElement, val layout: TextLayoutResult) {
        fun model(id: String): List<CssFontFeatureSetting> {
            fun find(node: StyledElement): StyledElement? = if (node.attributes["id"] == id) node else
                node.children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { find(it) }
            return assertNotNull(find(styled)).style.fontFeatureSettings
        }

        fun settingsAt(offset: Int): String {
            val input = layout.layoutInput
            var settings = input.style.fontFeatureSettings
            for (span in input.text.spanStyles) if (span.start <= offset && span.end > offset) {
                span.item.fontFeatureSettings?.let { settings = it }
            }
            return assertNotNull(settings)
        }
    }
}
