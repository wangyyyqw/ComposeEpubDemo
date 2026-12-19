package dev.composeepub.demo.ui

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubFont
import dev.composeepub.demo.layout.FontRunResolver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BookFontStretchTest {
    @Test
    fun `同宽重复解析复用族而不同宽分离且旧族投影保留原宽`() {
        val fixture = Fixture()
        val lease = fixture.lease()
        val resolver = assertIs<FontRunResolver>(lease.resolve)
        try {
            val narrow = assertNotNull(resolver.resolve(listOf("Primary"), 75f))
            assertSame(narrow, resolver.resolve(listOf("pRiMaRy"), 75f))
            val wide = assertNotNull(resolver.resolve(listOf("Primary"), 125f))
            assertNotSame(narrow, wide)
            val projected = resolver.facesFor(narrow, FontWeight.Normal, FontStyle.Normal).first()
            assertTrue(projected.covers('A'.code))
            assertSame(narrow, projected.family())
            assertSame(wide, resolver.facesFor(wide, FontWeight.Normal, FontStyle.Normal).first().family())
            val normal = assertNotNull(resolver(listOf("Primary")))
            assertSame(normal, resolver.resolve(listOf("Primary"), 100f))
            assertEquals(listOf(75f, 125f, 100f), fixture.chains.map { it.stretch })
            assertEquals(3, lease.resolutions.size)
            assertEquals(listOf("font.ttf"), fixture.reads)
            assertEquals(1, fixture.loads)
            assertEquals(1, lease.sourceBytes.size)
            val base = fixture.chains.first().facesFor(FontWeight.Normal, FontStyle.Normal).first()
            for (chain in fixture.chains) assertSame(base, chain.facesFor(FontWeight.Normal, FontStyle.Normal).first())
        } finally { lease.close(); fixture.fonts.close() }
    }

    @Test
    fun `不同宽度及章节lease共享基底并在最后关闭时释放`() {
        val fixture = Fixture()
        val first = fixture.lease()
        val second = fixture.lease()
        val firstResolver = assertIs<FontRunResolver>(first.resolve)
        try {
            assertNotNull(firstResolver.resolve(listOf("Primary"), 75f))
            assertNotNull(firstResolver.resolve(listOf("Primary"), 125f))
            assertNotNull(assertIs<FontRunResolver>(second.resolve).resolve(listOf("Primary"), 125f))
            assertEquals(listOf("font.ttf"), fixture.reads)
            assertEquals(1, fixture.loads)
            assertEquals(first.sourceBytes, second.sourceBytes)
            first.close()
            assertEquals(0, fixture.releases)
            assertTrue(first.sourceBytes.isEmpty())
            assertFailsWith<IllegalStateException> { firstResolver.resolve(listOf("Primary"), 75f) }
            assertFailsWith<IllegalStateException> { firstResolver.resolve(listOf("Primary"), 125f) }
            first.close()
            second.close()
            assertEquals(1, fixture.releases)
            assertTrue(second.sourceBytes.isEmpty())
        } finally { first.close(); second.close(); fixture.fonts.close() }
        assertEquals(1, fixture.releases)
    }

    @Test
    fun `依赖指纹区分相同诊断的字体宽度且重复查询不多读字节`() {
        val fixture = Fixture()
        val narrow = fixture.lease()
        val wide = fixture.lease()
        try {
            val narrowResolver = assertIs<FontRunResolver>(narrow.resolve)
            assertNotNull(narrowResolver.resolve(listOf("Primary"), 75f))
            assertNotNull(assertIs<FontRunResolver>(wide.resolve).resolve(listOf("Primary"), 125f))
            assertEquals(narrow.resolutions, wide.resolutions)
            assertEquals(narrow.sourceBytes, wide.sourceBytes)
            assertNotEquals(narrow.layoutDependency, wide.layoutDependency)
            val dependency = narrow.layoutDependency
            repeat(3) { assertNotNull(narrowResolver.resolve(listOf("Primary"), 75f)) }
            assertSame(dependency, narrow.layoutDependency)
            assertEquals(1, narrow.resolutions.size)
            assertNotNull(narrowResolver.resolve(listOf("Primary"), 125f))
            assertNotEquals(dependency, narrow.layoutDependency)
            assertEquals(listOf("font.ttf"), fixture.reads)
            assertEquals(1, fixture.loads)
        } finally { narrow.close(); wide.close(); fixture.fonts.close() }
    }

    /** 只探测公共身份及共享；原生 wdth 塑形由桌面入口回归验证。 */
    private class Fixture {
        val reads = mutableListOf<String>()
        val chains = mutableListOf<BookFontChain>()
        var loads = 0
        var releases = 0
        val fonts = BookFonts(buildChain = { chain ->
            chains += chain
            FontFamily(ProbeFont(FontWeight.Normal, FontStyle.Normal))
        }, systemFont = { _, _, _ -> null }) { request ->
            loads++
            LoadedBookFont(ProbeFont(request.weight, request.style)) { releases++ }.also {
                it.covers = { point -> point == 'A'.code }
            }
        }
        private val chapter = StyledChapter(
            StyledElement("body", emptyMap(), CssStyle(), emptyList()),
            listOf(CssFontFace("Primary", listOf(CssFontSource.Resource("font.ttf")))),
        )

        fun lease() = fonts.chapterLease(chapter) { path ->
            reads += path
            EpubFont(path, "font/ttf", byteArrayOf(0, 1, 2))
        }
    }

    private class ProbeFont(override val weight: FontWeight, override val style: FontStyle) : Font
}
