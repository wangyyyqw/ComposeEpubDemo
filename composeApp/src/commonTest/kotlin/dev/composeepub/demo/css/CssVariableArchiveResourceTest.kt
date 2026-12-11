package dev.composeepub.demo.css

import dev.composeepub.demo.epub.withEpubBook
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class CssVariableArchiveResourceTest {
    @Test
    fun `真实CSS变量展开保留已恢复的特殊实际键而不选诱饵`() {
        val names = listOf(
            "card#part.png" to "card%23part.png",
            "card?part.png" to "card%3Fpart.png",
            "card%23part.png" to "card%2523part.png",
            "card%part.png" to "card%25part.png",
        )
        for ((name, encoded) in names) {
            val actual = "OPS/images/$name"
            val css = ".frame{--tone:#123456;--slice:1;--position:inside;" +
                "background:url('../images/$encoded') var(--tone);" +
                "border-image:url('../images/$encoded') var(--slice) fill;" +
                "list-style:url('../images/$encoded') var(--position)}"
            val entries = variableResourceEntries(css).toMutableMap().apply {
                put(actual, "actual:$name".encodeToByteArray())
                put("OPS/images/card", "truncated-decoy".encodeToByteArray())
                if (name != "card#part.png") put("OPS/images/card#part.png", "decoded-decoy".encodeToByteArray())
            }
            withEpubBook(entries) { book ->
                val chapter = book.loadChapter(0)
                val original = chapter.root
                val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
                val frame = variableResourceFrame(styled)
                assertEquals(actual, frame.style.backgroundImageUrl)
                assertEquals(actual, frame.style.borderImage?.url)
                assertEquals(actual, frame.style.listStyleImage)
                assertEquals("actual:$name", frame.style.backgroundImageUrl?.let(book::readResource)?.decodeToString())
                assertEquals(listOf(1, 0), frame.sourcePath)
                assertEquals(listOf(StyledText("原😀文", listOf(1, 0, 0))), frame.children)
                assertSame(original, chapter.root)
            }
        }
    }

    @Test
    fun `真实CSS纯变量引入的URL保持原值而不新增样式表基准`() {
        val raw = "../images/card%23part.png"
        val css = ".frame{--image:url('$raw');background-image:var(--image);" +
            "border-image:var(--image) 1 fill;list-style-image:var(--image)}"
        val entries = variableResourceEntries(css).toMutableMap().apply {
            put("OPS/images/card#part.png", "actual".encodeToByteArray())
            put("OPS/images/card", "truncated-decoy".encodeToByteArray())
        }
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val frame = variableResourceFrame(prepareChapterStyles(chapter, loadResource = book::readResource))
            assertEquals(raw, frame.style.backgroundImageUrl)
            assertEquals(raw, frame.style.borderImage?.url)
            assertEquals(raw, frame.style.listStyleImage)
            assertEquals(listOf(1, 0), frame.sourcePath)
            assertEquals(listOf(StyledText("原😀文", listOf(1, 0, 0))), frame.children)
        }
    }
}

private fun variableResourceEntries(css: String): Map<String, ByteArray> = mapOf(
    "mimetype" to "application/epub+zip",
    "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
    "OPS/book.opf" to "<package><manifest><item id='chapter' href='text/chapter.xhtml' media-type='application/xhtml+xml'/></manifest><spine><itemref idref='chapter'/></spine></package>",
    "OPS/text/chapter.xhtml" to "<html><head><link rel='stylesheet' href='../css/author.css'/></head><body><p class='frame'>原😀文</p></body></html>",
    "OPS/css/author.css" to css,
).mapValues { it.value.encodeToByteArray() }

private fun variableResourceFrame(styled: StyledChapter): StyledElement = styled.root.children
    .filterIsInstance<StyledElement>().single { it.tag == "body" }.children.filterIsInstance<StyledElement>().single()
