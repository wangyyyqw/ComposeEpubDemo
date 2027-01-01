package dev.epubflux.epub

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

private val explicitCoverPng = imageBytes(
    "89504e470d0a1a0a0000000d4948445200000001000000010802000000907753de0000000c49444154789c63f8cfc0000003010100c9fe92ef0000000049454e44ae426082",
)
private val fallbackSpinePng = imageBytes(
    "89504e470d0a1a0a0000000d4948445200000001000000010802000000907753de0000000c49444154789c6360f8cf0000020201007b0981780000000049454e44ae426082",
)

class EpubMetadataTest {
    @Test
    fun `保留实际包路径与首个语言声明`() = withEpubBook(metadataEntries(
        "<dc:language> zh-Hans </dc:language><dc:language>en</dc:language>", "",
    )) { book ->
        assertEquals("OPS/book.opf", book.opfPath)
        assertEquals("zh-Hans", book.language)
    }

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
    fun epub3CoverImageWithOctetStreamTypeTakesPrecedenceOverSpineImage() = withEpubBook(metadataEntries(
        "",
        "<item id='cover' href='Images/explicit.png' media-type='application/octet-stream' properties='cover-image'/>",
        chapter = "<html><body><img src='Images/fallback.png'/></body></html>",
        extraEntries = mapOf(
            "OPS/Images/explicit.png" to explicitCoverPng,
            "OPS/Images/fallback.png" to fallbackSpinePng,
        ),
    )) { book ->
        assertEquals("OPS/Images/explicit.png", book.coverPath)
        assertContentEquals(explicitCoverPng, book.readResource(book.coverPath!!))
    }

    @Test
    fun epub2CoverIdWithOctetStreamTypeTakesPrecedenceOverSpineImage() = withEpubBook(metadataEntries(
        "<meta name='cover' content='legacy'/>",
        "",
        chapter = "<html><body><img src='Images/fallback.png'/></body></html>",
        extraManifest = "<item id='legacy' href='Images/explicit.png' media-type='application/octet-stream'/>",
        extraEntries = mapOf(
            "OPS/Images/explicit.png" to explicitCoverPng,
            "OPS/Images/fallback.png" to fallbackSpinePng,
        ),
    )) { book ->
        assertEquals("OPS/Images/explicit.png", book.coverPath)
        assertContentEquals(explicitCoverPng, book.readResource(book.coverPath!!))
    }

    @Test
    fun fallsBackFromMissingEpub3CoverToEpub2Metadata() = withEpubBook(metadataEntries(
        "<meta name='cover' content='legacy'/>",
        """<item id='missing' href='missing.png' media-type='image/png' properties='cover-image'/>
           <item id='legacy' href='Images/cover.png' media-type='image/png'/>""",
    )) { book ->
        assertEquals("", book.author)
        assertEquals("", book.language)
        assertEquals("OPS/Images/cover.png", book.coverPath)
    }

    @Test
    fun absentOrExternalCoverDoesNotInventMetadata() = withEpubBook(metadataEntries(
        "<meta name='cover' content='//example.org/cover.png'/>",
        "<item id='remote' href='https://example.org/cover.png' media-type='image/png' properties='cover-image'/>",
        extraEntries = mapOf("OPS/example.org/cover.png" to byteArrayOf(9)),
    )) { book ->
        assertEquals("", book.author)
        assertEquals("", book.language)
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

    @Test
    fun resolvesCoverPageBackgroundRelativeToItsStylesheet() = withEpubBook(metadataEntries(
        "", "<item id='front' href='Text/cover.xhtml' media-type='application/xhtml+xml'/>",
        chapter = "<html><body><img src='Images/icon.png'/></body></html>",
        spine = "<itemref idref='front'/><itemref idref='chapter'/>",
        extraEntries = mapOf(
            "OPS/Text/cover.xhtml" to """
                <html><head><link rel="stylesheet" href="../Styles/front.css"/></head>
                <body class="cover"><p>&#160;</p></body></html>
            """.trimIndent().encodeToByteArray(),
            "OPS/Styles/front.css" to """
                .other { background-image: url("../Images/icon.png"); }
                .cover { background-image: url("art/jacket.png"); }
            """.trimIndent().encodeToByteArray(),
            "OPS/Styles/art/jacket.png" to explicitCoverPng,
            "OPS/Images/icon.png" to fallbackSpinePng,
        ),
    )) { book ->
        assertEquals("OPS/Styles/art/jacket.png", book.coverPath)
    }

    @Test
    fun readsUnlistedRootWebpWhenCoverIdIsMissing() {
        val webp = imageBytes("524946461a000000574542505650384c0d0000002f00000010071011118888fe0700")
        withEpubBook(metadataEntries(
            "<meta name='cover' content='cover-image'/>", "",
            extraEntries = mapOf("cover.webp" to webp),
        ) - "OPS/Images/cover.png") { book ->
            assertEquals("cover.webp", book.coverPath)
            assertContentEquals(webp, book.readResource(book.coverPath!!))
        }
    }

    @Test
    fun followsEpub2CoverIdPointingToAPageInsteadOfAnImage() = withEpubBook(metadataEntries(
        "<meta name='cover' content='chapter'/>", "",
        chapter = "<html><body style='background: url(Images/jacket.png) no-repeat'>封面</body></html>",
        extraEntries = mapOf("OPS/Images/jacket.png" to explicitCoverPng),
    )) { book ->
        assertEquals("OPS/Images/jacket.png", book.coverPath)
    }

    @Test
    fun followsGuideToCoverOutsideLinearSpine() {
        val entries = metadataEntries(
            "", "<item id='front' href='Text/front.xhtml' media-type='application/xhtml+xml'/>",
            chapter = "<html><body><img src='Images/icon.png'/></body></html>",
            extraEntries = mapOf(
                "OPS/Text/front.xhtml" to "<html><body><img src='../Images/jacket.png'/></body></html>".encodeToByteArray(),
                "OPS/Images/jacket.png" to explicitCoverPng,
                "OPS/Images/icon.png" to fallbackSpinePng,
            ),
        ).toMutableMap()
        val guide = "<guide><reference type='cover' href='Text/front.xhtml#start'/></guide>"
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString()
            .replace("</package>", "$guide</package>").encodeToByteArray()
        withEpubBook(entries) { book -> assertEquals("OPS/Images/jacket.png", book.coverPath) }
    }

    @Test
    fun ignoresUnrelatedImagesAndExternalCoverBackgrounds() = withEpubBook(metadataEntries(
        "", "<item id='cover' href='Text/front.xhtml' media-type='application/xhtml+xml'/>",
        extraEntries = mapOf(
            "OPS/Text/front.xhtml" to """
                <html><body style="background-image: url(//example.org/poster.png)">标题</body></html>
            """.trimIndent().encodeToByteArray(),
            "OPS/Images/poster.png" to explicitCoverPng,
        ),
    )) { book ->
        assertNull(book.coverPath)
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

private fun imageBytes(hex: String): ByteArray =
    hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
