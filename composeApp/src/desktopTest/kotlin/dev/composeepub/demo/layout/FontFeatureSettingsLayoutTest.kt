package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.skia.FontFeature
import org.junit.Assume.assumeTrue

class FontFeatureSettingsLayoutTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `正式正文继承特性而normal子跨度显式清除父特性`() {
        val page = layout("<p>i<span>i</span><span class='reset'>i</span>" +
            "<span class='override'>i</span>i</p>",
            "p{font-feature-settings:'liga' 0,'kern' 0}.reset{font-feature-settings:normal}" +
                ".override{font-feature-settings:'liga' 1}").single()
        val result = page.lines.single().textLayout
        assertEquals(mapOf("kern" to 0, "liga" to 0), features(result.layoutInput.style.fontFeatureSettings))
        assertEquals(listOf(mapOf("kern" to 0, "liga" to 0), mapOf("kern" to 0, "liga" to 0),
            emptyMap(), mapOf("liga" to 1), mapOf("kern" to 0, "liga" to 0)),
            (0..4).map { features(effectiveFeatures(result, it)) })
        assertEquals("", effectiveFeatures(result, 2))
        assertEquals("iiiii", page.sourceText)
    }

    @Test
    fun `作者特性最后覆盖caps连字与字偶距生成值`() {
        val page = layout("<p>office</p>", "p{font-variant-caps:all-small-caps;" +
            "font-variant-ligatures:none;font-kerning:none;" +
            "font-feature-settings:'smcp' 0,'liga' 1,'kern' 1,'clig' 1,'AB_1' 2}").single()
        val result = page.lines.single().textLayout
        val expected = mapOf("smcp" to 0, "c2sc" to 1, "liga" to 1, "clig" to 1, "kern" to 1, "AB_1" to 2)
        assertEquals(expected, features(result.layoutInput.style.fontFeatureSettings))
        assertEquals(expected, features(effectiveFeatures(result, 0)))
        assertEquals("office", page.sourceText)
    }

    @Test
    fun `连字none改变正式字形宽度而作者开关可恢复`() {
        assumeTrue("真实连字宽度验收使用 macOS 离线字体", System.getProperty("os.name").startsWith("Mac", true))
        val file = File(System.getenv("COMPOSE_EPUB_FEATURE_FONT") ?: "/System/Library/Fonts/Supplemental/STIXTwoText.ttf")
        assertTrue(file.isFile, "离线连字字体缺失：$file")
        val family = FontFamily(Font("字体特性连字验收", file.readBytes(), FontWeight.Normal, FontStyle.Normal))
        val text = "office affinity fi fl"
        val pages = layout("<p>$text</p><p class='none'>$text</p><p class='restored'>$text</p>",
            "p{font-size:36px;line-height:48px}.none,.restored{font-variant-ligatures:none}" +
                ".restored{font-feature-settings:'liga' 1,'clig' 1}", family)
        val lines = pages.single().lines
        assertEquals(3, lines.size)
        val widths = lines.map { it.textLayout.multiParagraph.getLineWidth(0) }
        assertTrue(widths[1] > widths[0] + .1f, "关闭常用连字必须进入最终字形测量")
        assertEquals(widths[0], widths[2], .001f)
        assertEquals(mapOf("liga" to 0, "clig" to 0), features(lines[1].textLayout.layoutInput.style.fontFeatureSettings))
        assertEquals(mapOf("liga" to 1, "clig" to 1), features(lines[2].textLayout.layoutInput.style.fontFeatureSettings))
    }

    @Test
    fun `列表标记共用根字体特性并接受normal清除`() {
        val page = layout("<ol><li>ffi</li><li class='plain'>ffi</li></ol>",
            "li{font-variant-ligatures:none;font-kerning:none;font-feature-settings:'liga' 1}" +
                ".plain{font-variant-ligatures:normal;font-kerning:auto;font-feature-settings:normal}").single()
        val markers = page.lines.map { assertNotNull(it.listMarker) }
        assertEquals(mapOf("liga" to 1, "clig" to 0, "kern" to 0),
            features(markers.first().layout.layoutInput.style.fontFeatureSettings))
        assertEquals("", markers.last().layout.layoutInput.style.fontFeatureSettings)
        for ((line, marker) in page.lines.zip(markers)) {
            assertEquals(line.textLayout.layoutInput.style.fontFeatureSettings, marker.layout.layoutInput.style.fontFeatureSettings)
        }
        assertEquals("ffiffi", page.sourceText)
    }

    @Test
    fun `着重号继承作者特性后追加ruby且缓存区分特性`() {
        val page = layout("<p>i<span class='plain'>i</span>i</p>",
            "p{text-emphasis:'i';font-variant-ligatures:none;font-feature-settings:'ss01' 1,'ruby' 0}" +
                ".plain{font-variant-ligatures:normal;font-feature-settings:normal}").single()
        val marks = page.lines.single().emphasisRuns.map { assertNotNull(it.item.mark) }
        assertEquals(3, marks.size)
        assertSame(marks.first(), marks.last())
        assertNotSame(marks.first(), marks[1])
        assertEquals(mapOf("liga" to 0, "clig" to 0, "ss01" to 1, "ruby" to 1),
            features(marks.first().layout.layoutInput.style.fontFeatureSettings))
        assertEquals(mapOf("ruby" to 1), features(marks[1].layout.layoutInput.style.fontFeatureSettings))
        assertEquals("iii", page.sourceText)
    }

    @Test
    fun `注音和竖排合并样式均保留继承并清除normal特性`() {
        val ruby = layout("<p><ruby>山<rt>fi</rt></ruby><ruby>川<rt class='plain'>fi</rt></ruby></p>",
            "p{font-feature-settings:'liga' 0}.plain{font-feature-settings:normal}").single()
        assertEquals(listOf(mapOf("liga" to 0), emptyMap()),
            ruby.rubies.map { features(it.layout.layoutInput.style.fontFeatureSettings) })
        val vertical = layout("<p>山<span class='plain'>川</span><span>日</span></p>",
            "p{writing-mode:vertical-rl;text-orientation:upright;height:180px;font-feature-settings:'liga' 0}" +
                ".plain{font-feature-settings:normal}").single()
        val glyphs = vertical.lines.flatMap { it.verticalGlyphs }
        assertEquals(listOf("山", "川", "日"), glyphs.map { it.layout.layoutInput.text.text })
        assertEquals(listOf(mapOf("liga" to 0), emptyMap(), mapOf("liga" to 0)),
            glyphs.map { features(it.layout.layoutInput.style.fontFeatureSettings) })
        assertEquals("山川日", vertical.sourceText)
    }

    @Test
    fun `特性或连字差异关闭整段自动字距而等价排序保持`() {
        val body = "<p>中A<span>文B</span>中A</p>"
        for (declaration in listOf("font-feature-settings:'liga' 0", "font-variant-ligatures:none")) {
            val css = "p{letter-spacing:1.5px;text-autospace:normal}span{$declaration}"
            val spaced = layout(body, css).single().lines.single()
            val plain = layout(body, "$css p{text-autospace:none}").single().lines.single()
            assertEquals(plain.rect.width, spaced.rect.width, .001f, declaration)
            assertTrue(spaced.textLayout.layoutInput.text.spanStyles.none { it.item.letterSpacing.value == 3.75f }, declaration)
            assertTrue(spaced.textLayout.layoutInput.text.spanStyles.any { it.item.letterSpacing.value == 1.5f }, declaration)
        }
        val equal = layout(body, "p{letter-spacing:1.5px;text-autospace:normal;font-feature-settings:'kern' 0,'liga' 1}" +
            "span{font-feature-settings:'liga' 1,'kern' 0}").single().lines.single()
        assertTrue(equal.textLayout.layoutInput.text.spanStyles.any { it.item.letterSpacing.value == 3.75f })
    }

    private fun layout(body: String, css: String, family: FontFamily? = null): List<ReaderPage> {
        val base = "html,body,p,ol,ul,li{margin:0;padding:0}body{font:18px/30px serif} "
        var pages = emptyList<ReaderPage>()
        withEpubBook(progressBookEntries(listOf(body), base + css)) { book ->
            val chapter = book.loadChapter(0)
            pages = paginateChapterWithImageMetadata(chapter, styleChapter(chapter, baseLineHeight = null),
                640, 1200, measurer, fontFamilyFor = { family }, trimTextEdges = false, checkCancellation = {},
                layoutContract = ChapterLayoutContract.FrozenPublication)
        }
        return pages
    }

    private fun effectiveFeatures(result: TextLayoutResult, offset: Int): String? {
        val input = result.layoutInput
        return input.text.spanStyles.filter { it.start <= offset && it.end > offset }
            .fold(input.style.toSpanStyle()) { style, range -> style.merge(range.item) }.fontFeatureSettings
    }

    private fun features(value: String?): Map<String, Int> = FontFeature.parseW3(value.orEmpty()).associate { feature ->
        val tag = listOf(24, 16, 8, 0).map { ((feature._tag ushr it) and 255).toChar() }.joinToString("")
        tag to feature.value
    }
}
