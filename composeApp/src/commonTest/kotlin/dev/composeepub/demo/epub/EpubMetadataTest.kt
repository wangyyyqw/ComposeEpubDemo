package dev.composeepub.demo.epub

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EpubMetadataTest {
    @Test
    fun readsCreatorsAndEpub3CoverFromManifestProperties() = withEpubBook(metadataEntries(
        "<dc:creator>甲 &amp; 乙</dc:creator><dc:creator>丙</dc:creator>",
        "<item id='cover' href='Images/cover.png' media-type='image/png' properties='cover-image'/>",
    )) { book ->
        assertEquals("甲 & 乙、丙", book.author)
        assertEquals("OPS/Images/cover.png", book.coverPath)
        assertContentEquals(byteArrayOf(1, 2, 3), book.readResource(book.coverPath!!))
    }

    @Test
    fun fallsBackFromMissingEpub3CoverToEpub2Metadata() = withEpubBook(metadataEntries(
        "<meta name='cover' content='legacy'/>",
        """<item id='missing' href='missing.png' media-type='image/png' properties='cover-image'/>
           <item id='legacy' href='Images/cover.png' media-type='image/png'/>""",
    )) { book ->
        assertEquals("", book.author)
        assertEquals("OPS/Images/cover.png", book.coverPath)
    }

    @Test
    fun absentOrExternalCoverDoesNotInventMetadata() = withEpubBook(metadataEntries(
        "<meta name='cover' content='//example.org/cover.png'/>",
        "<item id='remote' href='https://example.org/cover.png' media-type='image/png' properties='cover-image'/>",
        extraEntries = mapOf("OPS/example.org/cover.png" to byteArrayOf(9)),
    )) { book ->
        assertEquals("", book.author)
        assertNull(book.coverPath)
    }

    @Test
    fun resolvesEpub2CoverMetadataAsDirectHrefAfterManifestIdLookup() = withEpubBook(metadataEntries(
        "<meta name='cover' content='Images/direct.svg'/>", "",
        extraManifest = "<item id='Images/direct.svg' href='Missing/cover.svg' media-type='image/svg+xml'/>",
        extraEntries = mapOf("OPS/Images/direct.svg" to byteArrayOf(4, 5)),
    )) { book ->
        assertEquals("OPS/Images/direct.svg", book.coverPath)
        assertContentEquals(byteArrayOf(4, 5), book.readResource(book.coverPath!!))
    }

    @Test
    fun fallsBackToFirstImageInFirstLinearSpineXhtml() = withEpubBook(metadataEntries(
        "", "",
        chapter = "<html><body><img src='Images/chapter.png'/><img src='Images/later.png'/></body></html>",
        spine = "<itemref idref='nonlinear' linear='no'/><itemref idref='chapter'/>",
        extraManifest = "<item id='nonlinear' href='nonlinear.xhtml' media-type='application/xhtml+xml'/>",
        extraEntries = mapOf(
            "OPS/nonlinear.xhtml" to "<img src='Images/nonlinear.png'/>".encodeToByteArray(),
            "OPS/Images/nonlinear.png" to byteArrayOf(9),
            "OPS/Images/chapter.png" to byteArrayOf(6, 7),
            "OPS/Images/later.png" to byteArrayOf(8),
        ),
    )) { book ->
        assertEquals("OPS/Images/chapter.png", book.coverPath)
        assertContentEquals(byteArrayOf(6, 7), book.readResource(book.coverPath!!))
    }

    @Test
    fun metadataCoverTakesPrecedenceOverSpineImageFallback() = withEpubBook(metadataEntries(
        "", "<item id='cover' href='Images/cover.png' media-type='image/png' properties='cover-image'/>",
        chapter = "<html><body><img src='Images/chapter.png'/></body></html>",
        extraEntries = mapOf("OPS/Images/chapter.png" to byteArrayOf(9)),
    )) { book ->
        assertEquals("OPS/Images/cover.png", book.coverPath)
    }

    private fun metadataEntries(
        metadata: String,
        cover: String,
        chapter: String = "<html><body><p>正文</p></body></html>",
        spine: String = "<itemref idref='chapter'/>",
        extraManifest: String = "",
        extraEntries: Map<String, ByteArray> = emptyMap(),
    ): Map<String, ByteArray> = buildMap {
        put("OPS/book.opf", """
            <package xmlns:dc="http://purl.org/dc/elements/1.1/">
              <metadata><dc:title>元数据示例</dc:title>$metadata</metadata>
              <manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>$extraManifest$cover</manifest>
              <spine>$spine</spine>
            </package>
        """.trimIndent().encodeToByteArray())
        put("OPS/chapter.xhtml", chapter.encodeToByteArray())
        put("OPS/Images/cover.png", byteArrayOf(1, 2, 3))
        putAll(extraEntries)
    }
}
