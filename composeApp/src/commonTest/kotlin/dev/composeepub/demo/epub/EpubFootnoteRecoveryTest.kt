package dev.composeepub.demo.epub

import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 缩小真实 footnote-formats 的无目标 ID 结构，不为定义或引用补造 ID。 */
class EpubFootnoteRecoveryTest {
    @Test
    fun `真实序号与回链兜底经正式读取恢复尾注和脚注`() = withRecoveryBook { book ->
        val chapter = book.loadChapter(0)
        val target = book.loadChapter(1)
        val original = chapter.root
        val links = chapter.links
        val cfi = ChapterCfiIndex(chapter)
        val points = links.map { cfi.pointAt(it.sourcePath) }
        for ((label, kind, text) in listOf(
            Triple("[20]", EpubLinkKind.Endnote, textNote),
            Triple("[21]", EpubLinkKind.Footnote, backlinkNote),
        )) {
            val link = links.single { it.label == label }
            assertEquals(EpubLinkKind.Footnote, link.kind)
            val resolved = assertNotNull(book.resolveLink(chapter, link.sourcePath))
            val note = assertNotNull(resolved.footnote)
            assertEquals(kind, note.kind)
            assertEquals(text, note.text)
            assertTrue(note.imagePaths.isEmpty())
            val path = assertNotNull(note.definitionPath)
            assertEquals(path, ChapterCfiIndex(target).resolve(assertNotNull(resolved.destination?.cfi))?.sourcePath)
            if (label == "[20]") {
                assertEquals("li", note.root.tag)
                assertNull(note.root.attributes["id"])
                assertNull(resolved.destination?.fragment)
            } else {
                assertEquals("fn-back", note.root.attributes["id"])
                assertEquals("fn-back", resolved.destination?.fragment)
            }
        }
        assertEquals(original, chapter.root)
        assertEquals(points, links.map { cfi.pointAt(it.sourcePath) })
        assertEquals(links, chapter.links)
        val coordinates = ChapterTextCoordinates(chapter, prepareChapterStyles(chapter).root)
        val backlink = links.single { it.label == "[21]" }
        assertEquals(EpubLinkKind.Footnote, coordinates.nearestLink(backlink.sourcePath)?.kind)
    }

    @Test
    fun `同章无ID定义仍使用原始DOM路径并保留回链`() = withRecoveryBook(sameChapter = true) { book ->
        val chapter = book.loadChapter(0)
        val original = chapter.root
        for ((label, text) in listOf("[20]" to textNote, "[21]" to backlinkNote)) {
            val reference = chapter.links.single { it.label == label }
            assertEquals(text, book.resolveLink(chapter, reference.sourcePath)?.footnote?.text)
        }
        val back = chapter.links.single { it.kind == EpubLinkKind.Backlink }
        assertNull(book.resolveLink(chapter, back.sourcePath)?.footnote)
        assertEquals(original, chapter.root)
    }

    @Test
    fun `普通同章跨章和断链数字链接保留导航而不误识别`() = withRecoveryBook(
        extraSource = "<a href='#ordinary'>[23]</a><p id='ordinary'>普通内链目标</p>" +
            "<a href='notes.xhtml#ordinary'>[24]</a><a href='notes.xhtml#absent'>[25]</a>",
        extraNotes = "<p id='ordinary'>普通跨章目标</p><ol><li>25 普通编号列表</li></ol>",
    ) { book ->
        val chapter = book.loadChapter(0)
        for (label in listOf("[23]", "[24]", "[25]")) {
            val reference = chapter.links.single { it.label == label }
            assertEquals(EpubLinkKind.Link, reference.kind)
            val resolved = assertNotNull(book.resolveLink(chapter, reference.sourcePath))
            assertNull(resolved.footnote)
            val target = if (label == "[23]") chapter else book.loadChapter(1)
            val fragment = if (label == "[25]") "absent" else "ordinary"
            assertEquals(fragment, resolved.destination?.fragment)
            assertEquals(ChapterCfiIndex(target).cfiForFragment(fragment), resolved.destination?.cfi)
        }
    }

    @Test
    fun `大小写ID优先于回链和文本且恢复不得扫描错误文档`() = withRecoveryBook(
        extraSource = "<a epub:type='noteref' href='notes.xhtml#CASE'>[30]</a>" +
            "<a epub:type='noteref' href='missing.xhtml#absent'>[20]</a>",
        extraNotes = "<aside id='case' epub:type='footnote'>30 大小写目标</aside>",
    ) { book ->
        val chapter = book.loadChapter(0)
        val reference = chapter.links.single { it.label == "[30]" }
        val resolved = assertNotNull(book.resolveLink(chapter, reference.sourcePath))
        assertEquals("大小写目标", resolved.footnote?.text)
        assertEquals("case", resolved.destination?.fragment)
        val missing = chapter.links.single { it.href?.startsWith("missing.xhtml") == true }
        val unresolved = assertNotNull(book.resolveLink(chapter, missing.sourcePath))
        assertNull(unresolved.footnote)
        assertNull(unresolved.destination)
    }

    @Test
    fun `恢复定义中的图片保留相对路径与缺资源回退`() = withRecoveryBook(
        extraSource = "<a epub:type='noteref' href='notes.xhtml#missing-image'>[31]</a>",
        extraNotes = "<ol class='footnotes'><li epub:type='endnote'>31 图片注文<img src='../images/missing.png'/></li></ol>",
    ) { book ->
        val chapter = book.loadChapter(0)
        val reference = chapter.links.single { it.label == "[31]" }
        val note = assertNotNull(book.resolveLink(chapter, reference.sourcePath)?.footnote)
        assertEquals("图片注文", note.text)
        assertEquals(listOf("OEBPS/images/missing.png"), note.imagePaths)
        assertNull(book.readResource(note.imagePaths.single()))
        assertNull(note.root.attributes["id"])
    }

    @Test
    fun `恢复扫描可取消重试且不保留回调关闭后不读跨章归档`() = withRecoveryBook { book ->
        val chapter = book.loadChapter(0)
        val reference = chapter.links.single { it.label == "[21]" }
        val expected = book.resolveLink(chapter, reference.sourcePath)
        var work = 0
        assertEquals(expected, book.resolveLinkWithCancellation(chapter, reference) { work++ })
        var checks = 0
        val cancellation = CancellationException("脚注恢复停止")
        assertSame(cancellation, assertFailsWith<CancellationException> {
            book.resolveLinkWithCancellation(chapter, reference) { if (++checks == work / 2) throw cancellation }
        })
        var completed = false
        val recovered = book.resolveLinkWithCancellation(chapter, reference) { check(!completed) }
        completed = true
        assertEquals(expected, recovered)
        assertEquals(backlinkNote, recovered.footnote?.text)
        book.close()
        assertFailsWith<IllegalStateException> { book.resolveLink(chapter, reference.sourcePath) }
    }
}

private const val textNote = "序号兜底注文：目标 id 缺失时由注号文字定位。"
private const val backlinkNote = "回链兜底注文：目标 id 缺失时由返回链接定位。"

private fun withRecoveryBook(
    sameChapter: Boolean = false, extraSource: String = "", extraNotes: String = "", test: (EpubBook) -> Unit,
) {
    val prefix = if (sameChapter) "" else "notes.xhtml"
    val source = """
        <p>20 缺少目标 id，按序号文字兜底<a id="ref-text-fallback" epub:type="noteref" href="$prefix#missing-target">[20]</a></p>
        <p>21 缺少目标 id，按返回链接兜底<a id="ref-backlink" href="$prefix#gone">[21]</a></p>
    """.trimIndent() + extraSource
    val definitions = """
        <ol class="footnotes"><li epub:type="endnote">20 $textNote</li></ol>
        <aside id="fn-back"><p>21 $backlinkNote</p>
          <a href="../text/footnote-demo.xhtml#ref-backlink" epub:type="backlink">返回</a></aside>
    """.trimIndent() + extraNotes
    fun html(body: String) = "<html xmlns:epub='http://www.idpf.org/2007/ops'><body>$body</body></html>"
    withEpubBook(mapOf(
        "OEBPS/content.opf" to "<package><manifest>" +
            "<item id='main' href='text/footnote-demo.xhtml' media-type='application/xhtml+xml'/>" +
            "<item id='notes' href='text/notes.xhtml' media-type='application/xhtml+xml'/>" +
            "</manifest><spine><itemref idref='main'/><itemref idref='notes'/></spine></package>",
        "OEBPS/text/footnote-demo.xhtml" to html(source + if (sameChapter) definitions else ""),
        "OEBPS/text/notes.xhtml" to html(definitions),
    ).mapValues { it.value.encodeToByteArray() }, test = test)
}
