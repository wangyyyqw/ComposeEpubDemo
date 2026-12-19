package dev.composeepub.demo.css

import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReadingMediaParityTest {
    private val portrait = CssViewport(IntSize(360, 640))
    private val landscape = CssViewport(IntSize(640, 360))
    private val dark = CssViewport(IntSize(360, 640), dark = true)

    @Test
    fun 禁用表不消耗名额且章节在旋转和日夜切换时可重新匹配() {
        val head = """
            <link rel="stylesheet" href="disabled.css" disabled="false"/>
            <style disabled="disabled">p { color: red !important }</style>
            <style media="print">p { color: red !important }</style>
            <link rel="alternate stylesheet" href="disabled.css"/>
            <style media="only screen and (orientation:portrait)">p { color:#123456 }</style>
            <link rel="stylesheet" href="wide.css" media="print, (min-width:40em)"/>
            <link rel="stylesheet" href="night.css" media="(prefers-color-scheme:dark)"/>
        """.trimIndent()
        val entries = progressBookEntries(listOf("")) + mapOf(
            "OPS/chapter0.xhtml" to "<html><head>$head</head><body><p>文</p></body></html>".encodeToByteArray(),
            "OPS/disabled.css" to "p { color: red !important }".encodeToByteArray(),
            "OPS/wide.css" to "p { color:#234567 }".encodeToByteArray(),
            "OPS/night.css" to "p { color:#345678 }".encodeToByteArray(),
        )
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            assertEquals(listOf("OPS/chapter0.xhtml", "OPS/wide.css", "OPS/night.css"), chapter.styleSheets.map { it.path })
            assertEquals(0xff123456u, paragraph(chapter, portrait).color)
            assertEquals(0xff234567u, paragraph(chapter, landscape).color)
            assertEquals(0xff345678u, paragraph(chapter, dark).color)
            assertEquals(0xff123456u, paragraph(chapter, portrait).color)
        }
    }

    @Test
    fun 导入与嵌套条件逐层判断并保留声明顺序() {
        val css = """
            @import url('theme.css') screen and (min-height:40em) and (max-width:360px);
            @import 'bad.css' not screen;
            @media print, (max-height: 360px) { p { color:#223344 } }
            @media (prefers-color-scheme: dark) {
               @media screen and (orientation: portrait) { p { color:#445566 } }
            }
        """.trimIndent()
        val paths = mutableListOf<String>()
        val theme = "@media (prefers-color-scheme:light) {p {color:#112233}}"
        val entries = progressBookEntries(listOf("<p>正文</p>"), css) + ("OPS/theme.css" to theme.encodeToByteArray())
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            fun color(viewport: CssViewport) = paragraph(chapter, viewport) {
                paths.add(it)
                book.readResource(it)
            }.color
            assertEquals(0xff223344u, color(landscape))
            assertTrue(paths.isEmpty())
            assertEquals(0xff112233u, color(portrait))
            assertEquals(0xff445566u, color(dark))
            assertEquals(listOf("OPS/theme.css", "OPS/theme.css"), paths)
        }
    }

    @Test
    fun 无视口保持静态媒体规则且否定作用于完整子句() {
        fun match(value: String, viewport: CssViewport? = null) = matchesReadingMedia(value, viewport, {})
        assertTrue(match("not print"))
        assertTrue(match("speech, only screen"))
        assertFalse(match("print, "))
        assertFalse(match("not (min-height:20em)"))
        assertFalse(match("(max-width: 360px)"))
        assertFalse(match("screen and", portrait))
        assertFalse(match("not screen and (orientation:portrait)", portrait))
        assertTrue(match("not screen and (orientation:portrait)", landscape))
        assertTrue(match("(orientation:portrait)", CssViewport(IntSize(400, 400))))
        assertTrue(match("(prefers-color-scheme)", dark))
        assertTrue(match("(MIN-WIDTH: 360PX) AND (max-height: 640px)", dark))
    }

    @Test
    fun 长媒体条件解析响应取消检查() {
        val input = EpubStyleSheet("a.css", "p{color:red}", "screen" + " and (min-width:1px)".repeat(500))
        var count = 0
        assertFailsWith<IllegalStateException> {
            CssStyleSheets(viewport = portrait) { null }.readAuthor(listOf(input)) { check(++count < 200) }
        }
    }

    @Test
    fun 阅读视口单位随旋转更新并保留字符串与资源路径() {
        val css = "p{width:50dvw;height:25svh;left:10lvmin;top:10DVMAX;content:'1svw';background:url(2lvh.png)}"
        assertEquals("p{width:180.0px;height:160.0px;left:36.0px;top:64.0px;content:'1svw';background:url(2lvh.png)}",
            portrait.resolve(css))
        assertEquals("320.0px 90.0px", landscape.resolve("50dvw 25svh"))
    }

    private fun paragraph(
        chapter: EpubChapter, viewport: CssViewport, load: (String) -> ByteArray? = { null },
    ): CssStyle {
        val root = prepareStyledChapter(chapter, 16f, null, null, load, null, {}, viewport).root
        val body = root.children.filterIsInstance<StyledElement>().single { it.tag == "body" }
        return body.children.filterIsInstance<StyledElement>().single { it.tag == "p" }.style
    }
}
