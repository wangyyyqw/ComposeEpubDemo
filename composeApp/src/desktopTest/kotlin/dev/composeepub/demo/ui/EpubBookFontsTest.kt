package dev.composeepub.demo.ui

import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.MAX_EPUB_RESOURCE_BYTES
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EpubBookFontsTest {
    @Test
    fun 清单内大字体允许按字体读取且不放宽普通资源上限() {
        val path = "Fonts/good.ttf"
        val large = syntheticTrueTypeFont().copyOf(MAX_EPUB_RESOURCE_BYTES.toInt() + 1)
        withEpubBook(fontLeaseBook("") + (path to large)) { book ->
            assertEquals(large.size, assertNotNull(book.readFont(path)).bytes.size)
            assertNull(book.readResource(path))
        }
    }

    @Test
    fun `正式EPUB非空损坏首来源阻止第二URL旧声明和同名系统族复活`() {
        val entries = fontLeaseBook("""
            @font-face { font-family: "Heiti SC"; src: url("Fonts/earlier.ttf"); }
            @font-face { font-family: "Heiti SC"; src: url("Fonts/broken.ttf"), url("Fonts/good.ttf"); }
        """.trimIndent())
        withEpubBook(entries) { book ->
            val styled = prepareChapterStyles(book.loadChapter(0), loadResource = book::readResource)
            assertEquals(2, styled.fontFaces.size)
            val platform = desktopReaderFontPlatform()
            val fonts = platform.bookFonts(lazy { platform.createResolver() })
            val reads = mutableListOf<String>()
            val lease = fonts.chapterLease(styled) { reads += it; book.readFont(it) }
            try {
                assertNotNull(lease.resolve(listOf("Heiti SC")))
                assertEquals(listOf("Fonts/broken.ttf"), reads)
                assertNull(assertNotNull(book.readFont("Fonts/broken.ttf")).mediaType)
                assertTrue(lease.sourceBytes.isEmpty())
                val result = lease.resolutions.single()
                assertFalse("Heiti SC" in result.loaded)
                assertTrue(result.variants.all { variant ->
                    "Heiti SC" in variant.unresolved && variant.systems.none { it.requested == "Heiti SC" }
                }, "损坏的书内声明不能被同名系统字体伪装成加载成功")
            } finally { lease.close(); fonts.close() }
        }
    }

    @Test
    fun `正式EPUB缺失或空首来源仍读取后续URL并形成真实书内字体`() {
        for (first in listOf("missing.ttf", "empty.ttf")) {
            val entries = fontLeaseBook("""
                @font-face { font-family: "续读字体"; src: url("Fonts/$first"), url("Fonts/good.ttf"); }
            """.trimIndent())
            withEpubBook(entries) { book ->
                val styled = prepareChapterStyles(book.loadChapter(0), loadResource = book::readResource)
                val platform = desktopReaderFontPlatform()
                val fonts = platform.bookFonts(lazy { platform.createResolver() })
                val reads = mutableListOf<String>()
                val lease = fonts.chapterLease(styled) { reads += it; book.readFont(it) }
                try {
                    assertNotNull(lease.resolve(listOf("续读字体")))
                    assertEquals(listOf("Fonts/$first", "Fonts/good.ttf"), reads)
                    assertTrue("续读字体" in lease.resolutions.single().loaded)
                    assertEquals(setOf("Fonts/good.ttf"), lease.sourceBytes.keys.mapTo(hashSetOf()) { it.path })
                    assertEquals(entries.getValue("Fonts/good.ttf").size.toLong(), lease.sourceBytes.values.single())
                } finally { lease.close(); fonts.close() }
                assertTrue(lease.sourceBytes.isEmpty())
            }
        }
    }

    @Test
    fun `正式EPUB跳过明确不支持的字体格式并读取后续TTF`() {
        for (format in listOf("woff", "woff2", "ttc", "collection")) {
            val unsupported = "Fonts/unsupported.$format"
            val entries = fontLeaseBook("""
                @font-face { font-family: "格式回退"; src: url("$unsupported") format("$format"), url("Fonts/good.ttf") format("truetype"); }
            """.trimIndent()) + (unsupported to syntheticTrueTypeFont())
            withEpubBook(entries) { book ->
                val styled = prepareChapterStyles(book.loadChapter(0), loadResource = book::readResource)
                val platform = desktopReaderFontPlatform()
                val fonts = platform.bookFonts(lazy { platform.createResolver() })
                val reads = mutableListOf<String>()
                val lease = fonts.chapterLease(styled) { path -> reads += path; book.readFont(path) }
                try {
                    assertNotNull(lease.resolve(listOf("格式回退")))
                    assertEquals(listOf("Fonts/good.ttf"), reads)
                    assertTrue("格式回退" in lease.resolutions.single().loaded)
                    assertEquals(setOf("Fonts/good.ttf"), lease.sourceBytes.keys.mapTo(hashSetOf()) { it.path })
                } finally { lease.close(); fonts.close() }
            }
        }
    }
}

private fun fontLeaseBook(css: String): Map<String, ByteArray> = mapOf(
    "mimetype" to "application/epub+zip",
    "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""",
    "book.opf" to """
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
          <metadata><title>正式字体读取回归</title></metadata>
          <manifest>
            <item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>
            <item id="broken" href="Fonts/broken.ttf" media-type="font/ttf"/>
            <item id="good" href="Fonts/good.ttf" media-type="font/ttf"/>
            <item id="earlier" href="Fonts/earlier.ttf" media-type="font/ttf"/>
            <item id="empty" href="Fonts/empty.ttf" media-type="font/ttf"/>
            <item id="missing" href="Fonts/missing.ttf" media-type="font/ttf"/>
            <item id="unsupportedWoff" href="Fonts/unsupported.woff" media-type="font/otf"/>
            <item id="unsupportedWoff2" href="Fonts/unsupported.woff2" media-type="font/otf"/>
            <item id="unsupportedTtc" href="Fonts/unsupported.ttc" media-type="font/otf"/>
            <item id="unsupportedCollection" href="Fonts/unsupported.collection" media-type="font/collection"/>
          </manifest>
          <spine><itemref idref="chapter"/></spine>
        </package>
    """.trimIndent(),
    "chapter.xhtml" to """<html><head><style>$css</style></head><body>甲 A</body></html>""",
).mapValues { it.value.encodeToByteArray() } + mapOf(
    "Fonts/broken.ttf" to byteArrayOf(0, 1, 2),
    "Fonts/good.ttf" to syntheticTrueTypeFont(),
    "Fonts/earlier.ttf" to syntheticTrueTypeFont(),
    "Fonts/empty.ttf" to byteArrayOf(),
)
