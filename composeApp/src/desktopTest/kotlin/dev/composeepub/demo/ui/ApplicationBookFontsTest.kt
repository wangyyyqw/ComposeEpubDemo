package dev.composeepub.demo.ui

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontFaceStyle
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.css.ComputedCss
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.withFirstLine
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
    private class SongFixture(regularAvailable: Boolean = true) {
        private val regular = applicationSfnt(1)
        private val bold = applicationSfnt(3)
        val reads = mutableListOf<String>()
        val supply = ApplicationFontSupply(listOf(
            applicationAsset(regular), applicationAsset(bold, "bold.ttf", weight = 700),
        )) { path ->
            reads += path
            if (path == "bold.ttf") bold else regular.takeIf { regularAvailable }
        }.also { it.assetsPool = AssetFontPool() }

        fun weights(chapter: StyledChapter): Set<Int> {
            val fonts = BookFonts(supply) { request ->
                LoadedBookFont(ApplicationTestFont(request.bytes.last().toInt(), request.weight, request.style)) {}
            }
            val lease = fonts.chapterLease(chapter) { null }
            try {
                assertNotNull(lease.resolve(listOf("宋体")))
                return lease.sourceBytes.keys.mapTo(mutableSetOf()) { it.weight.weight }
            } finally { lease.close(); fonts.close() }
        }
    }

    @Test
    fun `常规章省去粗体读取且后续粗体章仍加载双字重`() {
        val fixture = SongFixture()
        fixture.supply.fontWeightAdjustment = { 0 }
        val plain = applicationChapter()
        assertEquals(setOf(400), fixture.weights(plain))
        assertEquals(listOf("shared.ttf"), fixture.reads)
        val strong = StyledElement("strong", emptyMap(), CssStyle(fontWeight = 700), emptyList())
        assertEquals(setOf(400, 700), fixture.weights(plain.copy(root = plain.root.copy(children = listOf(strong)))))
        assertEquals(listOf("shared.ttf", "bold.ttf"), fixture.reads)
        assertEquals(setOf(400), fixture.weights(plain))
    }

    @Test
    fun `首字首行与生成内容及书内字体保留完整应用字族`() {
        val fixture = SongFixture()
        fixture.supply.fontWeightAdjustment = { 0 }
        val plain = applicationChapter()
        val bold = CssStyle(fontWeight = 700)
        val root = plain.root
        for (node in listOf(
            root.copy(firstLetterStyle = bold),
            root.copy(style = root.style.withFirstLine(ComputedCss(bold, null))),
            root.copy(source = StyledElementSource.Before),
            root.copy(style = CssStyle(italic = true)),
        )) assertEquals(setOf(400, 700), fixture.weights(plain.copy(root = node)))
        assertEquals(setOf(400, 700), fixture.weights(applicationChapter("作者字体")))
    }

    @Test
    fun `常规资源缺失时回退粗体且每章重新检查系统字重`() {
        val plain = applicationChapter()
        val missing = SongFixture(regularAvailable = false)
        missing.supply.fontWeightAdjustment = { 0 }
        assertEquals(setOf(700), missing.weights(plain))
        val fixture = SongFixture()
        assertEquals(setOf(400, 700), fixture.weights(plain))
        var adjustment = 0
        fixture.supply.fontWeightAdjustment = { adjustment }
        assertEquals(setOf(400), fixture.weights(plain))
        adjustment = 300
        assertEquals(setOf(400, 700), fixture.weights(plain))
    }

    @Test
    fun `同路径字体按本次内容登记缓存标识且归还后重验清单`() {
        var bytes = applicationSfnt(1)
        val asset = applicationAsset(bytes)
        val supply = ApplicationFontSupply(listOf(asset)) { bytes }
        val identities = mutableListOf<String>()
        val fonts = BookFonts(supply) { request ->
            request.inMemory { identity, data, weight, style, _ ->
                identities += identity
                ApplicationTestFont(data().last().toInt(), weight, style)
            }
        }
        val first = fonts.chapterLease(applicationChapter()) { null }
        assertNotNull(first.resolve(emptyList()))
        first.close()
        bytes = applicationSfnt(2)
        assertEquals(asset.byteCount, bytes.size.toLong())
        val second = fonts.chapterLease(applicationChapter()) { null }
        assertNull(second.resolve(emptyList()))
        second.close()
        val book = fonts.chapterLease(applicationChapter("书内")) { EpubFont(it, "font/ttf", bytes) }
        assertNotNull(book.resolve(listOf("书内")))
        val digest = applicationAsset(bytes).sha256
        assertEquals(digest, book.bookSourceDigest(book.sourceBytes.keys.single { it.domain == FontSourceDomain.Book }))
        assertEquals(listOf("epub:${asset.sha256}:false", "epub:$digest:false"), identities)
        book.close()
        fonts.close()
    }

    @Test
    fun `local宋保留声明400和700及斜体身份并共享真实应用字节与最后lease`() {
        val regular = applicationSfnt(1)
        val bold = applicationSfnt(3)
        val supply = ApplicationFontSupply(listOf(applicationAsset(regular), applicationAsset(bold, "bold.ttf", weight = 700))) {
            if (it == "shared.ttf") regular else bold
        }
        val requests = mutableListOf<BookFontRequest>()
        val chains = mutableListOf<BookFontChain>()
        var releases = 0
        var bookReads = 0
        val fonts = BookFonts(supply, { chains += it; FontFamily.Cursive }) { request ->
            requests += request
            LoadedBookFont(ApplicationTestFont(request.bytes.last().toInt(), request.weight, request.style)) { releases++ }
        }
        val sources = listOf(CssFontSource.Local("宋体"), CssFontSource.Resource("unused.ttf"))
        val styled = applicationChapter("builtin_song").copy(root = StyledElement("body", emptyMap(), CssStyle(fontWeight = 523, italic = true),
            listOf(400, 523, 700).map { StyledElement("span", emptyMap(), CssStyle(fontWeight = it), emptyList()) }), fontFaces = listOf(
            CssFontFace("声明宋", sources), CssFontFace("声明宋", sources, 700..700),
            CssFontFace("声明宋", sources, style = CssFontFaceStyle.Italic),
        ) + applicationChapter("builtin_song").fontFaces)
        val leases = List(2) { fonts.chapterLease(styled) { path ->
            assertEquals("shared.ttf", path); bookReads++; EpubFont(path, "font/ttf", applicationSfnt(2))
        } }
        try {
            leases.forEach { assertSame(FontFamily.Cursive, it.resolve(listOf("声明宋", "builtin_song"))) }
            val chain = chains.first()
            assertTrue(FontWeight(523) to FontStyle.Italic in chain.styles)
            assertTrue(FontWeight(523) to FontStyle.Normal in chain.styles)
            val local = chain.facesFor(FontWeight(523), FontStyle.Italic).first() as LocalBookFont
            assertEquals("声明宋", local.selection.family)
            assertEquals(400..400, local.selection.weight)
            assertEquals(CssFontFaceStyle.Italic, local.selection.style)
            assertEquals(listOf(400, 700), local.fonts.map { it.weight.weight })
            assertEquals(700..700, (chain.facesFor(FontWeight(523), FontStyle.Normal).first() as LocalBookFont).selection.weight)
            assertEquals(setOf(400..400, 700..700), leases.first().resolutions.single().locals.mapTo(hashSetOf()) { it.weight })
            assertTrue(leases.first().resolutions.single().locals.flatMap { it.sources }.all { it.domain == FontSourceDomain.Application })
            assertEquals(1, bookReads)
            assertEquals(3, requests.size)
            assertEquals(setOf(FontSourceDomain.Book, FontSourceDomain.Application), leases.first().sourceBytes.keys.mapTo(hashSetOf()) { it.domain })
            assertEquals(2, leases.first().sourceBytes.keys.count { it.path == "shared.ttf" })
            assertEquals(87L, leases.first().sourceBytes.values.sum())
            assertEquals(leases.first().sourceBytes, leases.last().sourceBytes)
            leases.first().close()
            assertEquals(0, releases)
            leases.last().close()
            assertEquals(3, releases)
        } finally { leases.forEach { it.close() }; fonts.close() }
        assertEquals(3, releases)
    }

    @Test
    fun `local黑不读应用宋且缺失字体local楷继续下一书内族`() {
        val fixture = ApplicationFontTracker()
        var bookReads = 0
        val chapter = applicationChapter("下一族").copy(fontFaces = listOf(
            CssFontFace("黑声明", listOf(CssFontSource.Local("黑体"), CssFontSource.Resource("unused.ttf"))),
            CssFontFace("楷声明", listOf(CssFontSource.Local("楷体"))),
        ) + applicationChapter("下一族").fontFaces)
        val lease = fixture.fonts.chapterLease(chapter) {
            assertEquals("shared.ttf", it); bookReads++; EpubFont(it, "font/ttf", applicationSfnt(2))
        }
        try {
            assertSame(FontFamily.SansSerif, lease.resolve(listOf("黑声明")))
            assertEquals(0, fixture.loads)
            assertEquals(0, bookReads)
            assertTrue(lease.sourceBytes.isEmpty())
            assertEquals("builtin_hei", lease.resolutions.single().locals.single().alias)
            assertTrue("builtin_song" !in lease.resolutions.single().requested)
            assertEquals(FontFamily(ApplicationTestFont(2, FontWeight.Normal, FontStyle.Normal)), lease.resolve(listOf("楷声明", "下一族")))
            assertEquals(1, bookReads)
            assertEquals(1, fixture.loads)
            assertEquals(false, lease.resolutions.last().locals.single().defaultCovered)
            assertEquals(FontSourceDomain.Book, lease.sourceBytes.keys.single().domain)
        } finally { lease.close(); fixture.fonts.close() }
    }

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
    fun 手写族缺失时汉字回退应用宋体而拉丁字母仍用手写族() {
        val fonts = ApplicationFontTracker().fonts
        fonts.fontRunClusters = { dev.composeepub.demo.layout.graphemeClusterEnds(it) }
        val lease = fonts.chapterLease(applicationChapter()) { null }
        try {
            val resolver = lease.resolve as dev.composeepub.demo.layout.FontRunResolver
            val family = assertNotNull(resolver(listOf("Ma Shan Zheng", "cursive")))
            val faces = resolver.facesFor(family, FontWeight.Normal, FontStyle.Normal)
            assertSame(FontFamily.Cursive, faces.first { it.covers('A'.code) }.family())
            val han = faces.first { it.covers('长'.code) }.family()
            assertEquals(FontFamily(ApplicationTestFont(1, FontWeight.Normal, FontStyle.Normal)), han)
        } finally { lease.close(); fonts.close() }
    }

    @Test
    fun `generic中间屏障不加载后续书内或应用来源`() {
        var chain: BookFontChain? = null
        val fixture = ApplicationFontTracker { chain = it; FontFamily.Cursive }
        val lease = fixture.fonts.chapterLease(applicationChapter("正文", "补字")) {
            EpubFont(it, "font/ttf", applicationSfnt(2))
        }
        assertSame(FontFamily.Cursive, lease.resolve(listOf("正文", "system-ui", "补字")))
        assertEquals(listOf(listOf(2)), assertNotNull(chain).families.map { family -> family.map { (it as ApplicationTestFont).id } })
        assertEquals("system-ui", assertNotNull(chain).systemFallback)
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
    fun 引文首选楷体缺失时按作者顺序使用黑体别名() {
        val names = listOf("汉仪楷体", "ETrump KaiTi", "方正仿宋", "FZFSJW--GB1-0", "PingFang SC")
        val fixture = ApplicationFontTracker()
        val lease = fixture.fonts.chapterLease(applicationChapter()) { null }
        try {
            assertSame(FontFamily.SansSerif, lease.resolve(names))
            assertSame(FontFamily.SansSerif, lease.resolve(names + listOf("Microsoft YaHei", "sans-serif")))
            assertEquals("汉仪楷体", lease.resolutions.first().requested.first())
            assertEquals(0, fixture.loads)
        } finally { lease.close(); fixture.fonts.close() }
    }

    @Test
    fun 书内楷体可用时优先于后备黑体() {
        val fixture = ApplicationFontTracker()
        val lease = fixture.fonts.chapterLease(applicationChapter("汉仪楷体")) {
            EpubFont(it, "font/ttf", applicationSfnt(2))
        }
        try {
            val family = lease.resolve(listOf("汉仪楷体", "PingFang SC", "sans-serif"))
            assertEquals(FontFamily(ApplicationTestFont(2, FontWeight.Normal, FontStyle.Normal)), family)
            assertEquals(1, fixture.loads)
        } finally { lease.close(); fixture.fonts.close() }
    }

    @Test
    fun `正文首选字体缺失时通用黑体优先于应用追加的宋体`() {
        val fixture = ApplicationFontTracker()
        val lease = fixture.fonts.chapterLease(applicationChapter()) { null }
        try {
            assertSame(FontFamily.SansSerif, lease.resolve(listOf("缺少的黑体", "PingFang SC", "sans-serif")))
            assertEquals(0, fixture.loads)
        } finally { lease.close(); fixture.fonts.close() }
    }

    @Test
    fun 旗黑缺失时使用系统黑体并保留书内同名字体优先级() {
        val names = listOf("汉仪旗黑50S", "HYQiHei-50s")
        val fixture = ApplicationFontTracker()
        val lease = fixture.fonts.chapterLease(applicationChapter()) { null }
        try {
            for (name in names) assertSame(FontFamily.SansSerif, lease.resolve(listOf(name)))
            assertSame(FontFamily.SansSerif, lease.resolve(names))
            assertEquals(0, fixture.loads)
            assertEquals(names.first(), FrozenFontRequest(names, setOf("汉仪旗黑50s")).primary)
            assertNull(FrozenFontRequest.localAlias(names.first()))
        } finally { lease.close(); fixture.fonts.close() }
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
