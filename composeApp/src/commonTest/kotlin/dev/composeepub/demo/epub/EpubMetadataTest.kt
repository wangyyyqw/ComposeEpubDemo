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
        "", "<item id='remote' href='https://example.org/cover.png' media-type='image/png' properties='cover-image'/>",
    )) { book ->
        assertEquals("", book.author)
        assertNull(book.coverPath)
    }

    private fun metadataEntries(metadata: String, cover: String): Map<String, ByteArray> = mapOf(
        "OPS/book.opf" to """
            <package xmlns:dc="http://purl.org/dc/elements/1.1/">
              <metadata><dc:title>元数据示例</dc:title>$metadata</metadata>
              <manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>$cover</manifest>
              <spine><itemref idref="chapter"/></spine>
            </package>
        """.trimIndent().encodeToByteArray(),
        "OPS/chapter.xhtml" to "<html><body><p>正文</p></body></html>".encodeToByteArray(),
        "OPS/Images/cover.png" to byteArrayOf(1, 2, 3),
    )
}
