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
    fun 视口范围和比例遵循浏览器的开闭区间与单位() {
        fun expect(query: String, vertical: Boolean, horizontal: Boolean) {
            assertEquals(vertical, matchesReadingMedia(query, portrait, {}), query)
            assertEquals(horizontal, matchesReadingMedia(query, landscape, {}), query)
        }
        expect("(width)", true, true)
        expect("(width:360px)", true, false)
        expect("(min-width:300)", false, false)
        expect("(max-height:640)", false, false)
        expect("(min-width:0)", true, true)
        expect("(min-width:-5px)", true, true)
        expect("(width:22.5em)", true, false)
        expect("(width:calc(20rem + 40px))", true, false)
        expect("(width:100vw)", true, true)
        expect("(360px <= width < 640px)", true, false)
        expect("(640px >= width > 360px)", false, true)
        expect("(height >= 40em)", true, false)
        expect("(aspect-ratio:9/16)", true, false)
        expect("(max-aspect-ratio:1/1)", true, false)
        expect("(aspect-ratio >= 16/9)", false, true)
        expect("(1/2 < aspect-ratio <= 3/4)", true, false)
        expect("((width < 400px) or (height < 400px))", true, true)
        expect("((width <= 360px) and (orientation:portrait))", true, false)
        expect("(width:3.75in)", true, false)
        expect("(width:100%)", false, false)
        expect("(width > 1)", false, false)
        expect("(width <= 0px)", false, false)
        expect("(aspect-ratio:1.77777778)", false, true)
        expect("(40px < width > 20px)", false, false)
        expect("(width > 0px) or (width < 0px) and (height)", false, false)
    }

    @Test
    fun 无效特性取反仍不匹配且不占用外部样式表名额() {
        for (query in listOf(
            "not (min-width:300)", "not (foo:1)", "not (width:100%)", "not (width:foo)",
            "not screen and (width:foo)", "not screen and (foo:1)", "(width:calc(360))",
            "(width:calc(0px + 360))", "(width:calc(360px / 1px))", "(width:var(--size))",
        )) {
            assertFalse(matchesReadingMedia(query, portrait, {}), query)
            assertFalse(matchesReadingMedia(query, null, {}, retainDynamic = true), query)
        }
        for (query in listOf(
            "not print and (foo:1)", "not (width:300px)", "(aspect-ratio>0)", "(aspect-ratio < 1/0)",
            "(width:calc(180px * 2))", "(width:calc(360px / 1))", "(width:360px) or (width:640px)",
            "(width:360px) or (bad)", "(orientation)", "not screen and (width > 999px) and (unknown)",
            "not ((width>400px) or (height>700px))",
        )) assertTrue(matchesReadingMedia(query, portrait, {}), query)
    }

    @Test
    fun 横屏范围外部样式在读章时保留并随重排切换() {
        val head = """<link rel="stylesheet" href="wide.css" media="(30em &lt; width &lt;= 40em)"/>"""
        val entries = progressBookEntries(listOf("")) + mapOf(
            "OPS/chapter0.xhtml" to "<html><head>$head</head><body><p>文</p></body></html>".encodeToByteArray(),
            "OPS/wide.css" to "@media (aspect-ratio > 1) { p {color:#123456} }".encodeToByteArray(),
        )
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            assertEquals("OPS/wide.css", chapter.styleSheets.single().path)
            assertEquals(0xff123456u, paragraph(chapter, landscape).color)
            assertFalse(paragraph(chapter, portrait).color == 0xff123456u)
        }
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

    @Test
    fun 颜色方案按元素继承并在变量展开后选择分支() {
        val css = """body{--tone:light-dark(#36c,#fc0);--scheme:dark light}
            p{color:var(--tone);border:1px solid light-dark(blue,red);background:light-dark(white,black)}"""
        val cases = listOf(
            "" to false, "body{color-scheme:var(--scheme)}" to true,
            "body{color-scheme:dark}p{color-scheme:normal}" to false,
            "body{color-scheme:dark}p{color-scheme:initial}" to false,
            "body{color-scheme:dark}p{color-scheme:unset}" to true,
            "p{color-scheme:only dark}" to true, "p{color-scheme:light only}" to false,
            "p{color-scheme:sepia dark}" to true, "p{color-scheme:dark only light}" to false,
        )
        for ((extra, night) in cases) withEpubBook(progressBookEntries(listOf("<p>正文</p>"), css + extra)) { book ->
            val style = paragraph(book.loadChapter(0), dark)
            assertEquals(if (night) 0xffffcc00u else 0xff3366ccu, style.color, extra)
            assertEquals(if (night) 0xffff0000u else 0xff0000ffu, style.border.top.color, extra)
            assertEquals(if (night) 0xff000000u else 0xffffffffu, style.backgroundColor, extra)
        }
    }

    @Test
    fun 双分支校验保留旧声明并在渐变中解析当前色和相对长度() {
        val css = """body{color-scheme:dark}
            p{font-size:20px;color:green;color:light-dark(red,invalid)!important;
            background:linear-gradient(light-dark(red,currentColor) 1em,light-dark(white,LIGHT-DARK(red,rgb(1,2,3))) 2em)}"""
        withEpubBook(progressBookEntries(listOf("<p>正文</p>"), css)) { book ->
            val style = paragraph(book.loadChapter(0), portrait)
            assertEquals(0xff008000u, style.color)
            val stops = checkNotNull(style.backgroundGradient).stops
            assertEquals(listOf(0xff008000u, 0xff010203u), stops.map { it.color })
            assertEquals(listOf(20f, 40f), stops.map { it.positionPx })
        }
    }

    @Test
    fun 图片分支保留地址和渐变且无效混合类型不覆盖背景() {
        val css = """p{color-scheme:light dark;
            background-image:light-dark(url("light-dark(red,blue).png"),linear-gradient(red,blue));
            background:light-dark(white,url(no.png))}"""
        withEpubBook(progressBookEntries(listOf("<p>正文</p>"), css)) { book ->
            val chapter = book.loadChapter(0)
            assertTrue(paragraph(chapter, portrait).backgroundImageUrl.orEmpty().endsWith("light-dark(red,blue).png"))
            val stops = checkNotNull(paragraph(chapter, dark).backgroundGradient).stops
            assertEquals(listOf(0xffff0000u, 0xff0000ffu), stops.map { it.color })
        }
    }

    @Test
    fun 章内首条有效配色元数据决定普通方案且不影响媒体偏好() {
        val head = """<meta name="color-scheme" content="dark;display:none"/>
            <meta name="COLOR-SCHEME" content=" DARK " media="print"/>
            <meta name="color-scheme" content="light"/>
            <style>html{color-scheme:light}p{color:light-dark(red,blue);background:white}
                @media(prefers-color-scheme:dark){p{background:black}}</style>"""
        for (scheme in listOf("normal", "initial", "inherit", "unset", "light", "light dark")) {
            val markup = """<html><head>$head</head><body><p style="color-scheme:$scheme">正文</p></body></html>"""
            val entries = progressBookEntries(listOf("")) + ("OPS/chapter0.xhtml" to markup.encodeToByteArray())
            withEpubBook(entries) { book ->
                val chapter = book.loadChapter(0)
                assertEquals(1, chapter.styleSheets.size)
                for (viewport in listOf(portrait, dark)) {
                    val style = paragraph(chapter, viewport)
                    val blue = scheme == "normal" || scheme == "initial" || scheme == "light dark" && viewport.dark
                    assertEquals(if (blue) 0xff0000ffu else 0xffff0000u, style.color, scheme)
                    assertEquals(if (viewport.dark) 0xff000000u else 0xffffffffu, style.backgroundColor)
                }
            }
        }
    }

    private fun paragraph(
        chapter: EpubChapter, viewport: CssViewport, load: (String) -> ByteArray? = { null },
    ): CssStyle {
        val root = prepareStyledChapter(chapter, 16f, null, null, load, null, {}, viewport).root
        val body = root.children.filterIsInstance<StyledElement>().single { it.tag == "body" }
        return body.children.filterIsInstance<StyledElement>().single { it.tag == "p" }.style
    }
}
