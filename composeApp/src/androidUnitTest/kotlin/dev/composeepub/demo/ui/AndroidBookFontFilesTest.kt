package dev.composeepub.demo.ui

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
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
import kotlin.test.assertTrue

class AndroidBookFontFilesTest {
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

private fun testFontFile(directory: File, request: BookFontRequest): LoadedBookFont? = try {
    cacheBookFont(directory, request.bytes) {
        val id = request.bytes.single().toInt()
        require(id != 0) { "字体无法解码" }
        Font(id, request.weight, request.style)
    }
} catch (_: IllegalArgumentException) {
    null
}
