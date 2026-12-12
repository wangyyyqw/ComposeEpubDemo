package dev.composeepub.demo.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EpubDocumentTargetTest {
    @Test
    fun navTargetsLaterRepeatedSpineSlot() = withDuplicateSpineBook(
        navigation = """
            <html><body><nav id="toc"><ol>
              <li><a href="Text/ch.xhtml#chapter">章节</a></li>
            </ol></nav></body></html>
        """.trimIndent(),
    ) { book ->
        assertEquals(EpubTocSource.Nav, book.tocSource)
        val target = book.toc.single().target
        assertEquals(EpubDocumentTarget(1, duplicateChapterPath, "chapter"), target)
        assertEquals(1, book.loadChapter(target!!.chapterIndex).spineIndex)
    }

    @Test
    fun ncxTargetsLaterRepeatedSpineSlot() = withDuplicateSpineBook(
        ncx = """
            <ncx><navMap><navPoint>
              <navLabel><text>章节</text></navLabel>
              <content src="Text/ch.xhtml#chapter" />
            </navPoint></navMap></ncx>
        """.trimIndent(),
    ) { book ->
        assertEquals(EpubTocSource.Ncx, book.tocSource)
        val target = book.toc.single().target
        assertEquals(EpubDocumentTarget(1, duplicateChapterPath, "chapter"), target)
        assertEquals(1, book.loadChapter(target!!.chapterIndex).spineIndex)
    }

    @Test
    fun declaredHrefOverridesAnEarlierActualPathAliasForTheSameKey() {
        val targets = EpubDocumentTargets(
            listOf(
                EpubSpineItem(0, "OPS/shared.xhtml", "application/xhtml+xml", declaredPath = "OPS/old.xhtml"),
                EpubSpineItem(1, "OPS/actual.xhtml", "application/xhtml+xml", declaredPath = "OPS/shared.xhtml"),
            ),
        )

        assertEquals(
            EpubDocumentTarget(1, "OPS/actual.xhtml", "part"),
            targets.resolve(EpubDocumentReference("OPS/shared.xhtml", "part")),
        )
    }

    @Test
    fun resolvesUniqueCaseInsensitivePathAndUniqueBasenameFallback() {
        val targets = EpubDocumentTargets(
            listOf(EpubSpineItem(0, "OPS/Text/chapter.xhtml", "application/xhtml+xml")),
        )

        assertEquals(
            EpubDocumentTarget(0, "OPS/Text/chapter.xhtml", "case"),
            targets.resolve(EpubDocumentReference("ops/text/CHAPTER.XHTML", "case")),
        )
        assertEquals(
            EpubDocumentTarget(0, "OPS/Text/chapter.xhtml", "basename"),
            targets.resolve(EpubDocumentReference("Elsewhere/chapter.xhtml", "basename")),
        )
    }

    @Test
    fun rejectsAmbiguousBasenameFallback() {
        val targets = EpubDocumentTargets(
            listOf(
                EpubSpineItem(0, "OPS/Text/chapter.xhtml", "application/xhtml+xml"),
                EpubSpineItem(1, "Elsewhere/chapter.xhtml", "application/xhtml+xml"),
            ),
        )

        assertNull(targets.resolve(EpubDocumentReference("Missing/chapter.xhtml", null)))
    }
}

private const val duplicateChapterPath = "OPS/Text/ch.xhtml"

private fun withDuplicateSpineBook(
    navigation: String? = null,
    ncx: String? = null,
    test: (EpubBook) -> Unit,
) {
    val manifest = buildList {
        add("<item id=\"chapter\" href=\"Text/ch.xhtml\" media-type=\"application/xhtml+xml\"/>")
        if (navigation != null) {
            add("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>")
        }
        if (ncx != null) {
            add("<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>")
        }
    }.joinToString("\n")
    val entries = buildMap {
        put("mimetype", "application/epub+zip")
        put("META-INF/container.xml", "<container><rootfiles><rootfile full-path=\"OPS/book.opf\"/></rootfiles></container>")
        put(
            "OPS/book.opf",
            """
                <package version="3.0"><manifest>$manifest</manifest>
                  <spine toc="ncx"><itemref idref="chapter"/><itemref idref="chapter"/></spine>
                </package>
            """.trimIndent(),
        )
        put(duplicateChapterPath, "<html><body><p id=\"chapter\">正文</p></body></html>")
        navigation?.let { put("OPS/nav.xhtml", it) }
        ncx?.let { put("OPS/toc.ncx", it) }
    }.mapValues { (_, text) -> text.encodeToByteArray() }

    withEpubBook(entries, test = test)
}
