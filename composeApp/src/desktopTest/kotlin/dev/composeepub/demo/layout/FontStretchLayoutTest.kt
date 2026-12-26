package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssListStyleType
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FontStretchLayoutTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `字体简写小型大写与窄体和关闭连字分别进入正式测量`() {
        val text = "Abc ffi"
        val content = "<p class='caps'>$text</p><p class='narrow'>$text</p>" +
            "<p class='off'>$text</p><p>$text</p>"
        val result = layout(content, ".caps{font-variant:small-caps}.narrow{font-stretch:condensed}" +
            ".off{font-variant-ligatures:none;font-feature-settings:'liga' 0}")
        val page = result.pages.single()
        val (caps, narrow, off, control) = page.lines.map { it.textLayout.layoutInput.style }
        assertEquals(text.repeat(4), page.sourceText)
        assertEquals("smcp", caps.fontFeatureSettings)
        assertEquals(setOf("liga 0", "clig 0"), off.fontFeatureSettings.orEmpty().split(", ").toSet())
        assertEquals("", control.fontFeatureSettings.orEmpty())
        assertTrue(result.resolver.requests.any { it.second == 75f })
        assertEquals(FontFamily.Serif, narrow.fontFamily)
        assertEquals(FontFamily.SansSerif, control.fontFamily)
    }

    @Test
    fun `正式同段宽度切换进入字形测量且回到原宽复用正确字体`() {
        val f = layout("<p>iiii<span style='font-stretch:125%'>iiii</span>iiii</p>", "p{font-stretch:75%}")
        val line = f.pages.single().lines.single()
        val input = line.textLayout.layoutInput
        assertEquals("iiiiiiiiiiii", f.pages.single().sourceText)
        assertEquals(18.sp, input.style.fontSize)
        assertEquals(FontFamily.Serif, input.style.fontFamily)
        val narrow = line.textLayout.getBoundingBox(0).width
        val wide = line.textLayout.getBoundingBox(4).width
        assertTrue(wide > narrow, "不同宽度身份必须进入实际字宽")
        assertEquals(narrow, line.textLayout.getBoundingBox(8).width, .001f)
        assertEquals(FontFamily.Monospace, input.text.spanStyles.last { it.start <= 4 && it.end > 4 }.item.fontFamily)
        assertEquals(1, f.resolver.requests.count { it.second == 75f })
        assertEquals(1, f.resolver.requests.count { it.second == 125f })
    }

    @Test
    fun `正式注音沿用各自owner宽度而非段落基础字体`() {
        val f = layout("<p><ruby>i<rt style='font-stretch:125%'>iiii</rt></ruby>" +
            "<ruby>i<rt>iiii</rt></ruby></p>", "p{font-stretch:75%}rt{font-size:9px}")
        val rubies = f.pages.single().rubies
        assertEquals(2, rubies.size)
        assertEquals("ii", f.pages.single().sourceText)
        assertEquals(listOf(FontFamily.Monospace, FontFamily.Serif), rubies.map { it.layout.layoutInput.style.fontFamily })
        assertTrue(rubies.all { it.layout.layoutInput.style.fontSize == 9.sp })
        assertTrue(rubies.first().layout.getLineRight(0) > rubies.last().layout.getLineRight(0))
    }

    @Test
    fun `着重号宽度缓存独立且相同宽度复用原标记`() {
        val f = layout("<p>i<span style='font-stretch:125%'>i</span>i</p>",
            "p{font-stretch:75%;text-emphasis:'i'}")
        val runs = f.pages.single().lines.single().emphasisRuns
        assertEquals(3, runs.size)
        val marks = runs.map { assertNotNull(it.item.mark) }
        assertSame(marks.first(), marks.last())
        assertNotSame(marks.first(), marks[1])
        assertEquals(listOf(FontFamily.Serif, FontFamily.Monospace, FontFamily.Serif),
            marks.map { it.layout.layoutInput.style.fontFamily })
        assertTrue(marks[1].layout.getLineRight(0) > marks.first().layout.getLineRight(0))
    }

    @Test
    fun `文字和几何列表标记共用列表项宽度字体`() {
        val f = layout("<ol><li style='font-stretch:75%'>i</li><li style='font-stretch:125%'>i</li></ol>" +
            "<ul><li style='font-stretch:125%'>i</li><li class='custom' style='font-stretch:75%'>i</li></ul>",
            ".custom{list-style:'iiii'}")
        val markers = f.pages.single().lines.map { assertNotNull(it.listMarker) }
        assertEquals(listOf("1.", "2.", "•", "iiii"), markers.map { it.text })
        assertEquals(listOf(FontFamily.Serif, FontFamily.Monospace, FontFamily.Monospace, FontFamily.Serif),
            markers.map { it.layout.layoutInput.style.fontFamily })
        assertNull(markers[0].shape)
        assertNull(markers[1].shape)
        assertEquals(CssListStyleType.Disc, markers[2].shape)
        assertNull(markers[3].shape)
        assertTrue(markers[1].layout.getBoundingBox(0).width > markers[0].layout.getBoundingBox(0).width)
        assertEquals("iiii", f.pages.single().sourceText)
    }

    @Test
    fun `正式标记共用列表项调整字号且行内覆盖不改变标记根基准`() {
        val image = ImageBitmap(8, 4)
        val f = layout("<ol><li>i<span style='font-size:9px;font-size-adjust:0'>i</span></li></ol>" +
            "<ul><li>i</li><li style='list-style:circle'>i</li><li style='list-style:square'>i</li>" +
            "<li class='custom'>i</li><li class='image'>i</li></ul>",
            "li{font-stretch:75%;font-size-adjust:.75}.custom{list-style:'•'}" +
                ".image{font-stretch:125%;list-style-image:url(marker.png)}", .6f, image)
        val lines = f.pages.single().lines
        val markers = lines.map { assertNotNull(it.listMarker) }
        assertEquals(listOf("1.", "•", "○", "▪", "•", "•"), markers.map { it.text })
        assertEquals(listOf(null, CssListStyleType.Disc, CssListStyleType.Circle,
            CssListStyleType.Square, null, CssListStyleType.Disc), markers.map { it.shape })
        for (line in lines) {
            val input = line.textLayout.layoutInput
            val marker = assertNotNull(line.listMarker).layout.layoutInput.style
            assertTrue(input.style.fontSize.isSp)
            assertEquals(22.5f, input.style.fontSize.value, .0001f)
            assertTrue(marker.fontSize.isSp)
            assertEquals(22.5f, marker.fontSize.value, .0001f)
            assertEquals(30.sp, marker.lineHeight)
        }
        val input = lines.first().textLayout.layoutInput
        val small = input.text.spanStyles.last { it.start <= 1 && it.end > 1 && it.item.fontSize.isEm }
        assertEquals(9f / input.style.fontSize.value, small.item.fontSize.value, .0001f)
        assertSame(image, markers.last().image)
        assertEquals(FontFamily.Monospace, markers.last().layout.layoutInput.style.fontFamily)
        assertEquals("iiiiiii", f.pages.single().sourceText)
    }

    private fun layout(body: String, css: String, xHeightRatio: Float? = null, image: ImageBitmap? = null): Fixture {
        val resolver = WidthResolver(xHeightRatio)
        val base = "html,body,p,ol,ul,li{margin:0;padding:0}body{font:18px/30px StretchIdentity} "
        var pages = emptyList<ReaderPage>()
        withEpubBook(progressBookEntries(listOf(body), base + css)) { book ->
            val chapter = book.loadChapter(0)
            pages = paginateChapterWithImageMetadata(chapter, styleChapter(chapter, baseLineHeight = null),
                360, 600, measurer, fontFamilyFor = resolver, trimTextEdges = false, checkCancellation = {},
                layoutContract = ChapterLayoutContract.FrozenPublication,
                imageFor = { path -> image?.takeIf { path == "marker.png" } })
        }
        return Fixture(pages, resolver)
    }

    private data class Fixture(val pages: List<ReaderPage>, val resolver: WidthResolver)

    /** 用真实不同的字体宽度区分原生实例，验证正式测量没有串用宽度身份。 */
    private class WidthResolver(private val ratio: Float? = null) : FontRunResolver {
        val requests = mutableListOf<Pair<List<String>, Float>>()
        override val supportsFontRuns = true

        override fun invoke(names: List<String>): FontFamily = resolve(names, 100f)

        override fun resolve(names: List<String>, stretch: Float): FontFamily {
            requests += names.toList() to stretch
            return when (stretch) {
                75f -> FontFamily.Serif
                125f -> FontFamily.Monospace
                else -> FontFamily.SansSerif
            }
        }

        override fun clusterEnds(text: String): List<Int> = text.indices.map { it + 1 }

        override fun facesFor(family: FontFamily, weight: FontWeight, style: FontStyle): List<FontRunFace> =
            listOf(FontRunFace({ family }, { true }))

        override fun xHeightRatio(families: List<String>, weight: FontWeight, style: FontStyle): Float? = ratio
    }
}
