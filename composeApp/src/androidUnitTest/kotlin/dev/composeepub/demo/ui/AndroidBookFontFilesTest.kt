package dev.composeepub.demo.ui

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontListFontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontFaceStyle
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubFont
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AndroidBookFontFilesTest {
    @Test
    fun `R1应用追加项不使generic之前的混合宋体和URL丢失`() {
        for (generic in listOf("system-ui", "monospace")) {
            val fixture = LocalChainFonts()
            val lease = fixture.lease(localMixedChapter("宋体"))
            try {
                val variants = returnedLocalPlans(lease.resolve(listOf("混合", generic, "下一族")))
                assertEquals(localChainStyles, variants.keys)
                assertEquals(listOf(listOf(1, 3)), variants.getValue(400 to FontStyle.Normal).sourceIds())
                assertEquals(listOf(listOf(7)), variants.getValue(700 to FontStyle.Normal).sourceIds())
                assertEquals(listOf(listOf(7)), variants.getValue(523 to FontStyle.Normal).sourceIds())
                assertEquals(listOf(listOf(1, 3)), variants.getValue(523 to FontStyle.Italic).sourceIds())
                assertTrue(variants.values.all { it.systemFallback == if (generic == "system-ui") "sans-serif" else generic })
                assertEquals(listOf("bold.ttf"), fixture.bookReads)
                assertTrue("下一族" in lease.resolutions.single().unattempted)
                assertNull(lease.resolutions.single().chainLimitation)
            } finally { lease.close(); fixture.fonts.close() }
            assertEquals(fixture.loads, fixture.releases)
        }
    }

    @Test
    fun `R2混合黑体按本次主族选择隐式外链且URL变体实际返回`() {
        val fixture = LocalChainFonts()
        val lease = fixture.lease(localMixedChapter("黑体"))
        try {
            val variants = returnedLocalPlans(lease.resolve(listOf("混合")))
            assertEquals(localChainStyles, variants.keys)
            for (request in listOf(400 to FontStyle.Normal, 523 to FontStyle.Italic)) {
                assertTrue(variants.getValue(request).families.isEmpty())
                assertEquals("sans-serif", variants.getValue(request).systemFallback)
            }
            for (weight in listOf(523, 700)) {
                val plan = variants.getValue(weight to FontStyle.Normal)
                assertEquals(listOf(listOf(7), listOf(3)), plan.sourceIds())
                assertNull(plan.systemFallback)
            }
            assertNull(lease.resolutions.single().chainLimitation)
            assertEquals(listOf("bold.ttf"), fixture.bookReads)
            assertEquals(3, lease.sourceBytes.size)
            assertEquals(setOf(FontSourceDomain.Book, FontSourceDomain.Application), lease.sourceBytes.keys.filter { it.path == "bold.ttf" }.mapTo(hashSetOf()) { it.domain })
        } finally { lease.close(); fixture.fonts.close() }
    }

    @Test
    fun `R2显式中间系统族仅降级该请求且诊断实际保留链`() {
        val fixture = LocalChainFonts()
        val lease = fixture.lease(localMixedChapter("黑体"))
        try {
            val variants = returnedLocalPlans(lease.resolve(listOf("混合", "下一族")))
            assertTrue(variants.getValue(400 to FontStyle.Normal).families.isEmpty())
            assertEquals("sans-serif", variants.getValue(400 to FontStyle.Normal).systemFallback)
            assertEquals(listOf(listOf(7), listOf(2), listOf(3)), variants.getValue(700 to FontStyle.Normal).sourceIds())
            assertEquals(listOf(listOf(7), listOf(2), listOf(3)), variants.getValue(523 to FontStyle.Normal).sourceIds())
            val diagnostic = assertNotNull(lease.resolutions.single().chainLimitation)
            assertTrue(diagnostic.contains("400/Normal"))
            assertTrue(diagnostic.contains("523/Italic"))
            assertTrue(diagnostic.contains("实际保留0个前置文件族及 sans，舍弃1个后续文件族"))
            assertTrue(diagnostic.contains("未计为冻结等价"))
            assertTrue(!diagnostic.contains("700/Normal"))
            assertTrue(!diagnostic.contains("523/Normal"))
            assertEquals(setOf("bold.ttf", "next.ttf"), fixture.bookReads.toSet())
        } finally { lease.close(); fixture.fonts.close() }
    }

    @Test
    fun `N1两个local黑体真实返回单一sans尾链且不误报后续文件族`() {
        val fixture = LocalChainFonts()
        val chapter = localMixedChapter("黑体").copy(fontFaces = listOf("H1", "H2").map {
            CssFontFace(it, listOf(CssFontSource.Local("黑体"), CssFontSource.Resource("unused.ttf")))
        })
        val lease = fixture.lease(chapter)
        try {
            val variants = returnedLocalPlans(lease.resolve(listOf("H1", "H2")))
            assertEquals(localChainStyles, variants.keys)
            assertTrue(variants.values.all { it.families.isEmpty() && it.systemFallback == "sans-serif" })
            assertNull(lease.resolutions.single().chainLimitation)
            assertTrue(fixture.bookReads.isEmpty())
            assertTrue(fixture.applicationReads.isEmpty())
            assertTrue(lease.sourceBytes.isEmpty())
        } finally { lease.close(); fixture.fonts.close() }
    }

    @Test
    fun `单个native构造拒绝只降级本变体而不撤掉其他URL变体`() {
        val fixture = LocalChainFonts(rejectWeight = 700)
        val lease = fixture.lease(localMixedChapter("黑体"))
        try {
            val variants = returnedLocalPlans(lease.resolve(listOf("混合")))
            assertEquals(listOf(listOf(7), listOf(3)), variants.getValue(523 to FontStyle.Normal).sourceIds())
            assertEquals("sans-serif", variants.getValue(700 to FontStyle.Normal).systemFallback)
            assertTrue(variants.getValue(700 to FontStyle.Normal).families.isEmpty())
            assertTrue(assertNotNull(lease.resolutions.single().chainLimitation).contains("700/Normal"))
            assertEquals(listOf("bold.ttf"), fixture.bookReads)
        } finally { lease.close(); fixture.fonts.close() }
    }

    @Test
    fun `单书内族尾generic的文件保持到最后章节lease关闭`() {
        val directory = Files.createTempDirectory("epub-font-single-chain-test").toFile()
        val chapter = StyledChapter(StyledElement("body", emptyMap(), CssStyle(), emptyList()), listOf(
            CssFontFace("正文", listOf(CssFontSource.Resource("0"), CssFontSource.Resource("1"))),
            CssFontFace("正文", listOf(CssFontSource.Resource("2")), 700..700, CssFontFaceStyle.Italic),
        ))
        var builds = 0
        val fonts = BookFonts({ chain ->
            builds++
            assertEquals(listOf(2), chain.families.map { it.size })
            assertEquals("serif", chain.systemFallback)
            FontFamily.Cursive
        }) { request -> testFontFile(directory, request) }
        try {
            val read: (String) -> EpubFont? = { path -> EpubFont(path, "font/otf", byteArrayOf(path.toByte())) }
            val first = fonts.chapterLease(chapter, read)
            val second = fonts.chapterLease(chapter, read)
            assertEquals(FontFamily.Cursive, first.resolve(listOf("正文", "serif")))
            assertEquals(FontFamily.Cursive, first.resolve(listOf("正文", "serif")))
            assertEquals(FontFamily.Cursive, second.resolve(listOf("正文", "serif")))
            assertEquals(2, builds)
            assertEquals(listOf(1, 2), directory.listFiles().orEmpty().map { it.readBytes().single().toInt() }.sorted())
            assertEquals(2, first.sourceBytes.size)
            assertEquals(first.sourceBytes, second.sourceBytes)
            first.close()
            assertTrue(first.sourceBytes.isEmpty())
            assertEquals(2, directory.listFiles().orEmpty().size)
            second.close()
            second.close()
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally {
            fonts.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun `单书内族尾generic组装失败在关书时也清理文件`() {
        val directory = Files.createTempDirectory("epub-font-single-chain-failure-test").toFile()
        val chapter = StyledChapter(StyledElement("body", emptyMap(), CssStyle(), emptyList()), listOf(
            CssFontFace("正文", listOf(CssFontSource.Resource("0"), CssFontSource.Resource("1"))),
        ))
        var builds = 0
        val fonts = BookFonts({ builds++; null }) { request -> testFontFile(directory, request) }
        try {
            val resolver = fonts.chapterResolver(chapter) { path -> EpubFont(path, "font/otf", byteArrayOf(path.toByte())) }
            val family = assertNotNull(resolver(listOf("正文", "serif")))
            assertEquals(family, resolver(listOf("正文", "SERIF")))
            assertEquals(1, builds)
            assertEquals(1, directory.listFiles().orEmpty().size)
            fonts.close()
            fonts.close()
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally {
            fonts.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun closingMultiFamilyChainRemovesAllFacesAndFailedSourceFiles() {
        val directory = Files.createTempDirectory("epub-font-chain-test").toFile()
        val chapter = StyledChapter(
            StyledElement("body", emptyMap(), CssStyle(), emptyList()),
            listOf(
                CssFontFace("正文", listOf(CssFontSource.Resource("0"), CssFontSource.Resource("1"))),
                CssFontFace("正文", listOf(CssFontSource.Resource("2")), 700..700, CssFontFaceStyle.Italic),
                CssFontFace("补字", listOf(CssFontSource.Resource("3"))),
            ),
        )
        var builds = 0
        val fonts = BookFonts({ chain ->
            builds++
            assertEquals(listOf(2, 1), chain.families.map { it.size })
            FontFamily.Cursive
        }) { request -> testFontFile(directory, request) }
        try {
            val resolver = fonts.chapterResolver(chapter) { path -> EpubFont(path, "font/otf", byteArrayOf(path.toByte())) }
            assertEquals(FontFamily.Cursive, resolver(listOf("正文", "补字", "serif")))
            assertEquals(FontFamily.Cursive, resolver(listOf("正文", "补字", "serif")))
            assertEquals(1, builds)
            assertEquals(listOf(1, 2, 3), directory.listFiles().orEmpty().map { it.readBytes().single().toInt() }.sorted())
            fonts.close()
            fonts.close()
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally {
            fonts.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun closingBookRemovesAndroidFontFilesBeforeOpeningNextBook() {
        val directory = Files.createTempDirectory("epub-font-file-test").toFile()
        val fontPath = "fonts/regular.otf"
        val chapter = StyledChapter(
            StyledElement("body", emptyMap(), CssStyle(), emptyList()),
            listOf(CssFontFace("藏书体", listOf(CssFontSource.Resource("missing.otf"), CssFontSource.Resource(fontPath)))),
        )
        try {
            assertFailsWith<IllegalArgumentException> {
                cacheBookFont(directory, byteArrayOf(0)) { throw IllegalArgumentException("字体无法解码") }
            }
            assertTrue(directory.listFiles().orEmpty().isEmpty())

            var previousName: String? = null
            for (bookId in 1..2) {
                val bytes = byteArrayOf(bookId.toByte())
                val fonts = BookFonts { request ->
                    cacheBookFont(directory, request.bytes) { Font(bookId, request.weight, request.style) }
                }
                val tried = mutableListOf<String>()
                val readFont: (String) -> EpubFont? = { path ->
                    tried += path
                    if (path == fontPath) EpubFont(path, "font/otf", bytes) else null
                }
                val family = assertNotNull(fonts.chapterResolver(chapter, readFont)(listOf("藏书体", "serif")))
                assertEquals(family, fonts.chapterResolver(chapter, readFont)(listOf("藏书体")))
                assertEquals(listOf("missing.otf", fontPath), tried)
                val file = directory.listFiles().orEmpty().single()
                assertContentEquals(bytes, file.readBytes())
                assertNotEquals(previousName, file.name)
                previousName = file.name

                fonts.close()
                assertTrue(directory.listFiles().orEmpty().isEmpty())
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}

private val localChainStyles = setOf(400 to FontStyle.Normal, 523 to FontStyle.Normal, 700 to FontStyle.Normal, 523 to FontStyle.Italic)

private fun localMixedChapter(alias: String): StyledChapter = StyledChapter(
    StyledElement("body", emptyMap(), CssStyle(), localChainStyles.drop(1).map { (weight, style) ->
        StyledElement("span", emptyMap(), CssStyle(fontWeight = weight, italic = style == FontStyle.Italic), emptyList())
    }), listOf(
        CssFontFace("混合", listOf(CssFontSource.Local(alias), CssFontSource.Resource("unused.ttf"))),
        CssFontFace("混合", listOf(CssFontSource.Resource("bold.ttf")), 700..700),
        CssFontFace("混合", listOf(CssFontSource.Local(alias)), style = CssFontFaceStyle.Italic),
        CssFontFace("下一族", listOf(CssFontSource.Resource("next.ttf"))),
    ),
)

/** 仅替换 native 构造和文件字体对象；真实 BookFonts 与逐请求组装控制流保持生产实现。 */
private class LocalChainFonts(rejectWeight: Int? = null) {
    val bookReads = mutableListOf<String>()
    val applicationReads = mutableListOf<String>()
    var loads = 0
    var releases = 0
    private val regular = applicationSfnt(1)
    private val bold = applicationSfnt(3)
    private val supply = ApplicationFontSupply(listOf(applicationAsset(regular), applicationAsset(bold, "bold.ttf", weight = 700))) {
        applicationReads += it
        if (it == "shared.ttf") regular else bold
    }
    val fonts = BookFonts(supply, { chain ->
        buildAndroidLocalBookFontChain(chain, 0) { plan, weight, style ->
            if (weight.weight == rejectWeight && plan.families.isNotEmpty()) error("模拟 native 构造拒绝")
            LocalVariantFont(plan, weight, style)
        }
    }) { request ->
        loads++
        LoadedBookFont(LocalFileFont(request.bytes.last().toInt(), request.weight, request.style)) { releases++ }
    }

    fun lease(chapter: StyledChapter) = fonts.chapterLease(chapter) { path ->
        bookReads += path
        EpubFont(path, "font/ttf", applicationSfnt(when (path) {
            "bold.ttf" -> 7
            "next.ttf" -> 2
            else -> error("不能读取屏障之外或已终止的来源")
        }))
    }
}

private data class LocalFileFont(val id: Int, override val weight: FontWeight, override val style: FontStyle) : Font

private data class LocalVariantFont(val plan: AndroidLocalFontChain, override val weight: FontWeight, override val style: FontStyle) : Font

private fun returnedLocalPlans(family: FontFamily?): Map<Pair<Int, FontStyle>, AndroidLocalFontChain> =
    assertIs<FontListFontFamily>(family).associate { font ->
        val returned = assertIs<LocalVariantFont>(font)
        (returned.weight.weight to returned.style) to returned.plan
    }

private fun AndroidLocalFontChain.sourceIds(): List<List<Int>> = families.map { family -> family.map { (it as LocalFileFont).id } }

private fun testFontFile(directory: File, request: BookFontRequest): LoadedBookFont? = try {
    cacheBookFont(directory, request.bytes) {
        val id = request.bytes.single().toInt()
        require(id != 0) { "字体无法解码" }
        Font(id, request.weight, request.style)
    }
} catch (_: IllegalArgumentException) {
    null
}
