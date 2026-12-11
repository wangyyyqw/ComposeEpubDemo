package dev.composeepub.demo.css

import dev.composeepub.demo.epub.withEpubBook
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EpubStyleInputTest {
    @Test
    fun `正式归档 CSS 背景边框及导入均使用实际 ZIP 键`() = withEpubBook(
        mapOf(
            "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
            "OPS/book.opf" to "<package><manifest><item id='chapter' href='text/book.xhtml' media-type='application/xhtml+xml'/></manifest><spine><itemref idref='chapter'/></spine></package>",
            "OPS/text/book.xhtml" to "<html><head><link rel='stylesheet' href='../css/author.css'/></head><body><p class='frame'>正文</p></body></html>",
            "OPS/css/author.css" to "@import 'nested/theme.css'; body { background-image: url('../images/teal.png') }",
            "OPS/css/nested/theme.css" to ".frame { border-image: url('../../images/teal.png') 1 fill stretch }",
            "OPS/images/teal.png" to "image",
        ).mapValues { it.value.encodeToByteArray() },
    ) { book ->
        val chapter = book.loadChapter(0)
        val requests = mutableListOf<String>()
        val root = prepareChapterStyles(chapter, loadResource = { path ->
            requests += path
            book.readResource(path)
        }).root
        val body = root.children.filterIsInstance<StyledElement>().single { it.tag == "body" }
        val frame = body.children.filterIsInstance<StyledElement>().single()
        assertEquals("OPS/images/teal.png", body.style.backgroundImageUrl)
        assertEquals("OPS/images/teal.png", frame.style.borderImage?.url)
        assertTrue("OPS/css/nested/theme.css" in requests)
    }

    @Test
    fun chapterStyleSheetMediaGatesRulesImportsAndFontsInDocumentOrder() {
        val requests = mutableListOf<String>()
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter) { path ->
                requests.add(path)
                book.readResource(path)
            }
            val body = styled.root.children.filterIsInstance<StyledElement>().single { it.tag == "body" }
            val paragraph = body.children.filterIsInstance<StyledElement>().single()
            assertEquals(CssDisplay.Block, paragraph.style.display)
            assertEquals(0xFF008000u, paragraph.style.color)
            assertEquals(700, paragraph.style.fontWeight)
            assertEquals(listOf("OPS/css/type.css"), requests)
            assertEquals(listOf("屏幕字体"), styled.fontFaces.map { it.family })
            assertEquals(CssFontSource.Resource("OPS/fonts/face.ttf", "truetype"), styled.fontFaces.single().sources.single())
        }
    }

    private val entries = mapOf(
        "mimetype" to "application/epub+zip",
        "META-INF/container.xml" to """
            <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
              <rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>
        """.trimIndent(),
        "OPS/book.opf" to """
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
              <manifest><item id="chapter" href="text/book.xhtml" media-type="application/xhtml+xml"/></manifest>
              <spine><itemref idref="chapter"/></spine>
            </package>
        """.trimIndent(),
        "OPS/text/book.xhtml" to """
            <html xmlns="http://www.w3.org/1999/xhtml">
              <head>
                <link rel="stylesheet" href="../css/print.css" media="print"/>
                <link rel="stylesheet" href="../css/screen.css" media="print, only screen"/>
                <style media="all">p { color: green; }</style>
                <style media="not screen">p { color: red !important; }</style>
              </head>
              <body><p>正文</p></body>
            </html>
        """.trimIndent(),
        "OPS/css/print.css" to "@import 'print-font.css'; p { display: none !important; }",
        "OPS/css/print-font.css" to "@font-face { font-family: 印刷字体; src: url(print.ttf); }",
        "OPS/css/screen.css" to "@import 'type.css' screen; p { color: blue; }",
        "OPS/css/type.css" to "@font-face { font-family: 屏幕字体; src: url(../fonts/face.ttf) format(truetype); } p { font-weight: bold; }",
    ).mapValues { (_, text) -> text.encodeToByteArray() }
}
