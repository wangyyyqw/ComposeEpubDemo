package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CssAspectRatioTest {
    @Test
    fun `真实作者声明经正式读取输出单数斜线及前置auto宽高比`() {
        for ((raw, expected) in listOf("2" to 2f, "16 / 9" to 16f / 9f, "auto 4 / 3" to 4f / 3f,
            "AUTO 1.5" to 1.5f, "+.5 / 2." to .25f, "1e100 / 2e100" to .5f, "auto2" to 2f)) {
            withRatioBook("img{aspect-ratio:$raw}") { book ->
                val style = image(book).style
                assertEquals(expected, assertNotNull(style.aspectRatio), .000001f, raw)
            }
        }
    }

    @Test
    fun `非法非有限负零及单独auto不覆盖较早有效声明`() {
        for (raw in listOf("auto", "normal", "0", "-2", "2/0", "0/2", "-2/-1", "2/-1", "1/2/3",
            "2px", "50%", "2 auto", "calc(4 / 2)", "NaN", "Infinity", "1e999", "1/1e999",
            "0x1.0p2", "2f", "revert")) {
            withRatioBook("img{aspect-ratio:3/2;aspect-ratio:$raw!important}") { book ->
                assertEquals(1.5f, image(book).style.aspectRatio, raw)
            }
        }
        withRatioBook("img{aspect-ratio:auto}") { book -> assertNull(image(book).style.aspectRatio) }
    }

    @Test
    fun `非继承属性仅显式inherit取父值initial与unset清空`() {
        for ((raw, expected) in listOf("" to null, "inherit" to 1.5f, "initial" to null, "unset" to null)) {
            val local = if (raw.isEmpty()) "" else "aspect-ratio:2;aspect-ratio:$raw"
            withRatioBook(".parent{aspect-ratio:3/2} img{$local}") { book ->
                assertEquals(expected, image(book).style.aspectRatio, raw)
            }
        }
        withRatioBook("img{aspect-ratio:inherit}") { book -> assertNull(image(book).style.aspectRatio) }
    }

    @Test
    fun `CSS比率独立于图片表现宽高且级联遵守特异性重要性和声明顺序`() {
        withRatioBook("img{aspect-ratio:2} .picture{aspect-ratio:3} #picture{aspect-ratio:4!important}",
            inline = "aspect-ratio:5") { book ->
            val style = image(book).style
            assertEquals(4f, style.aspectRatio)
            assertEquals(CssLength(40f), style.width)
            assertEquals(CssLength(20f), style.height)
        }
        withRatioBook("img{aspect-ratio:2!important}", inline = "aspect-ratio:5!important") { book ->
            assertEquals(5f, image(book).style.aspectRatio)
        }
        withRatioBook("img{aspect-ratio:2;aspect-ratio:3}") { book -> assertEquals(3f, image(book).style.aspectRatio) }
        withRatioBook("") { book -> assertNull(image(book).style.aspectRatio, "表现宽高不能补造 CSS 比率") }
    }

    @Test
    fun `变量解析和无效计算期赢家复用正式重置路径`() {
        withRatioBook(".parent{--ratio:3/2} img{aspect-ratio:var(--ratio)}") { book ->
            assertEquals(1.5f, image(book).style.aspectRatio)
        }
        withRatioBook("img{aspect-ratio:2;aspect-ratio:var(--missing)}") { book ->
            assertNull(image(book).style.aspectRatio)
        }
        withRatioBook("img{aspect-ratio:2;aspect-ratio:var(--missing, 0)}") { book ->
            assertNull(image(book).style.aspectRatio)
        }
    }

    @Test
    fun `阅读覆盖与样式复制保留作者比率且反复字号不改变比率`() = withRatioBook("img{aspect-ratio:16/9}") { book ->
        val chapter = book.loadChapter(0)
        for (size in listOf(null, 18f, 24f, 12f, 18f)) {
            val root = prepareChapterStyles(chapter, 16f, null,
                CssReaderStyle(fontSize = size, lineHeightMultiplier = 1.6f)).root
            val image = nodes(root).single { it.tag == "img" }
            assertEquals(16f / 9f, assertNotNull(image.style.aspectRatio), .000001f)
            assertEquals(image.style.aspectRatio, image.style.copy(fontSize = 30f).aspectRatio)
            assertEquals(CssLength(40f), image.style.width)
            assertEquals(CssLength(20f), image.style.height)
        }
    }

    private fun image(book: EpubBook): StyledElement = nodes(prepareChapterStyles(book.loadChapter(0),
        baseFontSize = 16f).root).single { it.tag == "img" }

    private fun nodes(root: StyledElement): List<StyledElement> = listOf(root) + root.children.filterIsInstance<StyledElement>().flatMap(::nodes)
}

private fun withRatioBook(css: String, inline: String = "", test: (EpubBook) -> Unit) = withEpubBook(mapOf(
    "book.opf" to "<package><manifest><item id='c' href='c.xhtml' media-type='application/xhtml+xml'/>" +
        "</manifest><spine><itemref idref='c'/></spine></package>",
    "c.xhtml" to "<html><head><style>$css</style></head><body><p class='parent'>图片" +
        "<img id='picture' class='picture' width='40' height='20' style='$inline'/></p></body></html>",
).mapValues { it.value.encodeToByteArray() }, test = test)
