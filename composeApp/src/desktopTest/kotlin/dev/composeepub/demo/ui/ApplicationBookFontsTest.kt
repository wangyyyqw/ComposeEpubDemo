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
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ApplicationBookFontsTest {
    @Test
    fun `无face空声明及别名按需共享应用来源并逐项记录未支持系统族`() {
        val fixture = ApplicationFontTracker()
        val first = fixture.fonts.chapterLease(applicationChapter()) { error("默认字体不能读取EPUB") }
        val second = fixture.fonts.chapterLease(applicationChapter()) { error("默认字体不能读取EPUB") }
        assertTrue(first.sourceBytes.isEmpty())
        assertNotNull(first.resolve(emptyList()))
        assertNotNull(second.resolve(listOf("思源宋体")))
        assertEquals(1, fixture.loads)
        assertEquals(first.sourceBytes, second.sourceBytes)
        assertEquals(FontSourceDomain.Application, first.sourceBytes.keys.single().domain)
        assertEquals(listOf("builtin_hei", "noto serif cjk sc", "noto sans cjk sc"), first.resolutions.single().unresolved)
        first.close()
        first.close()
        assertEquals(0, fixture.releases)
        second.close()
        assertEquals(1, fixture.releases)
        fixture.fonts.close()
        assertEquals(1, fixture.releases)
        assertFailsWith<IllegalStateException> { first.resolve(emptyList()) }
    }

    @Test
    fun `书内同名别名先匹配且追加同名builtin仍属于应用来源`() {
        val fixture = ApplicationFontTracker()
        val lease = fixture.fonts.chapterLease(applicationChapter("宋体")) { EpubFont(it, "font/ttf", applicationSfnt(2)) }
        val family = assertNotNull(lease.resolve(listOf("宋体")))
        assertEquals(FontFamily(ApplicationTestFont(2, FontWeight.Normal, FontStyle.Normal)), family)
        assertEquals(setOf(FontSourceDomain.Book), lease.sourceBytes.keys.mapTo(hashSetOf()) { it.domain })
        lease.close()
        fixture.fonts.close()
    }

    @Test
    fun `应用与书内同路径不碰撞且逐族faces及样式传给builder`() {
        var chain: BookFontChain? = null
        val fixture = ApplicationFontTracker { chain = it; FontFamily.Cursive }
        val root = StyledElement("body", emptyMap(), CssStyle(fontWeight = 523, italic = true), listOf(
            StyledElement("span", emptyMap(), CssStyle(fontWeight = 700), emptyList()),
        ))
        val lease = fixture.fonts.chapterLease(applicationChapter("正文").copy(root = root)) {
            EpubFont(it, "font/ttf", applicationSfnt(2))
        }
        assertSame(FontFamily.Cursive, lease.resolve(listOf("正文", "serif")))
        assertEquals(listOf(listOf(2), listOf(1)), assertNotNull(chain).families.map { faces -> faces.map { (it as ApplicationTestFont).id } })
        assertEquals(setOf(FontWeight(523) to FontStyle.Italic, FontWeight(700) to FontStyle.Normal), assertNotNull(chain).styles)
        assertEquals(2, lease.sourceBytes.size)
        assertEquals(setOf("shared.ttf"), lease.sourceBytes.keys.mapTo(hashSetOf()) { it.path })
        assertEquals(setOf(FontSourceDomain.Book, FontSourceDomain.Application), lease.sourceBytes.keys.mapTo(hashSetOf()) { it.domain })
        assertEquals(58L, ChapterCacheBudget().usage(mapOf(0 to ChapterPayloadEstimate(0, lease.sourceBytes),
            1 to ChapterPayloadEstimate(0, lease.sourceBytes)), emptySet()).estimatedBytes)
        lease.close()
        fixture.fonts.close()
        assertEquals(2, fixture.releases)
    }

    @Test
    fun `generic中间屏障不加载后续书内或应用来源`() {
        val fixture = ApplicationFontTracker { error("中间generic不能组链") }
        val lease = fixture.fonts.chapterLease(applicationChapter("正文", "补字")) {
            EpubFont(it, "font/ttf", applicationSfnt(2))
        }
        assertNotNull(lease.resolve(listOf("正文", "system-ui", "补字")))
        assertEquals(setOf(FontSourceDomain.Book), lease.sourceBytes.keys.mapTo(hashSetOf()) { it.domain })
        assertEquals(listOf("补字", "builtin_song"), lease.resolutions.single().unattempted)
        lease.close()
        fixture.fonts.close()
    }

    @Test
    fun `书内builtin同名来源之后仍有独立应用默认来源`() {
        var chain: BookFontChain? = null
        val fixture = ApplicationFontTracker { chain = it; FontFamily.Cursive }
        val lease = fixture.fonts.chapterLease(applicationChapter("builtin_song")) {
            EpubFont(it, "font/ttf", applicationSfnt(2))
        }
        assertSame(FontFamily.Cursive, lease.resolve(listOf("builtin_song")))
        assertEquals(listOf(listOf(2), listOf(1)), assertNotNull(chain).families.map { faces -> faces.map { (it as ApplicationTestFont).id } })
        assertEquals(2, lease.sourceBytes.size)
        lease.close()
        fixture.fonts.close()
    }

    @Test
    fun `显式serif回退保留书内builtin与应用字体两域链`() {
        var chain: BookFontChain? = null
        var bookReads = 0
        val fixture = ApplicationFontTracker { chain = it; FontFamily.Cursive }
        val lease = fixture.fonts.chapterLease(applicationChapter("builtin_song")) {
            bookReads++
            EpubFont(it, "font/ttf", applicationSfnt(2))
        }
        try {
            val family = lease.resolve(listOf("builtin_song", "serif"))
            val actual = assertNotNull(chain, "显式serif必须保留独立应用来源并触发两域组链")
            assertSame(FontFamily.Cursive, family)
            assertEquals(listOf(listOf(2), listOf(1)), actual.families.map { faces -> faces.map { (it as ApplicationTestFont).id } })
            assertEquals(1, bookReads)
            assertEquals(2, fixture.loads)
            assertEquals(2, lease.sourceBytes.size)
            assertEquals(setOf(FontSourceDomain.Book, FontSourceDomain.Application), lease.sourceBytes.keys.mapTo(hashSetOf()) { it.domain })
        } finally { lease.close(); fixture.fonts.close() }
        assertEquals(2, fixture.releases)
    }

    @Test
    fun `未使用的书内builtin不能劫持仅声明的serif`() {
        var bookReads = 0
        val fixture = ApplicationFontTracker()
        val lease = fixture.fonts.chapterLease(applicationChapter("builtin_song")) {
            bookReads++
            EpubFont(it, "font/ttf", applicationSfnt(2))
        }
        try {
            val family = lease.resolve(listOf("serif"))
            assertEquals(0, bookReads, "仅声明serif不得读取未匹配原声明的书内builtin_song")
            assertEquals(FontFamily(ApplicationTestFont(1, FontWeight.Normal, FontStyle.Normal)), family)
            assertEquals(1, fixture.loads)
            assertEquals(FontSourceDomain.Application, lease.sourceBytes.keys.single().domain)
        } finally { lease.close(); fixture.fonts.close() }
        assertEquals(1, fixture.releases)
    }

    @Test
    fun `黑体不误加载宋体而未知名称如实记录并使用默认回退`() {
        val fixture = ApplicationFontTracker()
        val lease = fixture.fonts.chapterLease(applicationChapter()) { null }
        assertSame(FontFamily.SansSerif, lease.resolve(listOf("黑体")))
        assertEquals(0, fixture.loads)
        assertEquals(listOf("builtin_hei", "pingfang sc", "heiti sc", "noto sans cjk sc", "source han sans sc", "microsoft yahei"),
            lease.resolutions.single().unresolved)
        assertNotNull(lease.resolve(listOf("宋体黑")))
        assertEquals(1, fixture.loads)
        assertTrue("宋体黑" in lease.resolutions.last().unresolved)
        lease.close()
        fixture.fonts.close()
    }

    @Test
    fun `取消不缓存失败而普通坏来源仅在存活lease间复用`() {
        val bytes = applicationSfnt(1)
        var reads = 0
        val cancellation = CancellationException("读取取消")
        val fonts = BookFonts(ApplicationFontSupply(listOf(applicationAsset(bytes))) { reads++; throw cancellation }) { error("不能加载") }
        val first = fonts.chapterLease(applicationChapter()) { null }
        assertSame(cancellation, assertFailsWith<CancellationException> { first.resolve(emptyList()) })
        first.close()
        val second = fonts.chapterLease(applicationChapter()) { null }
        assertFailsWith<CancellationException> { second.resolve(emptyList()) }
        assertEquals(2, reads)
        second.close()
        fonts.close()
        val invalid = BookFonts(ApplicationFontSupply(listOf(applicationAsset(bytes))) { reads++; null }) { error("不能加载") }
        val leases = List(2) { invalid.chapterLease(applicationChapter()) { null } }
        leases.forEach { assertNull(it.resolve(emptyList())) }
        assertEquals(3, reads)
        leases.forEach { it.close() }
        invalid.close()
    }
}

private class ApplicationFontTracker(builder: BookFontChainBuilder? = null) {
    var loads = 0
    var releases = 0
    private val bytes = applicationSfnt(1)
    val fonts = BookFonts(ApplicationFontSupply(listOf(applicationAsset(bytes))) { bytes }, builder) { request ->
        loads++
        LoadedBookFont(ApplicationTestFont(request.bytes.last().toInt(), request.weight, request.style)) { releases++ }
    }
}

private data class ApplicationTestFont(val id: Int, override val weight: FontWeight, override val style: FontStyle) : Font

private fun applicationChapter(vararg families: String) = StyledChapter(
    StyledElement("body", emptyMap(), CssStyle(), emptyList()),
    families.map { CssFontFace(it, listOf(CssFontSource.Resource("shared.ttf"))) },
)
