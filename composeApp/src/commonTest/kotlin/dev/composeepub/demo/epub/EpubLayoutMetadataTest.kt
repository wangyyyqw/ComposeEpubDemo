package dev.composeepub.demo.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EpubLayoutMetadataTest {
    @Test
    fun missingExtensionDefaultsToReflowWithoutWarning() = withEpubBook(layoutEntries()) { book ->
        assertEquals(EpubLayoutExtension.none, book.layoutExtension)
    }

    @Test
    fun readsRecognizedExtensionLayoutsAndPageDimensions() {
        val layouts = listOf(
            "reflow" to EpubLayoutType.Reflow,
            "fixed-page" to EpubLayoutType.FixedPage,
            "comics-frame" to EpubLayoutType.ComicsFrame,
            "transverse-comic" to EpubLayoutType.TransverseComic,
            "vertical-comic" to EpubLayoutType.VerticalComic,
        )
        for ((token, expected) in layouts) {
            withEpubBook(layoutEntries(extensionXml(token))) { book ->
                val extension = book.layoutExtension
                assertTrue(extension.sourceFound)
                assertEquals(expected, extension.layout)
                assertEquals(expected != EpubLayoutType.Reflow, extension.isFixedLike)
                assertEquals(640.0, extension.pageWidth)
                assertEquals(960.0, extension.pageHeight)
                assertEquals(2.0 / 3.0, extension.aspectRatio)
                assertTrue(extension.warnings.isEmpty())
                assertEquals(extension, book.loadChapter(0).layoutExtension)
            }
        }
    }

    @Test
    fun unknownLayoutFallsBackToReflowWithRecoverableWarning() =
        withEpubBook(layoutEntries(extensionXml("future-layout"))) { book ->
            assertEquals(EpubLayoutType.Reflow, book.layoutExtension.layout)
            assertTrue(book.layoutExtension.sourceFound)
            assertTrue(book.layoutExtension.warnings.isNotEmpty())
        }

    @Test
    fun malformedExtensionFallsBackToReflowWithRecoverableWarning() =
        withEpubBook(layoutEntries("<duokan-extension><display-options><layout>fixed-page")) { book ->
            assertEquals(EpubLayoutType.Reflow, book.layoutExtension.layout)
            assertTrue(book.layoutExtension.sourceFound)
            assertTrue(book.layoutExtension.warnings.isNotEmpty())
        }

    @Test
    fun retainsItemrefPropertiesWithoutTreatingStandardSpreadAsFullscreen() {
        val itemRefs = """
            <itemref idref="chapter" properties="page-spread-left page-spread-right"/>
            <itemref idref="second" properties="duokan-page-fullscreen duokan-page-fitwindow duokan-page-fullscreen-spread-left duokan-page-fullscreen-spread-right custom-token"/>
        """.trimIndent()
        withEpubBook(layoutEntries(itemRefs = itemRefs)) { book ->
            val standardSpread = book.spineProperties[0]
            assertEquals(listOf("page-spread-left", "page-spread-right"), standardSpread.tokens)
            assertFalse(standardSpread.fullScreen)
            assertFalse(standardSpread.fitWindow)
            assertFalse(standardSpread.spreadLeft)
            assertFalse(standardSpread.spreadRight)

            val duokan = book.spineProperties[1]
            assertEquals(
                listOf(
                    "duokan-page-fullscreen",
                    "duokan-page-fitwindow",
                    "duokan-page-fullscreen-spread-left",
                    "duokan-page-fullscreen-spread-right",
                    "custom-token",
                ),
                duokan.tokens,
            )
            assertTrue(duokan.fullScreen)
            assertTrue(duokan.fitWindow)
            assertTrue(duokan.spreadLeft)
            assertTrue(duokan.spreadRight)
            assertEquals(duokan, book.loadChapter(1).spineProperties)
        }
    }
}

private fun layoutEntries(
    extension: String? = null,
    itemRefs: String = "<itemref idref='chapter'/>",
): Map<String, ByteArray> = buildMap {
    put(
        "META-INF/container.xml",
        """
            <container><rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>
        """.trimIndent().encodeToByteArray(),
    )
    put(
        "OPS/book.opf",
        """
            <package>
              <metadata><title>元数据测试</title></metadata>
              <manifest>
                <item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>
                <item id="second" href="second.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine>$itemRefs</spine>
            </package>
        """.trimIndent().encodeToByteArray(),
    )
    put("OPS/chapter.xhtml", "<html><body>正文</body></html>".encodeToByteArray())
    put("OPS/second.xhtml", "<html><body>第二章</body></html>".encodeToByteArray())
    if (extension != null) put(DUOKAN_EXTENSION_PATH_FOR_TEST, extension.encodeToByteArray())
}

private fun extensionXml(layout: String): String =
    """
        <duokan-extension>
          <display-options>
            <layout value="$layout"/>
            <option name="page-width" value="640"/>
            <option name="page-height">960</option>
          </display-options>
        </duokan-extension>
    """.trimIndent()

private const val DUOKAN_EXTENSION_PATH_FOR_TEST = "META-INF/duokan-extension.xml"
