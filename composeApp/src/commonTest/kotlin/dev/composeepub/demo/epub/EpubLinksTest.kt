package dev.composeepub.demo.epub

import dev.composeepub.demo.position.ChapterCfiIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EpubLinksTest {
    @Test
    fun 重复引用保留首次匹配的脚注与普通目标() {
        val body = buildString {
            repeat(50) { append("<a href='#tip' id='ref$it'>引用$it</a>") }
            append("<a href='#shared'>普通链接</a>")
            append("<aside xml:id='tip' epub:type='FOOTNOTE'><p>第一条注文</p>")
            append("<a class='misc&#160;FOOTNOTE-BACKREF' href='#ref0' title='正文摘录'>返回</a></aside>")
            append("<aside id='tip' epub:type='endnote'>后面的同名注文</aside>")
            append("<p xml:id='shared'>普通正文</p><aside id='shared' epub:type='footnote'>后面的脚注</aside>")
        }
        withEpubBook(linkCancellationBookEntries(body)) { book ->
            val chapter = book.loadChapter(0)
            val references = chapter.links.filter { it.href == "#tip" }
            assertEquals(List(50) { "引用$it" }, references.map { it.label })
            assertTrue(references.all { it.kind == EpubLinkKind.Footnote && it.inlineNote == null })
            assertEquals(50, references.map { it.sourcePath }.toSet().size)
            assertEquals("第一条注文", book.resolveLink(chapter, references.last().sourcePath)?.footnote?.text)
            assertEquals(EpubLinkKind.Link, chapter.links.single { it.href == "#shared" }.kind)
            assertEquals(EpubLinkKind.Backlink, chapter.links.single { it.href == "#ref0" }.kind)
        }
    }

    @Test
    fun 脚注属性保留各自的大小写和分词规则() {
        val attributes = listOf(
            "role" to "DOC-NOTEREF",
            "role" to "doc-noteref other",
            "epub:type" to "other\u00a0NoTeReF",
            "x:type" to "NoTeReF",
            "x:type" to "other noteref",
            "READER_FOOTER_NOTE" to "属性正文",
        )
        val anchors = attributes.mapIndexed { index, (name, value) ->
            EpubElement("a", mapOf("href" to "#ordinary", name to value), listOf(EpubText("引用$index")))
        }
        val chapter = EpubChapter(0, "chapter.xhtml", EpubElement("body", emptyMap(), anchors), emptyList())
        val footnote = EpubLinkKind.Footnote
        val link = EpubLinkKind.Link
        assertEquals(listOf(footnote, link, footnote, link, footnote, footnote), chapter.links.map { it.kind })
        assertEquals("属性正文", chapter.links.last().inlineNote)
    }

    @Test
    fun 脚注链接优先目标定义且不覆盖显式属性注文() = withLinkedBook { book ->
        val chapter = book.loadChapter(0)
        fun resolve(label: String): EpubFootnote {
            val link = chapter.links.single { it.label == label }
            return assertNotNull(book.resolveLink(chapter, link.sourcePath)?.footnote)
        }
        val linked = resolve("跨章注")
        assertEquals("第一段注文\n第二段注文", linked.text)
        assertEquals(listOf("OPS/images/note.png"), linked.imagePaths)
        assertEquals("备用文字", resolve("失效注").text)
        assertEquals("独立注文", resolve("独立注").text)
        assertEquals("属性正文", resolve("属性注").text)
    }

    @Test
    fun 多看简易脚注仅在缺失目标时使用纯文本替代内容() = withLinkedBook { book ->
        val chapter = book.loadChapter(0)
        fun note(label: String): EpubFootnote? {
            val link = chapter.links.single { it.label == label }
            return book.resolveLink(chapter, link.sourcePath)?.footnote
        }
        assertEquals("注释<一>", note("简注")?.text)
        assertTrue(assertNotNull(note("富注")).imagePaths.isNotEmpty())
        assertNull(note("普通链接"))
    }

    @Test
    fun `脚注图片导出解码整串并保留 query 与 fragment`() = withEpubBook(
        mapOf(
            "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
            "OPS/book.opf" to "<package><manifest><item id='main' href='text/chapter.xhtml' media-type='application/xhtml+xml'/></manifest><spine><itemref idref='main'/></spine></package>",
            "OPS/text/chapter.xhtml" to "<html><body><span data-wr-footernote='file:../images/teal%20card.png?rev=1#part'>[图]</span></body></html>",
            "OPS/images/teal card.png" to "image",
        ).mapValues { it.value.encodeToByteArray() },
    ) { book ->
        val chapter = book.loadChapter(0)
        val link = chapter.links.single()
        val note = assertNotNull(book.resolveLink(chapter, link.sourcePath)?.footnote)
        val path = note.imagePaths.single()
        assertEquals("OPS/images/teal card.png?rev=1#part", path)
        assertEquals("OPS/images/teal card.png", book.resolveResourcePath("", path))
        assertEquals("image", book.readResource(assertNotNull(book.resolveResourcePath("", path)))?.decodeToString())
    }

    @Test
    fun `脚注图片非法百分号转义会使直接与链接注释解析失败`() {
        for (href in listOf("a%b%20card.png", "a%.png", "a%2.png", "a%G0.png", "中文%20card.png")) {
            withFootnoteImageBook(href) { book, chapter ->
                val references = chapter.links.filter { it.inlineNote != null || it.href == "notes.xhtml#n" }
                assertEquals(2, references.size)
                for (reference in references) {
                    assertFailsWith<IllegalArgumentException>(href) {
                        book.resolveLink(chapter, reference.sourcePath)
                    }
                }
            }
        }
    }

    @Test
    fun `脚注图片保留非法UTF8转义并解码合法保留字符`() = withFootnoteImageBook("%FF.png") { book, chapter ->
        val direct = chapter.links.single { it.inlineNote != null }
        val directNote = assertNotNull(book.resolveLink(chapter, direct.sourcePath)?.footnote)
        assertEquals("OPS/images/%FF.png", directNote.imagePaths.single())

        val linked = chapter.links.single { it.href == "notes.xhtml#n" }
        val linkedNote = assertNotNull(book.resolveLink(chapter, linked.sourcePath)?.footnote)
        assertEquals("OPS/images/%FF.png", linkedNote.imagePaths.single())
    }

    @Test
    fun `脚注图片合法转义保留编码井号问号`() = withFootnoteImageBook("a%23b%3Frev=1.png") { book, chapter ->
        val direct = chapter.links.single { it.inlineNote != null }
        val note = assertNotNull(book.resolveLink(chapter, direct.sourcePath)?.footnote)
        assertEquals("OPS/images/a#b?rev=1.png", note.imagePaths.single())
    }

    @Test
    fun collapsesLineBreaksAndWhitespaceInReferenceLabels() = withEpubBook(
        mapOf(
            "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
            "OPS/book.opf" to "<package><manifest><item id='main' href='chapter.xhtml' media-type='application/xhtml+xml'/></manifest><spine><itemref idref='main'/></spine></package>",
            "OPS/chapter.xhtml" to "<html><body><a href='#note'>[7] MiXeD A B<br/>C</a></body></html>",
        ).mapValues { it.value.encodeToByteArray() },
    ) { book ->
        val chapter = book.loadChapter(0)
        assertEquals("[7] MiXeD A B C", chapter.links.single().label)
    }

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
    fun resolvesAttributeImagePathsFromEachSourceChapter() = withAttributeImageBook { book ->
        val cases = listOf(
            Triple(0, "[file]", "OPS/images/note card.svg"),
            Triple(0, "[encoded]", "OPS/images/注 card.SVG?version=1#crop"),
            Triple(1, "[local]", "OPS/appendix/cards/local.svg"),
        )
        for ((chapterIndex, label, path) in cases) {
            val chapter = book.loadChapter(chapterIndex)
            val original = chapter.root
            val reference = chapter.links.single { it.label == label }
            val resolved = assertNotNull(book.resolveLink(chapter, reference.sourcePath))
            val note = assertNotNull(resolved.footnote)
            assertEquals(EpubLinkKind.Footnote, reference.kind)
            assertEquals("", note.text)
            assertEquals(listOf(path), note.imagePaths)
            assertEquals(ATTRIBUTE_NOTE_SVG, book.readResource(path.substringBefore('?').substringBefore('#'))?.decodeToString())
            assertNull(resolved.destination)
            assertNull(note.definitionPath)
            val image = note.root.children.filterIsInstance<EpubElement>().single()
            assertEquals("img", image.tag)
            assertEquals(path.substringBefore('?').substringBefore('#'), resolveEpubPath(chapter.path, assertNotNull(image.attributes["src"])))
            assertEquals(original, chapter.root)
        }
    }

    @Test
    fun preservesCrossChapterDestinationCfiForAnAttributeImageNote() = withAttributeImageBook { book ->
        val chapter = book.loadChapter(0)
        val reference = chapter.links.single { it.label == "[cross]" }
        val resolved = assertNotNull(book.resolveLink(chapter, reference.sourcePath))
        val destination = assertNotNull(resolved.destination)
        assertEquals("OPS/appendix/notes.xhtml", destination.path)
        assertEquals("target", destination.fragment)
        assertEquals(1, destination.chapterIndex)
        val target = book.loadChapter(1)
        assertEquals(target.resolveFragment("target"),
            ChapterCfiIndex(target).resolve(assertNotNull(destination.cfi))?.sourcePath)
        // 图片仍相对引用所在章解析，不能误用链接目标章的目录。
        val note = assertNotNull(resolved.footnote)
        assertEquals(listOf("OPS/images/note card.svg"), note.imagePaths)
        assertEquals("", note.text)
    }

    @Test
    fun retainsMissingAttributeImageAsAnUnloadedResource() = withAttributeImageBook { book ->
        val chapter = book.loadChapter(0)
        val reference = chapter.links.single { it.label == "[missing]" }
        val resolved = assertNotNull(book.resolveLink(chapter, reference.sourcePath))
        val note = assertNotNull(resolved.footnote)
        assertEquals(listOf("OPS/images/missing.png"), note.imagePaths)
        assertNull(book.readResource(note.imagePaths.single()))
        assertEquals("", note.text)
        assertNull(resolved.destination)
    }

    @Test
    fun separatesAttributeTextAndMarkupFromImageSourcesAndIconAlt() = withAttributeImageBook { book ->
        val chapter = book.loadChapter(0)
        val original = chapter.root
        val cases = listOf(
            Triple("[text]", "这里提到 note.svg", emptyList()),
            Triple("[html]", "HTML 正文", listOf("OPS/images/note card.svg")),
            Triple("[mixed]", "组合正文", listOf("OPS/images/note card.svg")),
            Triple("", "literal.svg", emptyList()),
        )
        for ((label, text, images) in cases) {
            val reference = chapter.links.single { it.label == label }
            val note = assertNotNull(book.resolveLink(chapter, reference.sourcePath)?.footnote)
            assertEquals(EpubLinkKind.Footnote, reference.kind)
            assertEquals(text, note.text, label)
            assertEquals(images, note.imagePaths, label)
        }
        assertEquals(original, chapter.root)
    }

    @Test
    fun preservesReedenTextWhenItResemblesAnImageSource() = withAttributeImageBook { book ->
        val chapter = book.loadChapter(0)
        for ((label, text) in listOf("[reeden-extension]" to "literal.svg", "[reeden-file]" to "file:../images/note.svg")) {
            val reference = chapter.links.single { it.label == label }
            val note = assertNotNull(book.resolveLink(chapter, reference.sourcePath)?.footnote)
            assertEquals(text, reference.inlineNote)
            assertEquals(text, note.text)
            assertTrue(note.imagePaths.isEmpty())
        }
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
              <p><a alt="不使用" href="#ordinary">普通链接</a><span id="ordinary">普通目标</span></p>
              <a role="doc-backlink" href="notes.xhtml#n1">返回</a>
              <span data-wr-footernote="&lt;p&gt;直接注释&lt;img src='images/direct.png'/&gt;&lt;/p&gt;"></span>
              <img class="duokan-footnote" src="images/icon.png" alt="图片注释"/>
              <a href="notes.xhtml#inside">尾注</a>
              <a epub:type="noteref" href="notes.xhtml#absent">坏片段</a>
              <a epub:type="noteref" href="missing.xhtml#n1">坏文档</a>
              <a href="https://example.org/#n1">外链</a>
              <a class="duokan-footnote" href="#missing" alt="注释&lt;一&gt;">简注</a>
              <a class="duokan-footnote" href="./notes.xhtml#n1" alt="不覆盖">富注</a>
              <a epub:type="noteref" href="./notes.xhtml#n1" title="多条摘录">跨章注</a>
              <a class="duokan-footnote" href="#missing" title="备用文字">失效注</a>
              <a title="独立注文">独立注</a>
              <a class="duokan-footnote" href="./notes.xhtml#n1" title="多条摘录" data-wr-footernote="属性正文">属性注</a>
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

private const val ATTRIBUTE_NOTE_SVG = "<svg xmlns='http://www.w3.org/2000/svg' width='1' height='1'/>"

private fun withFootnoteImageBook(href: String, test: (EpubBook, EpubChapter) -> Unit) {
    val entries = mapOf(
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
        "OPS/book.opf" to "<package><manifest><item id='main' href='text/chapter.xhtml' media-type='application/xhtml+xml'/><item id='notes' href='text/notes.xhtml' media-type='application/xhtml+xml'/></manifest><spine><itemref idref='main'/><itemref idref='notes'/></spine></package>",
        "OPS/text/chapter.xhtml" to "<html><body><span data-wr-footernote='file:../images/$href'>[图]</span><a epub:type='noteref' href='notes.xhtml#n'>[1]</a></body></html>",
        "OPS/text/notes.xhtml" to "<html><body><aside epub:type='footnote' id='n'><img src='../images/$href'/></aside></body></html>",
    )
    withEpubBook(entries.mapValues { it.value.encodeToByteArray() }) { book -> test(book, book.loadChapter(0)) }
}

private fun withAttributeImageBook(test: (EpubBook) -> Unit) {
    val entries = mapOf(
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
        "OPS/book.opf" to """
            <package><manifest>
              <item id="main" href="text/chapter.xhtml" media-type="application/xhtml+xml"/>
              <item id="notes" href="appendix/notes.xhtml" media-type="application/xhtml+xml"/>
              <item id="image" href="images/note%20card.svg" media-type="image/svg+xml"/>
              <item id="encoded" href="images/%E6%B3%A8%20card.SVG" media-type="image/svg+xml"/>
              <item id="local" href="appendix/cards/local.svg" media-type="image/svg+xml"/>
            </manifest><spine><itemref idref="main"/><itemref idref="notes"/></spine></package>
        """.trimIndent(),
        "OPS/text/chapter.xhtml" to """
            <html><body>
              <span data-wr-footernote="file:../images/note card.svg">[file]</span>
              <span reader_footer_note="../images/%E6%B3%A8%20card.SVG?version=1#crop">[encoded]</span>
              <a data-wr-footernote="file:../images/note card.svg" href="../appendix/notes.xhtml#target">[cross]</a>
              <span reader_footer_note="file:../images/missing.png">[missing]</span>
              <span data-wr-footernote="这里提到 note.svg">[text]</span>
              <span reader_footer_note="&lt;p&gt;HTML 正文&lt;img src='../images/note%20card.svg'/&gt;&lt;/p&gt;">[html]</span>
              <span data-wr-footernote="../images/note%20card.svg" reader_footer_note="&lt;p&gt;组合正文&lt;/p&gt;">[mixed]</span>
              <img class="duokan-footnote" alt="literal.svg" src="../images/icon.svg"/>
              <span data-reeden-footnote-body="literal.svg">[reeden-extension]</span>
              <span data-reeden-footnote-body="file:../images/note.svg">[reeden-file]</span>
            </body></html>
        """.trimIndent(),
        "OPS/appendix/notes.xhtml" to """
            <html><body><p id="target">目标原文</p>
              <span reader_footer_note="FILE:cards/local.svg">[local]</span>
            </body></html>
        """.trimIndent(),
        "OPS/images/note card.svg" to ATTRIBUTE_NOTE_SVG,
        "OPS/images/注 card.SVG" to ATTRIBUTE_NOTE_SVG,
        "OPS/appendix/cards/local.svg" to ATTRIBUTE_NOTE_SVG,
    )
    withEpubBook(entries.mapValues { it.value.encodeToByteArray() }, test = test)
}
