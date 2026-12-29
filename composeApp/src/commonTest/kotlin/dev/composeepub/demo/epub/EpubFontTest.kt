package dev.composeepub.demo.epub

import kotlin.experimental.xor
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import okio.ByteString.Companion.decodeHex

class EpubFontTest {
    @Test
    fun 字体完整路径优先精确匹配且仅在大小写唯一时恢复() {
        val entries = fontBook(listOf(
            FontEntry("正文.ttf", "font/ttf", syntheticTrueTypeFont()),
            FontEntry("Same.ttf", "font/ttf", syntheticTrueTypeFont()),
            FontEntry("same.ttf", "font/ttf", syntheticTrueTypeFont()),
        ))
        withEpubBook(entries) { book ->
            assertEquals("OPS/Fonts/正文.ttf", book.readFont("OPS/fonts/正文.TTF")?.path)
            assertEquals("OPS/Fonts/Same.ttf", book.readFont("OPS/Fonts/Same.ttf")?.path)
            assertEquals("OPS/Fonts/same.ttf", book.readFont("OPS/Fonts/same.ttf")?.path)
            assertNull(book.readFont("OPS/fonts/SAME.ttf"))
            assertNull(book.readFont("OPS/other/正文.ttf"))
        }
    }

    @Test
    fun restoresPlainIdpfAndAdobeFontsThroughBookEntryPoint() {
        val original = syntheticTrueTypeFont()
        val idpf = original.masked("91f2c13d3df7ccfc9163241cd626b90dfe81b5d6", 1040)
        val adobe = original.masked("a8c651f9ecdc43978130541c5ae4d7e1", 1024)
        val entries = fontBook(listOf(
            FontEntry("plain.ttf", "application/font-sfnt", original),
            FontEntry("藏书 idpf.ttf", "application/octet-stream", idpf, idpfAlgorithm),
            FontEntry("adobe.ttf", "application/x-font-ttf", adobe, adobeAlgorithm),
        ))
        withEpubBook(entries) { book ->
            assertEquals(listOf("plain.ttf", "藏书 idpf.ttf", "adobe.ttf").map { "OPS/Fonts/$it" }, book.fonts.map { it.path })
            assertEquals(listOf("font/ttf", "font/ttf", "font/ttf"), book.fonts.map { it.mediaType })
            val style = book.loadChapter(0).styleSheets.single()
            assertContains(style.text, "../Fonts/藏书%20idpf.ttf")
            val idpfPath = assertNotNull(resolveEpubPath(style.path, "../Fonts/藏书%20idpf.ttf#face"))
            assertEquals(book.fonts[1].path, idpfPath)
            for (ref in book.fonts) {
                val font = assertNotNull(book.readFont(ref.path))
                assertEquals(ref.path, font.path)
                assertEquals("font/ttf", font.mediaType)
                assertContentEquals(original, font.bytes)
            }
            assertContentEquals(idpf, book.readResource(idpfPath))
            assertContentEquals(original, book.readFont(idpfPath)?.bytes)
        }
    }

    @Test
    fun restoresShortWoffWithUtf8PublicationIdentifier() {
        val original = syntheticWoffFont()
        val protected = original.masked("0ef125abeba851a59da78877d27a5f70694f1ae8", 1040)
        val entries = fontBook(
            listOf(FontEntry("short.woff", "application/font-woff", protected, idpfAlgorithm)),
            identifier = "urn:demo:出版&#160;物😀",
        )
        withEpubBook(entries) { book ->
            val font = assertNotNull(book.readFont(book.fonts.single().path))
            assertEquals("font/woff", font.mediaType)
            assertContentEquals(original, font.bytes)
        }
    }

    @Test
    fun restoresIdpfFontFromFirstIdentifierWhenUniqueIdentifierCannotBeResolved() {
        val original = syntheticTrueTypeFont()
        val fallbackIdentifier = "urn:demo:fallback-id"
        val protected = original.masked("fd6a38dbaa1c9cdae36b181e8fb8e2a609f38321", 1040)

        for (uniqueIdentifier in listOf(null, "missing", "primary")) {
            val entries = fontBook(
                listOf(FontEntry("fallback.ttf", "font/ttf", protected, idpfAlgorithm)),
                identifier = "",
                uniqueIdentifier = uniqueIdentifier,
                fallbackIdentifier = fallbackIdentifier,
            )
            withEpubBook(entries) { book ->
                val font = assertNotNull(book.readFont(book.fonts.single().path))
                assertContentEquals(original, font.bytes, "unique-identifier=$uniqueIdentifier")
            }
        }
    }

    @Test
    fun `正式字体读取区分非空损坏与不可读取并保留保护和格式边界`() {
        val original = syntheticTrueTypeFont()
        val entries = fontBook(
            listOf(
                FontEntry("plain.ttf", "font/ttf", original),
                FontEntry("drm.ttf", "font/ttf", original, "http://www.w3.org/2001/04/xmlenc#aes128-cbc"),
                FontEntry("wrong-key.ttf", "font/ttf", original.masked("91f2c13d3df7ccfc9163241cd626b90dfe81b5d6", 1040), idpfAlgorithm),
                FontEntry("invalid-uuid.ttf", "font/ttf", original.masked("a8c651f9ecdc43978130541c5ae4d7e1", 1024), adobeAlgorithm),
                FontEntry("truncated.ttf", "font/ttf", original.copyOf(160)),
                FontEntry("invalid.ttf", "font/ttf", "坏字体".encodeToByteArray()),
                FontEntry("missing.ttf", "font/ttf", null),
                FontEntry("empty.ttf", "font/ttf", byteArrayOf()),
                FontEntry("unknown.pfb", "font/x-type1", original),
            ),
            identifier = "urn:demo:another-book",
        )
        withEpubBook(entries) { book ->
            assertEquals("html", book.loadChapter(0).root.tag)
            assertContentEquals(original, book.readFont("OPS/Fonts/plain.ttf")?.bytes)
            for (name in listOf("drm.ttf", "invalid-uuid.ttf", "missing.ttf", "empty.ttf", "unknown.pfb")) {
                assertNull(book.readFont("OPS/Fonts/$name"), name)
            }
            for (name in listOf("wrong-key.ttf", "truncated.ttf", "invalid.ttf")) {
                val font = assertNotNull(book.readFont("OPS/Fonts/$name"), name)
                assertNull(font.mediaType, name)
                assertEquals("OPS/Fonts/$name", font.path)
            }
            assertContentEquals(original.copyOf(160), book.readFont("OPS/Fonts/truncated.ttf")?.bytes)
            assertContentEquals("坏字体".encodeToByteArray(), book.readFont("OPS/Fonts/invalid.ttf")?.bytes)
            assertNull(book.readFont("https://example.org/plain.ttf"))
            book.close()
            assertFailsWith<IllegalStateException> { book.readFont("OPS/Fonts/plain.ttf") }
        }
    }
}

private const val idpfAlgorithm = "http://www.idpf.org/2008/embedding"
private const val adobeAlgorithm = "http://ns.adobe.com/pdf/enc#RC"
private const val uuidIdentifier = "urn:uuid:a8c6 51f9-&#10;ecdc-4397-8130-541c5ae4d7e1"

private data class FontEntry(val name: String, val mediaType: String, val bytes: ByteArray?, val algorithm: String? = null) {
    val href: String get() = name.replace(" ", "%20")
}

private fun fontBook(
    fonts: List<FontEntry>,
    identifier: String = uuidIdentifier,
    uniqueIdentifier: String? = "primary",
    fallbackIdentifier: String = "urn:demo:decoy",
): Map<String, ByteArray> {
    val fontItems = fonts.mapIndexed { index, font ->
        """<item id="f$index" href="Fonts/${font.href}" media-type="${font.mediaType}"/>"""
    }.joinToString("\n")
    val uniqueIdentifierAttribute = uniqueIdentifier?.let { " unique-identifier=\"$it\"" }.orEmpty()
    val encryptedItems = fonts.mapNotNull { font ->
        val algorithm = font.algorithm ?: return@mapNotNull null
        """
        <enc:EncryptedData><enc:EncryptionMethod Algorithm="$algorithm"/>
          <enc:CipherData><enc:CipherReference URI="OPS/Fonts/${font.href}"/></enc:CipherData>
        </enc:EncryptedData>
        """.trimIndent()
    }.joinToString("\n")
    return mapOf(
        "mimetype" to "application/epub+zip",
        "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="OPS/book.opf"/></rootfiles></container>""",
        "META-INF/encryption.xml" to """
            <encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container" xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
              $encryptedItems
            </encryption>
        """.trimIndent(),
        "OPS/book.opf" to """
            <package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/"$uniqueIdentifierAttribute version="3.0">
              <metadata><dc:identifier id="secondary">$fallbackIdentifier</dc:identifier>
                <dc:title>书内字体</dc:title><dc:identifier id="primary"> $identifier </dc:identifier>
              </metadata>
              <manifest><item id="chapter" href="Text/ch.xhtml" media-type="application/xhtml+xml"/>
                <item id="css" href="Styles/reader.css" media-type="text/css"/>$fontItems
              </manifest>
              <spine><itemref idref="chapter"/></spine>
            </package>
        """.trimIndent(),
        "OPS/Text/ch.xhtml" to """<html><head><link rel="stylesheet" href="../Styles/reader.css"/></head><body>甲 A</body></html>""",
        "OPS/Styles/reader.css" to """@font-face { font-family: "EPUB Probe"; src: url("../Fonts/藏书%20idpf.ttf"); }""",
    ).mapValues { (_, text) -> text.encodeToByteArray() } + fonts.mapNotNull { font ->
        font.bytes?.let { "OPS/Fonts/${font.name}" to it }
    }
}

// 测试键由 Python hashlib 和 uuid 独立计算，覆盖算法的两个字节边界。
private fun ByteArray.masked(hexKey: String, prefix: Int): ByteArray {
    val key = hexKey.decodeHex().toByteArray()
    return copyOf().apply { repeat(minOf(prefix, size)) { index -> this[index] = this[index] xor key[index % key.size] } }
}
