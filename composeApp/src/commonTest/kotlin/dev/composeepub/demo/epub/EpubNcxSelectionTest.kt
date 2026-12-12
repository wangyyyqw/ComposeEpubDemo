package dev.composeepub.demo.epub

import kotlin.test.Test
import kotlin.test.assertEquals

/** 冻结 importer NCX 候选只选一个；失败后直接退到 spine，NAV 保持最高优先。 */
class EpubNcxSelectionTest {
    @Test
    fun inferredUppercaseNcxMediaTypePrecedesLaterDeclaredNcx() = withEpubBook(
        ncxSelectionEntries(
            items = listOf(
                NcxManifestItem("a", "Text/a.xhtml", XHTML),
                NcxManifestItem("b", "Text/b.xhtml", XHTML),
                NcxManifestItem("inferred", "NCX/inferred.NCX", ""),
                NcxManifestItem("explicit", "NCX/explicit.ncx", NCX),
            ),
            tocId = "toc-id",
            documents = mapOf(
                "NCX/inferred.NCX" to ncx("Inferred Uppercase NCX", "inferred"),
                "NCX/explicit.ncx" to ncx("Later Explicit NCX", "explicit"),
            ),
        ),
    ) { book ->
        assertEquals(EpubTocSource.Ncx, book.tocSource)
        assertEquals(
            listOf(EpubTocEntry("Inferred Uppercase NCX", EpubDocumentTarget(1, "OPS/Text/b.xhtml", "inferred"), playOrder = 1)),
            book.toc,
        )
    }

    @Test
    fun typedNcxWithoutHrefIsSkippedBeforeLaterValidNcx() = withEpubBook(
        ncxSelectionEntries(
            items = listOf(
                NcxManifestItem("a", "Text/a.xhtml", XHTML),
                NcxManifestItem("b", "Text/b.xhtml", XHTML),
                NcxManifestItem("no-href", "", NCX),
                NcxManifestItem("later", "NCX/later.ncx", NCX),
            ),
            tocId = "later",
            documents = mapOf("NCX/later.ncx" to ncx("Later Valid NCX", "later")),
        ),
    ) { book ->
        assertEquals(EpubTocSource.Ncx, book.tocSource)
        assertEquals(
            listOf(EpubTocEntry("Later Valid NCX", EpubDocumentTarget(1, "OPS/Text/b.xhtml", "later"), playOrder = 1)),
            book.toc,
        )
    }

    @Test
    fun hrefIsTrimmedBeforeNcxExtensionInferenceAndResolution() = withEpubBook(
        ncxSelectionEntries(
            items = listOf(
                NcxManifestItem("a", "Text/a.xhtml", XHTML),
                NcxManifestItem("b", "Text/b.xhtml", XHTML),
                NcxManifestItem("spaced", "  NCX/spaced.NCX  ", ""),
            ),
            tocId = null,
            documents = mapOf("NCX/spaced.NCX" to ncx("Trimmed NCX Href", "spaced")),
        ),
    ) { book ->
        assertEquals(EpubTocSource.Ncx, book.tocSource)
        assertEquals(
            listOf(EpubTocEntry("Trimmed NCX Href", EpubDocumentTarget(1, "OPS/Text/b.xhtml", "spaced"), playOrder = 1)),
            book.toc,
        )
    }

    @Test
    fun hreflessNavigationItemDoesNotMaskLaterValidNavigation() = withEpubBook(
        ncxSelectionEntries(
            items = listOf(
                NcxManifestItem("a", "Text/a.xhtml", XHTML),
                NcxManifestItem("b", "Text/b.xhtml", XHTML),
                NcxManifestItem("nav-empty", "", XHTML, "nav"),
                NcxManifestItem("nav", "Navigation/nav.xhtml", XHTML, "nav"),
                NcxManifestItem("ncx", "NCX/typed.ncx", NCX),
            ),
            tocId = null,
            documents = mapOf(
                "Navigation/nav.xhtml" to """<html xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol><li><a href="../Text/a.xhtml#nav">Valid NAV After Blank</a></li></ol></nav></body></html>""",
                "NCX/typed.ncx" to ncx("NCX Must Lose", "ncx"),
            ),
        ),
    ) { book ->
        assertEquals(EpubTocSource.Nav, book.tocSource)
        assertEquals(
            listOf(EpubTocEntry("Valid NAV After Blank", EpubDocumentTarget(0, "OPS/Text/a.xhtml", "nav"))),
            book.toc,
        )
    }

    @Test
    fun mediaTypeChoosesFirstDeclaredBeforeLaterTypeAndSpineId() = withEpubBook(
        ncxSelectionEntries(
            items = listOf(
                NcxManifestItem("a", "Text/a.xhtml", XHTML),
                NcxManifestItem("b", "Text/b.xhtml", XHTML),
                NcxManifestItem("typed-first", "NCX/typed-first.ncx", NCX),
                NcxManifestItem("typed-second", "NCX/typed-second.ncx", NCX),
                NcxManifestItem("toc-id", "NCX/toc-id.xml", "application/octet-stream"),
            ),
            tocId = "toc-id",
            documents = mapOf(
                "NCX/typed-first.ncx" to ncx("Media First", "b"),
                "NCX/typed-second.ncx" to ncx("Media Second", "b"),
                "NCX/toc-id.xml" to ncx("Toc Id", "b"),
            ),
        ),
    ) { book ->
        assertEquals(EpubTocSource.Ncx, book.tocSource)
        assertEquals(
            listOf(EpubTocEntry("Media First", EpubDocumentTarget(1, "OPS/Text/b.xhtml", "b"), playOrder = 1)),
            book.toc,
        )
    }

    @Test
    fun exactMediaTypePrecedesEarlierExtensionAndSpineIdCandidates() = withEpubBook(
        ncxSelectionEntries(
            items = listOf(
                NcxManifestItem("a", "Text/a.xhtml", XHTML),
                NcxManifestItem("b", "Text/b.xhtml", XHTML),
                NcxManifestItem("extension-first", "NCX/extension-first.ncx", "application/octet-stream"),
                NcxManifestItem("exact-later", "NCX/exact-later.xml", NCX),
            ),
            tocId = "extension-first",
            documents = mapOf(
                "NCX/extension-first.ncx" to ncx("Earlier Extension Candidate", "extension-first"),
                "NCX/exact-later.xml" to ncx("Later Exact Media Type", "exact-later"),
            ),
        ),
    ) { book ->
        assertEquals(EpubTocSource.Ncx, book.tocSource)
        assertEquals(
            listOf(EpubTocEntry("Later Exact Media Type", EpubDocumentTarget(1, "OPS/Text/b.xhtml", "exact-later"), playOrder = 1)),
            book.toc,
        )
    }

    @Test
    fun ncxExtensionPrecedesSpineTocIdWhenNoExactMediaTypeExists() = withEpubBook(
        ncxSelectionEntries(
            items = listOf(
                NcxManifestItem("a", "Text/a.xhtml", XHTML),
                NcxManifestItem("b", "Text/b.xhtml", XHTML),
                NcxManifestItem("extension", "NCX/Extension.NCX", "application/octet-stream"),
                NcxManifestItem("toc-id", "NCX/toc-id.xml", "application/octet-stream"),
            ),
            tocId = "toc-id",
            documents = mapOf(
                "NCX/Extension.NCX" to ncx("Extension Candidate", "b"),
                "NCX/toc-id.xml" to ncx("Toc Id Candidate", "b"),
            ),
        ),
    ) { book ->
        assertEquals(EpubTocSource.Ncx, book.tocSource)
        assertEquals(
            listOf(EpubTocEntry("Extension Candidate", EpubDocumentTarget(1, "OPS/Text/b.xhtml", "b"), playOrder = 1)),
            book.toc,
        )
    }

    @Test
    fun ncxExtensionCandidateUsesRawHrefRatherThanNormalizedPath() = withEpubBook(
        ncxSelectionEntries(
            items = listOf(
                NcxManifestItem("a", "Text/a.xhtml", XHTML),
                NcxManifestItem("b", "Text/b.xhtml", XHTML),
                NcxManifestItem("query", "NCX/ignored.ncx?download=1", "application/octet-stream"),
                NcxManifestItem("toc-id", "NCX/toc-id.xml", "application/octet-stream"),
            ),
            tocId = "toc-id",
            documents = mapOf(
                "NCX/ignored.ncx" to ncx("Normalized Path Must Not Win", "b"),
                "NCX/toc-id.xml" to ncx("Raw Href Toc Id", "b"),
            ),
        ),
    ) { book ->
        assertEquals(EpubTocSource.Ncx, book.tocSource)
        assertEquals(
            listOf(EpubTocEntry("Raw Href Toc Id", EpubDocumentTarget(1, "OPS/Text/b.xhtml", "b"), playOrder = 1)),
            book.toc,
        )
    }

    @Test
    fun spineTocIdIsUsedAfterMediaTypeAndExtensionCandidatesAreAbsent() = withEpubBook(
        ncxSelectionEntries(
            items = listOf(
                NcxManifestItem("a", "Text/a.xhtml", XHTML),
                NcxManifestItem("b", "Text/b.xhtml", XHTML),
                NcxManifestItem("toc-id", "NCX/custom-index.bin", "application/octet-stream"),
            ),
            tocId = "toc-id",
            documents = mapOf("NCX/custom-index.bin" to ncx("Toc Id Last", "b")),
        ),
    ) { book ->
        assertEquals(EpubTocSource.Ncx, book.tocSource)
        assertEquals(
            listOf(EpubTocEntry("Toc Id Last", EpubDocumentTarget(1, "OPS/Text/b.xhtml", "b"), playOrder = 1)),
            book.toc,
        )
    }

    @Test
    fun uppercaseMediaTypeIsNotAnExactCandidate() = withEpubBook(
        ncxSelectionEntries(
            items = listOf(
                NcxManifestItem("a", "Text/a.xhtml", XHTML),
                NcxManifestItem("b", "Text/b.xhtml", XHTML),
                NcxManifestItem("uppercase", "NCX/uppercase.bin", "APPLICATION/X-DTBNCX+XML"),
                NcxManifestItem("exact", "NCX/exact.bin", NCX),
            ),
            tocId = "uppercase",
            documents = mapOf(
                "NCX/uppercase.bin" to ncx("Uppercase Type", "b"),
                "NCX/exact.bin" to ncx("Exact Media Type", "b"),
            ),
        ),
    ) { book ->
        assertEquals(EpubTocSource.Ncx, book.tocSource)
        assertEquals(
            listOf(EpubTocEntry("Exact Media Type", EpubDocumentTarget(1, "OPS/Text/b.xhtml", "b"), playOrder = 1)),
            book.toc,
        )
    }

    @Test
    fun validNavRemainsAheadOfEveryNcxCandidate() = withEpubBook(
        ncxSelectionEntries(
            items = listOf(
                NcxManifestItem("a", "Text/a.xhtml", XHTML),
                NcxManifestItem("b", "Text/b.xhtml", XHTML),
                NcxManifestItem("nav", "Navigation/nav.xhtml", XHTML, "nav"),
                NcxManifestItem("typed", "NCX/typed.ncx", NCX),
                NcxManifestItem("extension", "NCX/extension.ncx", "application/octet-stream"),
                NcxManifestItem("toc-id", "NCX/toc-id.xml", "application/octet-stream"),
            ),
            tocId = "toc-id",
            documents = mapOf(
                "Navigation/nav.xhtml" to """<html xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol><li><a href="../Text/a.xhtml#a">NAV Wins</a></li></ol></nav></body></html>""",
                "NCX/typed.ncx" to ncx("NCX Type", "b"),
                "NCX/extension.ncx" to ncx("NCX Extension", "b"),
                "NCX/toc-id.xml" to ncx("NCX Toc Id", "b"),
            ),
        ),
    ) { book ->
        assertEquals(EpubTocSource.Nav, book.tocSource)
        assertEquals(
            listOf(EpubTocEntry("NAV Wins", EpubDocumentTarget(0, "OPS/Text/a.xhtml", "a"))),
            book.toc,
        )
    }

    @Test
    fun failedSelectedNcxDoesNotFallThroughToAnotherCandidate() {
        val cases = listOf(
            NcxFailure.Missing,
            NcxFailure.Malformed,
            NcxFailure.Empty,
        )
        for (failure in cases) {
            val selectedHref = when (failure) {
                NcxFailure.Missing -> "NCX/missing.ncx"
                NcxFailure.Malformed -> "NCX/broken.ncx"
                NcxFailure.Empty -> "NCX/empty.ncx"
            }
            val documents = buildMap {
                put("NCX/extension.ncx", ncx("Should Not Be Used", "b"))
                put("NCX/toc-id.xml", ncx("Toc Id Should Not Be Used", "b"))
                when (failure) {
                    NcxFailure.Malformed -> put("NCX/broken.ncx", "<ncx><navMap><navPoint>")
                    NcxFailure.Empty -> put("NCX/empty.ncx", "<ncx><navMap/></ncx>")
                    else -> Unit
                }
            }
            withEpubBook(
                ncxSelectionEntries(
                    items = listOf(
                        NcxManifestItem("a", "Text/a.xhtml", XHTML),
                        NcxManifestItem("b", "Text/b.xhtml", XHTML),
                        NcxManifestItem("typed", selectedHref, NCX),
                        NcxManifestItem("extension", "NCX/extension.ncx", "application/octet-stream"),
                        NcxManifestItem("toc-id", "NCX/toc-id.xml", "application/octet-stream"),
                    ),
                    tocId = "toc-id",
                    documents = documents,
                ),
            ) { book ->
                assertEquals(EpubTocSource.Spine, book.tocSource, failure.name)
                assertEquals(
                    listOf(
                        EpubTocEntry("a.xhtml", EpubDocumentTarget(0, "OPS/Text/a.xhtml")),
                        EpubTocEntry("b.xhtml", EpubDocumentTarget(1, "OPS/Text/b.xhtml")),
                    ),
                    book.toc,
                    failure.name,
                )
            }
        }
    }

}

private enum class NcxFailure { Missing, Malformed, Empty }
private data class NcxManifestItem(val id: String, val href: String, val mediaType: String, val properties: String = "")

private const val XHTML = "application/xhtml+xml"
private const val NCX = "application/x-dtbncx+xml"

private fun ncx(title: String, fragment: String): String =
    """<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap><navPoint id="entry" playOrder="1"><navLabel><text>$title</text></navLabel><content src="../Text/b.xhtml#$fragment"/></navPoint></navMap></ncx>"""

private fun ncxSelectionEntries(
    items: List<NcxManifestItem>,
    tocId: String?,
    documents: Map<String, String>,
): Map<String, ByteArray> {
    val manifest = items.joinToString("") { item ->
        "<item id=\"${item.id}\" href=\"${item.href}\"" +
            (if (item.mediaType.isEmpty()) "" else " media-type=\"${item.mediaType}\"") +
            (if (item.properties.isEmpty()) "" else " properties=\"${item.properties}\"") + "/>"
    }
    val toc = tocId?.let { " toc=\"$it\"" }.orEmpty()
    val entries = linkedMapOf(
        "mimetype" to "application/epub+zip",
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path=\"OPS/book.opf\"/></rootfiles></container>",
        "OPS/book.opf" to "<package version=\"3.0\"><metadata/><manifest>$manifest</manifest><spine$toc><itemref idref=\"a\"/><itemref idref=\"b\"/></spine></package>",
        "OPS/Text/a.xhtml" to "<html><body><p id=\"a\">章节甲</p></body></html>",
        "OPS/Text/b.xhtml" to "<html><body><p id=\"b\">章节乙</p></body></html>",
    )
    for ((path, text) in documents) entries["OPS/$path"] = text
    return entries.mapValues { (_, text) -> text.encodeToByteArray() }
}
