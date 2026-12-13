package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.parseFontFace
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.css.unicodeRanges
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubFootnoteDisplayContent
import dev.composeepub.demo.epub.EpubFootnoteParagraph
import dev.composeepub.demo.epub.EpubFootnoteRun
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.FontSubsetResolver
import dev.composeepub.demo.layout.ListMarkerLayout
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.fontCoverage
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BookFontSubsetsTest {
    @Test
    fun `通配符列表补充平面及非法重复声明按整条描述符处理`() {
        fun ranges(value: String) = assertNotNull(parseFontFace(
            "OPS/book.css", "font-family:Split;src:url(a.ttf);unicode-range:$value",
        )).copy().unicodeRanges
        assertEquals(listOf(0..255, 0x4e00..0x4eff, 0x20000..0x20000),
            ranges("U+4E??,u+0000-0080,U+81-FF,U+20000;unicode-range:bad"))
        for (invalid in listOf("U+FF-0", "U+4?0?", "U+110000", "U+0-110000", "U+??????", "U+1?????", "U+0-FF, bad")) {
            assertNull(ranges(invalid), invalid)
        }
        val covers = assertNotNull(fontCoverage(syntheticTrueTypeFont()))
        assertTrue(covers('甲'.code))
        assertFalse(covers('乙'.code))
        assertFalse(covers(0x20000))
    }

    @Test
    fun `真实EPUB仅按需读取重叠分片且先选字重再查实际字形`() {
        val faces = listOf("early" to "U+0-FF", "cjk" to "U+75??", "heavy" to "U+75??;font-weight:700",
            "later" to "U+41", "unused" to "U+20000")
        withSubsets("A甲", faces) { fixture ->
            val page = fixture.page()
            assertEquals("A甲", page.sourceText)
            assertEquals(setOf("later", "cjk"), fixture.loaded.keys)
            val line = page.lines.single().textLayout.layoutInput.text
            for ((offset, name) in listOf("later", "cjk").withIndex()) {
                assertTrue(line.spanStyles.any { it.start == offset && it.end == offset + 1 && it.item.fontFamily == fixture.loaded[name] })
            }
            val heavy = fixture.candidates(700)
            assertEquals(1, heavy.size)
            assertFalse(heavy.single().covers('A'.code))
            assertTrue("heavy" !in fixture.loaded)
            assertTrue(heavy.single().covers('甲'.code))
            assertFalse(heavy.single().covers('申'.code), "字库 cmap 未覆盖的字符必须继续回退")
            fixture.lease.close()
            assertFailsWith<IllegalStateException> { heavy.single().covers('甲'.code) }
            assertEquals(fixture.loaded.size, fixture.released)
        }
    }

    @Test
    fun `完整组合字簇优先同族后备且补充平面沿用原文坐标`() {
        val faces = listOf("whole" to "U+41,U+301", "latin" to "U+41-42", "mark" to "U+301", "extra" to "U+20000")
        withSubsets("A\u0301𠀀B", faces) { fixture ->
            fixture.coverAll = true
            val page = fixture.page()
            assertEquals("A\u0301𠀀B", page.sourceText)
            val line = page.lines.single()
            assertEquals(5, line.endOffset - line.firstOffset)
            val spans = line.textLayout.layoutInput.text.spanStyles
            for ((name, range) in mapOf("whole" to 0..2, "extra" to 2..4, "latin" to 4..5)) {
                val family = fixture.loaded.getValue(name)
                assertTrue(spans.any { it.start == range.first && it.end == range.last && it.item.fontFamily == family }, name)
            }
            assertFalse("mark" in fixture.loaded)
        }
    }

    @Test
    fun `脚注文本与列表标记按实际文字投影分片且共享章节租约`() {
        withSubsets("A甲", listOf("latin" to "U+41", "han" to "U+75??")) { fixture ->
            val style = CssStyle(fontFamilies = listOf("Split"))
            val note = EpubFootnoteDisplayContent(listOf(EpubFootnoteParagraph(style, listOf(EpubFootnoteRun("A甲", style)))))
            val footnote = projectReaderFootnoteText(note, fixture.lease.resolve) {}
            val marker = ListMarkerLayout(TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr),
                fixture.lease.resolve).prepare("A甲", null, style, null, null)
            for (text in listOf(footnote, marker.layout.layoutInput.text)) {
                assertEquals("A甲", text.text)
                for ((offset, name) in listOf("latin", "han").withIndex()) {
                    val family = fixture.loaded.getValue(name)
                    assertTrue(text.spanStyles.any { it.start == offset && it.end == offset + 1 && it.item.fontFamily == family })
                }
            }
            assertEquals(2, fixture.lease.sourceBytes.size)
        }
    }

    @Test
    fun `行内重选粗体禁止借常规字重无关分片`() {
        withSubsets("A<span style='font-weight:700'>甲</span>A",
            listOf("latin" to "U+41", "heavy" to "U+75??;font-weight:700", "unused" to "U+75??")) { fixture ->
            val page = fixture.page()
            assertEquals("A甲A", page.sourceText)
            val text = page.lines.single().textLayout.layoutInput.text
            assertEquals(setOf("latin", "heavy"), fixture.loaded.keys)
            assertTrue(text.spanStyles.any { it.start == 1 && it.end == 2 && it.item.fontFamily == fixture.loaded["heavy"] })
        }
    }

    private fun withSubsets(text: String, faces: List<Pair<String, String>>, test: (Fixture) -> Unit) {
        val css = faces.joinToString("") { (name, ranges) ->
            "@font-face{font-family:Split;src:url($name.ttf);unicode-range:$ranges}"
        } + "p{font:20px Split;text-autospace:no-autospace}"
        val entries = progressBookEntries(listOf("<p>$text</p>"), css).toMutableMap()
        val manifest = faces.joinToString("") { (name, _) ->
            entries["OPS/$name.ttf"] = syntheticTrueTypeFont()
            "<item id='$name' href='$name.ttf' media-type='font/ttf'/>"
        }
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString()
            .replace("</manifest>", "$manifest</manifest>").encodeToByteArray()
        withEpubBook(entries) { book ->
            val fixture = Fixture(book)
            try { test(fixture) } finally { fixture.lease.close(); fixture.fonts.close() }
        }
    }

    private class Fixture(book: EpubBook) {
        val loaded = mutableMapOf<String, FontFamily>()
        var released = 0
        var coverAll = false
        private var name = ""
        private val chapter = book.loadChapter(0)
        private val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
        val fonts = BookFonts { request ->
            val face = request.inMemory { id, bytes, weight, style, settings ->
                Font("$id:$name", bytes, weight, style, settings)
            }
            loaded[name] = FontFamily(face.font)
            LoadedBookFont(face.font) { face.release(); released++ }.also { if (coverAll) it.covers = { true } }
        }
        val lease = fonts.chapterLease(styled) { path ->
            name = path.substringAfterLast('/').substringBefore('.')
            book.readFont(path)
        }

        fun page() = paginateChapter(chapter, styled.root, 500, 300,
            TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve).single()

        fun candidates(weight: Int) = assertNotNull((lease.resolve as FontSubsetResolver).faces(
            CssStyle(fontFamilies = listOf("Split"), fontWeight = weight),
        ))
    }
}
