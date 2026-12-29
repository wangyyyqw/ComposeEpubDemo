package dev.composeepub.demo.ui

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontFaceStyle
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubFont
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import kotlinx.coroutines.CancellationException
import dev.composeepub.demo.layout.FontRunResolver
import dev.composeepub.demo.layout.projectFontRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BookFontsTest {
    @Test
    fun `无系统字体查询时按字簇覆盖选择书内回退且不跨通用族`() {
        val tracker = FontTracker()
        val fonts = BookFonts { request ->
            tracker.load(request)?.also { loaded ->
                loaded.covers = { point -> request.bytes.single().toInt() == 2 || point == 'A'.code }
            }
        }
        fonts.fontRunClusters = { dev.composeepub.demo.layout.graphemeClusterEnds(it) }
        val lease = fonts.chapterLease(chapter(face("首族", 1), face("次族", 2), face("隐藏", 3)), ::readFont)
        try {
            val resolver = assertIs<FontRunResolver>(lease.resolve)
            val family = assertNotNull(resolver(listOf("首族", "次族", "serif", "隐藏")))
            val faces = resolver.facesFor(family, FontWeight.Normal, FontStyle.Normal)
            val text = "AA\u0301"
            val builder = androidx.compose.ui.text.AnnotatedString.Builder(text)
            builder.projectFontRange(text, 0, faces, resolver) {}
            val spans = builder.toAnnotatedString().spanStyles
            assertEquals(listOf(0 to 1, 1 to 3), spans.map { it.start to it.end })
            assertEquals(listOf(1, 2), tracker.loaded.map { it.id })
            assertEquals(tracker.loaded.map { FontFamily(it) }, spans.map { it.item.fontFamily })
            lease.close()
            assertFailsWith<IllegalStateException> { faces.first().covers(65) }
        } finally { lease.close(); fonts.close() }
    }

    @Test
    fun `local别名只在书内来源不可用时回退到首个匹配族`() {
        val cases = listOf(
            listOf(CssFontSource.Local("宋体"), CssFontSource.Resource("1")) to listOf("1"),
            listOf(CssFontSource.Local("黑体"), CssFontSource.Resource("1")) to listOf("1"),
            listOf(CssFontSource.Local("Heiti"), CssFontSource.Local("DK-XIAOBIAOSONG"),
                CssFontSource.Resource("1"), CssFontSource.Resource("2")) to listOf("1"),
            listOf(CssFontSource.Local("Heiti"), CssFontSource.Local("宋体"),
                CssFontSource.Resource("missing")) to listOf("missing"),
            listOf(CssFontSource.Local("楷体"), CssFontSource.Resource("1")) to listOf("1"),
            listOf(CssFontSource.Local("DK-FANGSONG"), CssFontSource.Local("仿宋"),
                CssFontSource.Resource("1")) to listOf("1"),
            listOf(CssFontSource.Local("DK-XIAOBIAOSONG"), CssFontSource.Resource("missing")) to listOf("missing"),
            listOf(CssFontSource.Local("UnknownLocalFace"), CssFontSource.Resource("1")) to listOf("1"),
            listOf(CssFontSource.Local("builtin_song"), CssFontSource.Resource("1")) to listOf("1"),
            listOf(CssFontSource.Resource("1"), CssFontSource.Local("宋体")) to listOf("1"),
            listOf(CssFontSource.Resource("missing"), CssFontSource.Resource("empty"), CssFontSource.Resource("throws"),
                CssFontSource.Local("黑体"), CssFontSource.Resource("1")) to listOf("missing", "empty", "throws", "1"),
        )
        for ((sources, expected) in cases) {
            val tracker = FontTracker()
            val reads = mutableListOf<String>()
            val fonts = BookFonts(loadFont = tracker::load)
            val lease = fonts.chapterLease(chapter(CssFontFace("声明身份", sources))) { path ->
                reads += path
                when (path) {
                    "throws" -> error("读取失败")
                    "empty" -> EpubFont(path, "font/ttf", byteArrayOf())
                    else -> readFont(path)
                }
            }
            try {
                assertNotNull(lease.resolve(listOf("声明身份", "monospace")))
                assertEquals(expected, reads, sources.toString())
                assertEquals(expected.count { it == "1" }, tracker.loaded.size)
                val local = lease.resolutions.single().locals.singleOrNull()
                if (expected.lastOrNull() != "1") {
                    assertEquals("声明身份", assertNotNull(local).family)
                    assertTrue(local.defaultCovered)
                    if (sources.first() == CssFontSource.Local("Heiti")) assertEquals("builtin_hei", local.alias)
                } else assertNull(local)
            } finally { lease.close(); fonts.close() }
        }
    }

    @Test
    fun `楷体无覆盖继续外层family且混合系统文件face保留样式和族顺序`() {
        val tracker = FontTracker()
        var chain: BookFontChain? = null
        val fonts = BookFonts({ chain = it; FontFamily.Cursive }, tracker::load)
        val styled = chapter(CssFontFace("楷声明", listOf(CssFontSource.Local("楷体"))),
            CssFontFace("混合", listOf(CssFontSource.Local("黑体"), CssFontSource.Resource("missing"))), face("混合", 7, 700..700),
            CssFontFace("混合", listOf(CssFontSource.Local("黑体")), style = CssFontFaceStyle.Italic), face("下一族", 2))
        val reads = mutableListOf<String>()
        val lease = fonts.chapterLease(styled) { reads += it; readFont(it) }
        try {
            val next = assertNotNull(lease.resolve(listOf("楷声明", "下一族")))
            assertEquals(FontFamily(TestBookFont(2, FontWeight.Normal, FontStyle.Normal)), next)
            assertEquals(listOf("2"), reads)
            assertFalse(lease.resolutions.single().locals.single().defaultCovered)
            assertSame(FontFamily.Cursive, lease.resolve(listOf("混合", "下一族")))
            val actual = assertNotNull(chain)
            assertEquals(2, actual.families.size)
            assertTrue(actual.facesFor(FontWeight.Normal, FontStyle.Normal).first() is LocalBookFont)
            assertEquals(7, (actual.facesFor(FontWeight(523), FontStyle.Normal).first() as TestBookFont).id)
            assertTrue(actual.facesFor(FontWeight(523), FontStyle.Italic).first() is LocalBookFont)
            assertEquals(2, (actual.facesFor(FontWeight.Bold, FontStyle.Normal).last() as TestBookFont).id)
            assertEquals(listOf("2", "7", "missing"), reads)
        } finally { lease.close(); fonts.close() }
        assertEquals(tracker.loaded, tracker.released)
    }

    @Test
    fun `无混合组链能力时单个混合声明明确未支持且不伪造文件族`() {
        val tracker = FontTracker()
        val fonts = BookFonts(loadFont = tracker::load)
        val lease = fonts.chapterLease(chapter(CssFontFace("混合", listOf(CssFontSource.Local("黑体"))),
            face("混合", 7, 700..700)), ::readFont)
        try {
            assertNull(lease.resolve(listOf("混合")))
            assertNotNull(lease.resolutions.single().chainLimitation)
            assertEquals("builtin_hei", lease.resolutions.single().locals.single().alias)
        } finally { lease.close(); fonts.close() }
    }

    @Test
    fun `跳过明确不支持的URL格式并保留local平台拒绝策略`() {
        val tracker = FontTracker(rejected = setOf(0, 9))
        val fonts = BookFonts(loadFont = tracker::load)
        val lease = fonts.chapterLease(chapter(
            CssFontFace("拒绝", listOf(CssFontSource.Resource("0"), CssFontSource.Local("黑体"), CssFontSource.Resource("9"))),
            CssFontFace("格式提示", listOf(CssFontSource.Resource("1", "woff2"), CssFontSource.Local("黑体"))),
            CssFontFace("倾斜", listOf(CssFontSource.Local("黑体")), style = CssFontFaceStyle.Oblique),
        ), ::readFont)
        try {
            assertSame(FontFamily.SansSerif, lease.resolve(listOf("拒绝")))
            assertEquals(listOf(0, 9), tracker.requests.map { it.bytes.single().toInt() })
            assertNotNull(lease.resolve(listOf("格式提示")))
            assertEquals("builtin_hei", lease.resolutions.last().locals.single().alias)
            assertSame(FontFamily.SansSerif, lease.resolve(listOf("倾斜")))
            assertEquals(CssFontFaceStyle.Oblique, lease.resolutions.last().locals.single().style)
            assertEquals(listOf(0, 9), tracker.requests.map { it.bytes.single().toInt() })
        } finally { lease.close(); fonts.close() }
    }

    @Test
    fun `正式章节解析保留族顺序及同族字重样式和后声明覆盖`() {
        val tracker = FontTracker()
        val chains = mutableListOf<BookFontChain>()
        val fonts = BookFonts({ chains += it; FontFamily.Cursive }, tracker::load)
        val resolver = fonts.chapterResolver(chapter(
            face("正文", 1), face("正文", 2, 700..700),
            face("正文", 3, style = CssFontFaceStyle.Italic), face("正文", 5), face("补字", 4),
        ), ::readFont)

        assertSame(FontFamily.Cursive, resolver(listOf("正文", "补字", "serif")))
        assertSame(FontFamily.Cursive, resolver(listOf("正文", "补字", "SERIF")))
        assertEquals(1, chains.size)
        assertEquals(listOf(listOf(5, 3, 2), listOf(4)), chains.single().sourceIds())
        assertEquals("serif", chains.single().systemFallback)
        assertEquals(listOf(400, 400, 700), chains.single().families.first().map { it.weight.weight })
        assertEquals(listOf(FontStyle.Normal, FontStyle.Italic, FontStyle.Normal), chains.single().families.first().map { it.style })
        assertSame(FontFamily.Cursive, resolver(listOf("补字", "正文")))
        assertEquals(listOf(listOf(4), listOf(5, 3, 2)), chains.last().sourceIds())
        assertNull(chains.last().systemFallback)
        assertEquals(listOf(5, 3, 2, 4), tracker.loaded.map { it.id })
        fonts.close()
        assertEquals(tracker.loaded, tracker.released)
    }

    @Test
    fun `平台无链能力时不加载后续族且单族不调用组装器`() {
        val tracker = FontTracker()
        val styled = chapter(face("正文", 1), face("补字", 2))
        val legacy = BookFonts(loadFont = tracker::load).chapterResolver(styled, ::readFont)
        val first = assertNotNull(legacy(listOf("正文", "补字", "serif")))
        assertEquals(listOf(1), tracker.loaded.map { it.id })

        var builds = 0
        val native = BookFonts({ builds++; FontFamily.Cursive }, tracker::load).chapterResolver(styled, ::readFont)
        assertEquals(first, native(listOf("正文")))
        assertEquals(first, native(listOf("正文", "正文", "missing")))
        assertEquals(0, builds)
    }

    @Test
    fun `单书内族的尾generic与全部字重样式传给平台且缓存按请求复用`() {
        val tracker = FontTracker()
        val chains = mutableListOf<BookFontChain>()
        val styles = listOf(400, 523, 700).flatMap { weight ->
            listOf(FontStyle.Normal, FontStyle.Italic).map { FontWeight(weight) to it }
        }.toSet()
        val root = StyledElement("body", emptyMap(), CssStyle(), styles.map { (weight, style) ->
            StyledElement("span", emptyMap(), CssStyle(fontWeight = weight.weight, italic = style == FontStyle.Italic), emptyList())
        })
        val styled = StyledChapter(root, listOf(face("正文", 1), face("正文", 2, 700..700),
            face("正文", 3, style = CssFontFaceStyle.Italic)))
        val fonts = BookFonts({ chains += it; FontFamily.Cursive }, tracker::load)
        val resolver = fonts.chapterResolver(styled, ::readFont)

        for (generic in listOf("serif", "sans-serif", "system-ui")) {
            assertSame(FontFamily.Cursive, resolver(listOf("正文", generic)))
            assertSame(FontFamily.Cursive, resolver(listOf("正文", generic.uppercase())))
            val chain = chains.last()
            assertEquals(listOf(listOf(3, 2, 1)), chain.sourceIds())
            assertEquals(generic, chain.systemFallback)
            assertEquals(styles, chain.styles)
        }
        assertEquals(3, chains.size)
        assertEquals(listOf(3, 2, 1), tracker.loaded.map { it.id })
        fonts.close()
        assertEquals(tracker.loaded, tracker.released)
    }

    @Test
    fun `单书内族尾generic组装失败缓存首族且失败来源不重复读取`() {
        val tracker = FontTracker(rejected = setOf(0))
        val chains = mutableListOf<BookFontChain>()
        val fonts = BookFonts({ chains += it; null }, tracker::load)
        val resolver = fonts.chapterResolver(chapter(face("正文", 1), face("失败", 0)), ::readFont)
        val first = assertNotNull(resolver(listOf("正文")))

        val fallback = assertNotNull(resolver(listOf("失败", "正文", "serif")))
        assertEquals(first, fallback)
        assertSame(fallback, resolver(listOf("失败", "正文", "SERIF")))
        assertEquals(listOf(listOf(1)), chains.single().sourceIds())
        assertEquals("serif", chains.single().systemFallback)
        assertSame(FontFamily.SansSerif, resolver(listOf("失败", "sans-serif")))
        assertEquals(1, chains.size)
        assertEquals(listOf(1, 0), tracker.requests.map { it.bytes.single().toInt() })
        fonts.close()
        assertEquals(listOf(1), tracker.released.map { it.id })
    }

    @Test
    fun `generic开头直接使用系统族且中间仅组装屏障前缀`() {
        val tracker = FontTracker()
        var builds = 0
        val resolver = BookFonts({ builds++; FontFamily.Cursive }, tracker::load)
            .chapterResolver(chapter(face("正文", 1), face("补字", 2)), ::readFont)

        assertSame(FontFamily.Serif, resolver(listOf("serif", "正文", "补字")))
        assertTrue(tracker.loaded.isEmpty())
        assertSame(FontFamily.Cursive, resolver(listOf("正文", "serif", "补字")))
        assertEquals(listOf(1), tracker.loaded.map { it.id })
        assertSame(FontFamily.Cursive, resolver(listOf("正文", "补字", "serif", "monospace")))
        assertSame(FontFamily.SansSerif, resolver(listOf("missing", "system-ui", "补字")))
        assertEquals(2, builds)
    }

    @Test
    fun `来源失败按序继续且组装失败保留首族并缓存失败来源`() {
        val tracker = FontTracker(rejected = setOf(0))
        val paths = mutableListOf<String>()
        val first = CssFontFace("正文", listOf(
            CssFontSource.Local("本地字体"), CssFontSource.Resource("missing"), CssFontSource.Resource("unsupported"),
            CssFontSource.Resource("0"), CssFontSource.Resource("1"),
        ))
        val fonts = BookFonts({ null }, tracker::load)
        val styled = chapter(first, face("补字", 2), face("坏字体", 0))
        val resolver = fonts.chapterResolver(styled) { path ->
            paths += path
            if (path == "unsupported") EpubFont(path, "font/woff", byteArrayOf(9)) else readFont(path)
        }

        val family = assertNotNull(resolver(listOf("正文", "坏字体", "补字", "serif")))
        assertEquals(family, resolver(listOf("正文")))
        assertEquals(listOf("missing", "unsupported", "0", "1", "2"), paths)
        assertEquals(listOf(0, 1, 2), tracker.requests.map { it.bytes.single().toInt() })
        assertSame(FontFamily.Serif, resolver(listOf("坏字体", "serif")))
        fonts.close()
        fonts.close()
        assertEquals(listOf(1, 2), tracker.released.map { it.id })
    }

    @Test
    fun `实际任意字重斜体与可变轴传给逐族回调且忽略隐藏子树`() {
        val tracker = FontTracker()
        var chain: BookFontChain? = null
        val root = StyledElement("body", emptyMap(), CssStyle(fontWeight = 523, italic = true), listOf(
            StyledElement("span", emptyMap(), CssStyle(fontWeight = 777), emptyList()),
            StyledElement("span", emptyMap(), CssStyle(display = CssDisplay.None, fontWeight = 999), emptyList()),
        ))
        val styled = StyledChapter(root, listOf(face("可变体", 1, 300..800), face("补字", 2)))
        val resolver = BookFonts({ chain = it; FontFamily.Cursive }, tracker::load).chapterResolver(styled, ::readFont)

        assertSame(FontFamily.Cursive, resolver(listOf("可变体", "补字", "system-ui")))
        assertEquals(setOf(FontWeight(523) to FontStyle.Italic, FontWeight(777) to FontStyle.Normal), assertNotNull(chain).styles)
        assertEquals("system-ui", assertNotNull(chain).systemFallback)
        val variable = tracker.requests.filter { it.variable }
        assertEquals(setOf(523, 777), variable.mapTo(hashSetOf()) { it.weight.weight })
        variable.forEach { request ->
            val axis = request.variations.settings.single()
            assertEquals("wght", axis.axisName)
            assertEquals(request.weight.weight.toFloat(), axis.toVariationValue(null))
        }
        assertTrue(tracker.requests.filterNot { it.variable }.all { it.variations.settings.isEmpty() })
    }

    @Test
    fun `无书内声明及失败族不组装且单族只在有尾generic时组装`() {
        val tracker = FontTracker(rejected = setOf(0))
        var builds = 0
        val fonts = BookFonts({ builds++; FontFamily.Cursive }, tracker::load)
        assertNull(fonts.chapterResolver(chapter(), ::readFont)(listOf("serif")))
        val resolver = fonts.chapterResolver(chapter(face("正文", 1), face("失败", 0)), ::readFont)
        assertNotNull(resolver(listOf("正文", "失败")))
        assertEquals(0, builds)
        assertSame(FontFamily.Cursive, resolver(listOf("正文", "失败", "serif")))
        assertSame(FontFamily.Monospace, resolver(listOf("失败", "monospace")))
        assertFalse(tracker.loaded.isEmpty())
        assertEquals(1, builds)
    }

    @Test
    fun `章节 lease 只登记实际解析的族且共享来源最后引用才释放一次`() {
        val tracker = FontTracker()
        val fonts = BookFonts(loadFont = tracker::load)
        val styled = chapter(face("正文", 1), face("未使用", 2))
        val first = fonts.chapterLease(styled, ::readFont)
        val second = fonts.chapterLease(styled, ::readFont)
        assertTrue(first.sourceBytes.isEmpty())
        assertNotNull(first.resolve(listOf("正文", "serif")))
        assertNotNull(second.resolve(listOf("正文", "serif")))
        assertEquals(listOf(1), tracker.loaded.map { it.id })
        assertEquals(first.sourceBytes, second.sourceBytes)
        assertEquals(mapOf(FontSourceKey("1", FontWeight.Normal, FontStyle.Normal, false) to 1L), first.sourceBytes)

        first.close()
        first.close()
        assertTrue(tracker.released.isEmpty())
        assertNotNull(second.resolve(listOf("正文")))
        second.close()
        fonts.close()
        assertEquals(listOf(1), tracker.released.map { it.id })
        assertTrue(first.sourceBytes.isEmpty())
    }

    @Test
    fun `全局关闭只归还兼容来源而正式lease延迟到最后引用释放`() {
        val tracker = FontTracker()
        val fonts = BookFonts(loadFont = tracker::load)
        val styled = chapter(face("共享", 1), face("兼容独有", 2))
        val legacy = fonts.chapterResolver(styled, ::readFont)
        val first = fonts.chapterLease(styled, ::readFont)
        val second = fonts.chapterLease(styled, ::readFont)
        try {
            assertNotNull(legacy(listOf("共享")))
            assertNotNull(legacy(listOf("兼容独有")))
            assertNotNull(first.resolve(listOf("共享")))
            assertNotNull(second.resolve(listOf("共享")))
            fonts.close()
            fonts.close()
            assertEquals(listOf(2), tracker.released.map { it.id })
            assertEquals(first.sourceBytes, second.sourceBytes)
            assertEquals(1, first.sourceBytes.size)
            assertFailsWith<IllegalStateException> { fonts.chapterLease(styled, ::readFont) }
            assertFailsWith<IllegalStateException> { fonts.chapterResolver(styled, ::readFont) }
            assertFailsWith<IllegalStateException> { legacy(listOf("共享")) }
            assertFailsWith<IllegalStateException> { second.resolve(listOf("兼容独有")) }
            assertEquals(2, tracker.requests.size)
            first.close()
            first.close()
            assertEquals(listOf(2), tracker.released.map { it.id })
            second.close()
            assertEquals(listOf(2, 1), tracker.released.map { it.id })
        } finally { first.close(); second.close(); fonts.close() }
        assertEquals(2, tracker.released.size)
    }

    @Test
    fun `字体run委托与预先取得的face回调均不能越过租约或书籍关闭门`() {
        for (closeBook in listOf(false, true)) {
            val tracker = FontTracker()
            val fonts = BookFonts(buildChain = { FontFamily(it.facesFor(FontWeight.Normal, FontStyle.Normal)) },
                systemFont = { _, _, _ -> null }, loadFont = tracker::load)
            fonts.fontRunClusters = { text -> (1..text.length).toList() }
            val lease = fonts.chapterLease(chapter(face("正文", 1)), ::readFont)
            try {
                val resolver = assertIs<FontRunResolver>(lease.resolve)
                val family = assertNotNull(resolver.resolve(listOf("正文"), 75f))
                val face = resolver.facesFor(family, FontWeight.Normal, FontStyle.Normal).first()
                assertTrue(resolver.supportsFontRuns)
                assertEquals(listOf(1), resolver.clusterEnds("A"))
                assertTrue(face.covers('A'.code))
                assertNotNull(face.family())
                if (closeBook) fonts.close() else lease.close()
                assertEquals(if (closeBook) 0 else 1, tracker.released.size)
                assertFailsWith<IllegalStateException> { resolver.supportsFontRuns }
                assertFailsWith<IllegalStateException> { resolver.clusterEnds("A") }
                assertFailsWith<IllegalStateException> { resolver.facesFor(family, FontWeight.Normal, FontStyle.Normal) }
                assertFailsWith<IllegalStateException> { resolver.xHeightRatio(listOf("正文"), FontWeight.Normal, FontStyle.Normal) }
                assertFailsWith<IllegalStateException> { resolver.primaryFace(listOf("正文"), FontWeight.Normal, FontStyle.Normal) }
                assertFailsWith<IllegalStateException> { face.family() }
                assertFailsWith<IllegalStateException> { face.covers('A'.code) }
            } finally { lease.close(); fonts.close() }
            assertEquals(1, tracker.requests.size)
            assertEquals(1, tracker.released.size)
        }
    }

    @Test
    fun `lease 完整来源 key 区分路径字重样式与可变轴`() {
        val tracker = FontTracker()
        val fonts = BookFonts(loadFont = tracker::load)
        val lease = fonts.chapterLease(chapter(
            face("常规", 1), face("粗体", 1, 700..700), face("斜体", 1, style = CssFontFaceStyle.Italic),
            face("可变", 1, 300..800), face("另一文件", 2),
        ), ::readFont)
        for (name in listOf("常规", "粗体", "斜体", "可变", "另一文件")) assertNotNull(lease.resolve(listOf(name)))
        assertEquals(5, lease.sourceBytes.size)
        assertEquals(5, tracker.requests.size)
        assertEquals(setOf("1", "2"), lease.sourceBytes.keys.mapTo(hashSetOf()) { it.path })
        assertEquals(setOf(400, 700), lease.sourceBytes.keys.mapTo(hashSetOf()) { it.weight.weight })
        assertTrue(lease.sourceBytes.keys.any { it.style == FontStyle.Italic })
        assertEquals(1, lease.sourceBytes.keys.count { it.variable })
        lease.close()
        fonts.close()
        assertEquals(5, tracker.released.size)
    }

    @Test
    fun `书内同路径多变体共享读取与覆盖检查且最后归还后重验字节`() {
        val loaded = mutableListOf<LoadedBookFont>()
        var releases = 0
        val fonts = BookFonts { request ->
            LoadedBookFont(TestBookFont(1, request.weight, request.style)) { releases++ }.also(loaded::add)
        }
        var reads = 0
        val bytes = syntheticTrueTypeFont()
        fun lease(name: String, weight: Int) = fonts.chapterLease(chapter(face(name, 1, weight..weight))) {
            reads++
            EpubFont(it, "font/ttf", bytes.copyOf())
        }.also { assertNotNull(it.resolve(listOf(name))) }
        val first = lease("正文", 400)
        val bold = lease("粗体", 700)
        val digest = assertNotNull(first.bookSourceDigest(first.sourceBytes.keys.single()))
        assertEquals(digest, bold.bookSourceDigest(bold.sourceBytes.keys.single()))
        assertEquals(1, reads)
        assertTrue(assertNotNull(loaded.first().covers)('甲'.code))
        assertSame(loaded.first().covers, loaded.last().covers)
        first.close()
        assertEquals(1, releases)
        val third = lease("细体", 300)
        assertEquals(1, reads)
        bold.close()
        third.close()
        assertEquals(3, releases)
        bytes[bytes.lastIndex] = (bytes.last() + 1).toByte()
        val next = lease("正文", 400)
        assertEquals(2, reads)
        assertNotEquals(digest, next.bookSourceDigest(next.sourceBytes.keys.single()))
        next.close()
        fonts.close()
        assertEquals(4, releases)
    }

    @Test
    fun `读取及平台加载取消不登记引用也不误释放其他章节来源`() {
        for (cancelRead in listOf(true, false)) {
            var reads = 0
            var releases = 0
            val fonts = BookFonts { request ->
                if (!cancelRead && reads == 1) throw CancellationException("解码取消")
                LoadedBookFont(TestBookFont(1, request.weight, request.style)) { releases++ }
            }
            fun lease() = fonts.chapterLease(chapter(face("正文", 1))) {
                reads++
                if (cancelRead && reads == 1) throw CancellationException("读取取消")
                readFont(it)
            }
            val cancelled = lease()
            assertFailsWith<CancellationException> { cancelled.resolve(listOf("正文")) }
            val active = lease()
            assertNotNull(active.resolve(listOf("正文")))
            assertEquals(2, reads)
            cancelled.close()
            assertEquals(0, releases)
            assertEquals(1, active.sourceBytes.size)
            active.close()
            fonts.close()
            assertEquals(1, releases)
        }
    }

    @Test
    fun `失败来源在存活 lease 间复用且全部关闭后允许重新读取`() {
        val tracker = FontTracker(rejected = setOf(0))
        val fonts = BookFonts(loadFont = tracker::load)
        val styled = chapter(face("损坏", 0))
        val first = fonts.chapterLease(styled, ::readFont)
        val second = fonts.chapterLease(styled, ::readFont)
        assertNull(first.resolve(listOf("损坏")))
        assertNull(second.resolve(listOf("损坏")))
        assertEquals(1, tracker.requests.size)
        assertTrue(first.sourceBytes.isEmpty())
        first.close()
        second.close()
        val reloaded = fonts.chapterLease(styled, ::readFont)
        assertNull(reloaded.resolve(listOf("损坏")))
        assertEquals(2, tracker.requests.size)
        reloaded.close()
        fonts.close()
        assertTrue(tracker.released.isEmpty())
    }
}

private class FontTracker(private val rejected: Set<Int> = emptySet()) {
    val requests = mutableListOf<BookFontRequest>()
    val loaded = mutableListOf<TestBookFont>()
    val released = mutableListOf<TestBookFont>()

    fun load(request: BookFontRequest): LoadedBookFont? {
        requests += request
        val id = request.bytes.single().toInt()
        if (id in rejected) return null
        val font = TestBookFont(id, request.weight, request.style).also(loaded::add)
        return LoadedBookFont(font) { released += font }
    }
}

private data class TestBookFont(val id: Int, override val weight: FontWeight, override val style: FontStyle) : Font

private fun BookFontChain.sourceIds(): List<List<Int>> = families.map { fonts -> fonts.map { (it as TestBookFont).id } }

private fun chapter(vararg faces: CssFontFace): StyledChapter =
    StyledChapter(StyledElement("body", emptyMap(), CssStyle(), emptyList()), faces.toList())

private fun face(
    name: String,
    id: Int,
    weight: IntRange = 400..400,
    style: CssFontFaceStyle = CssFontFaceStyle.Normal,
): CssFontFace = CssFontFace(name, listOf(CssFontSource.Resource(id.toString())), weight, style)

private fun readFont(path: String): EpubFont? = path.toIntOrNull()?.let { EpubFont(path, "font/otf", byteArrayOf(it.toByte())) }
