package dev.composeepub.demo.epub

import dev.composeepub.demo.position.ChapterCfiIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EpubLinksTest {
    @Test
    fun resolvesNotesOutsideSpineWithoutInventingChapterOrCfi() = withLinkedBook { book ->
        val chapter = book.loadChapter(0)
        val original = chapter.root
        val reference = chapter.links.single { it.href == "notes.xhtml#n1" && it.kind == EpubLinkKind.Footnote }
        val resolved = assertNotNull(book.resolveLink(chapter, reference.sourcePath))
        assertEquals("[1]", reference.label)
        assertEquals(EpubLinkKind.Footnote, reference.kind)
        assertEquals(EpubLinkDestination("OPS/notes.xhtml", "n1", null, null), resolved.destination)
        val note = assertNotNull(resolved.footnote)
        assertEquals("第一段注文\n第二段注文", note.text)
        assertEquals(listOf("OPS/images/note.png"), note.imagePaths)
        assertEquals("aside", note.root.tag)
        assertEquals("color:red", (note.root.children.filterIsInstance<EpubElement>().first()).attributes["style"])
        assertEquals(original, chapter.root)
        assertEquals(1, book.chapters.size)
    }

    @Test
    fun retainsBacklinksAndOrdinaryLinksWithoutTreatingThemAsNotes() = withLinkedBook { book ->
        val chapter = book.loadChapter(0)
        val ordinary = chapter.links.single { it.href == "#ordinary" }
        val resolved = assertNotNull(book.resolveLink(chapter, ordinary.sourcePath))
        assertEquals(EpubLinkKind.Link, ordinary.kind)
        assertNull(resolved.footnote)
        val destination = assertNotNull(resolved.destination)
        assertEquals(0, destination.chapterIndex)
        val index = ChapterCfiIndex(chapter)
        assertEquals(chapter.resolveFragment("ordinary"), index.resolve(assertNotNull(destination.cfi))?.sourcePath)

        val back = chapter.links.single { it.kind == EpubLinkKind.Backlink }
        assertEquals("返回", back.label)
        assertNull(assertNotNull(book.resolveLink(chapter, back.sourcePath)).footnote)
        assertTrue(chapter.links.none { it.href == "chapter.css" })
    }

    @Test
    fun extractsDirectMarkupAndImageNotesThroughTheOpenedBook() = withLinkedBook { book ->
        val chapter = book.loadChapter(0)
        val direct = chapter.links.single { it.inlineNote?.startsWith("<p>") == true }
        val note = assertNotNull(assertNotNull(book.resolveLink(chapter, direct.sourcePath)).footnote)
        assertEquals("直接注释", note.text)
        assertEquals(listOf("OPS/images/direct.png"), note.imagePaths)
        assertNull(note.definitionPath)
        val image = chapter.links.single { it.inlineNote == "图片注释" }
        assertEquals("图片注释", book.resolveLink(chapter, image.sourcePath)?.footnote?.text)
    }

    @Test
    fun resolvesDefinitionSemanticsAndSelectsOneNoteFromAGroup() = withLinkedBook { book ->
        val chapter = book.loadChapter(0)
        val semantic = chapter.links.single { it.href == "notes.xhtml#inside" }
        val footnote = assertNotNull(book.resolveLink(chapter, semantic.sourcePath)?.footnote)
        assertEquals(EpubLinkKind.Endnote, footnote.kind)
        assertEquals("一条尾注", footnote.text)
        assertEquals("li", footnote.root.tag)
        assertTrue(!footnote.text.contains("另一条"))
    }

    @Test
    fun leavesBrokenAndExternalTargetsUnresolved() = withLinkedBook { book ->
        val chapter = book.loadChapter(0)
        for (href in listOf("notes.xhtml#absent", "missing.xhtml#n1", "https://example.org/#n1")) {
            val link = chapter.links.single { it.href == href }
            val resolved = assertNotNull(book.resolveLink(chapter, link.sourcePath))
            assertNull(resolved.footnote, href)
            if (href != "notes.xhtml#absent") assertNull(resolved.destination, href)
        }
        assertNull(book.resolveLink(chapter, listOf(99)))
    }
}

private fun withLinkedBook(test: (EpubBook) -> Unit) {
    val entries = mapOf(
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
        "OPS/book.opf" to """
            <package><manifest>
              <item id="main" href="chapter.xhtml" media-type="application/xhtml+xml"/>
              <item id="notes" href="notes.xhtml" media-type="application/xhtml+xml"/>
            </manifest><spine><itemref idref="main"/></spine></package>
        """.trimIndent(),
        "OPS/chapter.xhtml" to """
            <html xmlns:epub="http://www.idpf.org/2007/ops"><head><link rel="stylesheet" href="chapter.css"/></head><body>
              <p>正文<a epub:type="noteref" href="notes.xhtml#n1">[1]</a></p>
              <p><a href="#ordinary">普通链接</a><span id="ordinary">普通目标</span></p>
              <a role="doc-backlink" href="notes.xhtml#n1">返回</a>
              <span data-wr-footernote="&lt;p&gt;直接注释&lt;img src='images/direct.png'/&gt;&lt;/p&gt;"></span>
              <img class="duokan-footnote" src="images/icon.png" alt="图片注释"/>
              <a href="notes.xhtml#inside">尾注</a>
              <a epub:type="noteref" href="notes.xhtml#absent">坏片段</a>
              <a epub:type="noteref" href="missing.xhtml#n1">坏文档</a>
              <a href="https://example.org/#n1">外链</a>
            </body></html>
        """.trimIndent(),
        "OPS/notes.xhtml" to """
            <html xmlns:epub="http://www.idpf.org/2007/ops"><body>
              <aside epub:type="footnote" id="n1"><p style="color:red">第一段注文</p>
                <p>第二段注文<img src="images/note.png"/></p><a epub:type="backlink" href="chapter.xhtml">返回</a></aside>
              <ol epub:type="endnotes"><li><span id="inside">一条尾注</span></li><li>另一条尾注</li></ol>
            </body></html>
        """.trimIndent(),
    )
    withEpubBook(entries.mapValues { it.value.encodeToByteArray() }, test = test)
}
