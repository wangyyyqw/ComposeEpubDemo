package dev.composeepub.demo.epub

import kotlin.test.Test
import kotlin.test.assertEquals

class EpubManifestInferenceTest {
    @Test
    fun infersFrozenMediaTypesFromTheHrefSuffix() {
        val cases = mapOf(
            "book.xhtml" to "application/xhtml+xml",
            "book.html" to "application/xhtml+xml",
            "book.htm" to "application/xhtml+xml",
            "style.css" to "text/css",
            "toc.ncx" to "application/x-dtbncx+xml",
            "package.opf" to "application/oebps-package+xml",
            "script.js" to "text/javascript",
            "font.otf" to "application/vnd.ms-opentype",
            "font.ttf" to "application/font-sfnt",
            "font.woff" to "application/font-woff",
            "cover.png" to "image/png",
            "cover.jpg" to "image/jpeg",
            "cover.jpeg" to "image/jpeg",
            "cover.gif" to "image/gif",
            "cover.svg" to "image/svg+xml",
            "cover.webp" to "image/webp",
            "cover.PNG" to "image/png",
            "unknown.bin" to "",
            "no-extension" to "",
            "cover.png?download=1" to "",
        )
        for ((href, expected) in cases) {
            assertEquals(expected, inferEpubManifestMediaType(href), href)
        }
    }

    @Test
    fun inferredXhtmlAndImageTypesDriveNavigationAndCoverSelection() = withEpubBook(
        mapOf(
            "mimetype" to "application/epub+zip".encodeToByteArray(),
            "META-INF/container.xml" to """
                <container><rootfiles><rootfile full-path="OPS/book.opf"/></rootfiles></container>
            """.trimIndent().encodeToByteArray(),
            "OPS/book.opf" to """
                <package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/" version="3.0">
                  <metadata><dc:title>Inference</dc:title></metadata>
                  <manifest>
                    <item id="chapter" href="Text/chapter.xhtml" media-type="application/xhtml+xml"/>
                    <item id="navigation" href="Navigation/nav.XHTML"/>
                    <item id="cover" href="Images/Cover.PNG" properties="cover-image"/>
                  </manifest>
                  <spine><itemref idref="chapter"/></spine>
                </package>
            """.trimIndent().encodeToByteArray(),
            "OPS/Text/chapter.xhtml" to "<html><body><p id=\"chapter\">正文</p></body></html>".encodeToByteArray(),
            "OPS/Navigation/nav.XHTML" to """
                <html xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol>
                  <li><a href="../Text/chapter.xhtml#chapter">目录</a></li>
                </ol></nav></body></html>
            """.trimIndent().encodeToByteArray(),
            "OPS/Images/Cover.PNG" to byteArrayOf(1),
        ),
    ) { book ->
        assertEquals(EpubTocSource.Nav, book.tocSource)
        assertEquals("目录", book.toc.single().title)
        assertEquals("OPS/Images/Cover.PNG", book.coverPath)
    }
}
