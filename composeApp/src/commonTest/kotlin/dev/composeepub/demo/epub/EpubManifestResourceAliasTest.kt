package dev.composeepub.demo.epub

import okio.ByteString.Companion.toByteString
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

private fun EpubElement.child(tag: String): EpubElement =
    children.filterIsInstance<EpubElement>().first { it.tag == tag }

class EpubManifestResourceAliasTest {
    @Test
    fun `同目录优先恢复manifest图片和字体别名供正文封面和字体读取`() = withEpubBook(repairedEntries(
        extraEntries = mapOf(
            "OEBPS/alternate-a/cover.bin" to pngBytes,
            "OEBPS/alternate-b/cover.bin" to pngBytes,
        ),
    )) { book ->
        assertEquals(2, book.resourceRepairCount)
        val chapter = book.loadChapter(0)
        val imageHref = chapter.root.child("body").child("img").attributes.getValue("src")
        val imagePath = book.resolveResourcePath(chapter.path, imageHref)
        assertEquals("OEBPS/images/cover.bin", imagePath)
        assertEquals("OEBPS/images/cover.bin", book.coverPath)
        assertEquals(
            "d788537e3c88d1d08530174d2cdfda04c495d47d124a0411866898fd677cb8f6",
            book.readResource(imagePath!!)?.toByteString()?.sha256()?.hex(),
        )

        assertEquals(listOf("OEBPS/fonts/reader.bin"), book.fonts.map(EpubFontRef::path))
        assertContentEquals(fontBytes, book.readFont("OEBPS/fonts/reader.bin")?.bytes)
    }

    @Test
    fun `拒绝歧义的跨目录图片同主名候选`() = withEpubBook(repairedEntries(
        extraEntries = mapOf(
            "OEBPS/alternate-a/cover.bin" to pngBytes,
            "OEBPS/alternate-b/cover.bin" to pngBytes,
        ),
    ) - "OEBPS/images/cover.bin") { book ->
        assertEquals(1, book.resourceRepairCount)
        val chapter = book.loadChapter(0)
        val href = chapter.root.child("body").child("img").attributes.getValue("src")
        assertNull(book.resolveResourcePath(chapter.path, href))
        assertNull(book.coverPath)
    }

    @Test
    fun `严格路径拒绝编码斜杠时仍以解码键恢复图片和字体`() = withEpubBook(encodedSlashEntries()) { book ->
        assertEquals(2, book.resourceRepairCount)
        val chapter = book.loadChapter(0)
        val href = chapter.root.child("body").child("img").attributes.getValue("src")
        val imagePath = book.resolveResourcePath(chapter.path, href)
        assertEquals("OEBPS/images/sub/cover.bin", imagePath)
        assertEquals(imagePath, book.coverPath)
        assertEquals(
            "d788537e3c88d1d08530174d2cdfda04c495d47d124a0411866898fd677cb8f6",
            book.readResource(imagePath!!)?.toByteString()?.sha256()?.hex(),
        )
        assertEquals(listOf("OEBPS/fonts/sub/reader.bin"), book.fonts.map(EpubFontRef::path))
        assertContentEquals(fontBytes, book.readFont("OEBPS/fonts/sub/reader.bin")?.bytes)
    }

    @Test
    fun `重复嗅探href只计首次别名修复且大小写回退逐清单项计数`() {
        val duplicateSniff = repairCountEntries(
            """
                <item id="first" href="images/cover.jpg" media-type="image/jpeg"/>
                <item id="second" href="images/cover.jpg" media-type="image/jpeg"/>
            """.trimIndent(),
            mapOf("OEBPS/images/cover.bin" to pngBytes),
        )
        withEpubBook(duplicateSniff) { book -> assertEquals(1, book.resourceRepairCount) }

        val duplicateCaseFallback = repairCountEntries(
            """
                <item id="first" href="images/COVER.JPG" media-type="image/jpeg"/>
                <item id="second" href="images/COVER.JPG" media-type="image/jpeg"/>
            """.trimIndent(),
            mapOf("OEBPS/images/cover.jpg" to jpegBytes),
        )
        withEpubBook(duplicateCaseFallback) { book -> assertEquals(2, book.resourceRepairCount) }
    }

    @Test
    fun `同href图片与字体按各自媒体类别嗅探且缓存只计首次`() {
        val entries = repairCountEntries(
            """
                <item id="image" href="images/asset.jpg" media-type="image/jpeg"/>
                <item id="font" href="images/asset.jpg" media-type="font/ttf"/>
            """.trimIndent(),
            mapOf("OEBPS/images/asset.bin" to pngBytes),
        )
        withEpubBook(entries) { book ->
            assertEquals(1, book.resourceRepairCount)
            assertEquals("OEBPS/images/asset.bin", book.resolveResourcePath(
                "OEBPS/text/chapter.xhtml", "../images/asset.jpg",
            ))
        }
    }

    @Test
    fun `精确图片字体不计修复且打开后的只读计数保持不变`() {
        val exactEntries = repairCountEntries(
            """
                <item id="image" href="images/cover.png" media-type="image/png"/>
                <item id="font" href="fonts/reader.ttf" media-type="font/ttf"/>
            """.trimIndent(),
            mapOf("OEBPS/images/cover.png" to pngBytes, "OEBPS/fonts/reader.ttf" to fontBytes),
        )
        withEpubBook(exactEntries) { book -> assertEquals(0, book.resourceRepairCount) }

        withEpubBook(repairedEntries()) { book ->
            val initialCount = book.resourceRepairCount
            assertEquals(2, initialCount)
            book.loadChapter(0)
            book.readResource("OEBPS/images/cover.bin")
            book.readFont("OEBPS/fonts/reader.bin")
            assertEquals(initialCount, book.resourceRepairCount)
        }
    }

    @Test
    fun `唯一文件名回退计数而歧义和未恢复图片不计数`() {
        withEpubBook(repairCountEntries(
            "<item id=\"image\" href=\"missing/cover.png\" media-type=\"image/png\"/>",
            mapOf("OEBPS/images/cover.png" to pngBytes),
        )) { book -> assertEquals(1, book.resourceRepairCount) }

        withEpubBook(repairCountEntries(
            "<item id=\"image\" href=\"images/cover.jpg\" media-type=\"image/jpeg\"/>",
            mapOf(
                "OEBPS/images/a/cover.bin" to pngBytes,
                "OEBPS/images/b/cover.bin" to pngBytes,
            ),
        )) { book -> assertEquals(0, book.resourceRepairCount) }

        withEpubBook(repairCountEntries(
            "<item id=\"image\" href=\"images/missing.jpg\" media-type=\"image/jpeg\"/>",
            emptyMap(),
        )) { book -> assertEquals(0, book.resourceRepairCount) }

        withEpubBook(repairCountEntries(
            "<item id=\"image\" href=\"images/cover.png\" media-type=\"image/png\"/>",
            mapOf("OEBPS/images/cover.png" to pngBytes),
        )) { book -> assertEquals(0, book.resourceRepairCount) }

        withEpubBook(repairCountEntries(
            "<item id=\"other\" href=\"misc/missing.bin\" media-type=\"application/x-other\"/>",
            emptyMap(),
        )) { book -> assertEquals(0, book.resourceRepairCount) }
    }

    private fun repairedEntries(extraEntries: Map<String, ByteArray> = emptyMap()): Map<String, ByteArray> = mapOf(
        "mimetype" to "application/epub+zip".encodeToByteArray(),
        "META-INF/container.xml" to """
            <container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>
        """.trimIndent().encodeToByteArray(),
        "OEBPS/content.opf" to """
            <package><metadata/><manifest>
              <item id="chapter" href="text/chapter.xhtml" media-type="application/xhtml+xml"/>
              <item id="cover" href="images/cover.jpg" media-type="image/jpeg" properties="cover-image"/>
              <item id="reader-font" href="fonts/reader.ttf" media-type="font/ttf"/>
            </manifest><spine><itemref idref="chapter"/></spine></package>
        """.trimIndent().encodeToByteArray(),
        "OEBPS/text/chapter.xhtml" to """
            <html xmlns="http://www.w3.org/1999/xhtml"><body><img src="../images/cover.jpg"/></body></html>
        """.trimIndent().encodeToByteArray(),
        "OEBPS/images/cover.bin" to pngBytes,
        "OEBPS/fonts/reader.bin" to fontBytes,
    ) + extraEntries

    private fun encodedSlashEntries(): Map<String, ByteArray> = mapOf(
        "mimetype" to "application/epub+zip".encodeToByteArray(),
        "META-INF/container.xml" to """
            <container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>
        """.trimIndent().encodeToByteArray(),
        "OEBPS/content.opf" to """
            <package><metadata/><manifest>
              <item id="chapter" href="text/chapter.xhtml" media-type="application/xhtml+xml"/>
              <item id="cover" href="images/sub%2Fcover.jpg" media-type="image/jpeg" properties="cover-image"/>
              <item id="reader-font" href="fonts/sub%2Freader.ttf" media-type="font/ttf"/>
            </manifest><spine><itemref idref="chapter"/></spine></package>
        """.trimIndent().encodeToByteArray(),
        "OEBPS/text/chapter.xhtml" to """
            <html xmlns="http://www.w3.org/1999/xhtml"><body><img src="../images/sub%2Fcover.jpg"/></body></html>
        """.trimIndent().encodeToByteArray(),
        "OEBPS/images/sub/cover.bin" to pngBytes,
        "OEBPS/fonts/sub/reader.bin" to fontBytes,
    )

    private fun repairCountEntries(items: String, resources: Map<String, ByteArray>): Map<String, ByteArray> =
        mapOf(
            "mimetype" to "application/epub+zip".encodeToByteArray(),
            "META-INF/container.xml" to "<container><rootfiles><rootfile full-path=\"OEBPS/content.opf\"/></rootfiles></container>".encodeToByteArray(),
            "OEBPS/content.opf" to ("<package><metadata/><manifest>$items" +
                "<item id=\"chapter\" href=\"text/chapter.xhtml\" media-type=\"application/xhtml+xml\"/>" +
                "</manifest><spine><itemref idref=\"chapter\"/></spine></package>").encodeToByteArray(),
            "OEBPS/text/chapter.xhtml" to "<html><body><p>Body</p></body></html>".encodeToByteArray(),
        ) + resources

    private companion object {
        val pngBytes = "89504e470d0a1a0a0000000d49484452000000030000000208060000009d74661a0000001149444154789c63908bdaf21f8619903900a03d0d035931d3d40000000049454e44ae426082"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val fontBytes = byteArrayOf(0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        val jpegBytes = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte(), 0, 16, 0x4a, 0x46, 0x49, 0x46, 0, 1)
    }
}
