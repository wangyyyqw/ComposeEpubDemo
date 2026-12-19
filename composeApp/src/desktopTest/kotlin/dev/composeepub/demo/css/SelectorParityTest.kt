package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SelectorParityTest {
    @Test
    fun 语言继承保留空声明且匹配扩展语言范围() {
        val nodes = listOf(
            element("p", "inherited"),
            element("p", "local", "lang" to "en-US"),
            element("p", "empty", "lang" to ""),
            element("p", "extension", "lang" to "zh-x-cn"),
        )
        assertEquals(listOf("inherited"), selected("p:lang(ZH-cn)", nodes))
        assertEquals(listOf("inherited", "local"), selected("""p:lang("en", "*-Hans")""", nodes))
        assertEquals(listOf("inherited"), selected("""p:lang(\*-Hans)""", nodes))
        assertEquals(listOf("empty"), selected("""p:lang("")""", nodes))
        assertEquals(listOf("inherited", "local", "extension"), selected("""p:lang("*")""", nodes))
        assertEquals(emptyList(), selected("p:lang(z)", nodes))
    }

    @Test
    fun 相对选择器限定后代与后续元素兄弟并支持组合() {
        val figure = element("figure", "cover", children = listOf(element("img", "leaf", "class" to "art")))
        val nodes = listOf(element("p", "intro"), EpubText("图前"), figure, element("aside", "caption"),
            element("div", "group", children = listOf(figure, element("span", "tail"))))
        assertEquals(listOf("cover", "group"), selected(":has(.art, #missing)", nodes))
        assertEquals(listOf("cover"), selected(":has(> img.art)", nodes))
        assertEquals(listOf("intro"), selected("p:has(+ figure > .art)", nodes))
        assertEquals(listOf("intro", "cover"), selected(":has(~ aside)", nodes))
        assertEquals(listOf("group"), selected(":has(> figure + span)", nodes))
        assertEquals(emptyList(), selected(":has(body .art)", nodes))
    }

    @Test
    fun 筛选后再按正负步进和反向序号匹配() {
        val nodes = listOf(element("p", "A", "class" to "keep"), EpubText("间隔"),
            element("p", "B"), element("span", "C", "class" to "keep"),
            element("p", "D", "class" to "keep"), element("p", "E"))
        assertEquals(listOf("A", "D"), selected(":nth-child(2n + 1 of .keep)", nodes))
        assertEquals(listOf("C"), selected(":nth-child(2 OF .keep, #D)", nodes))
        assertEquals(listOf("C", "D"), selected(":nth-last-child(-n+2 of .keep)", nodes))
        assertEquals(listOf("D"), selected("p:nth-child(2 of body > p.keep)", nodes))
        assertEquals(emptyList(), selected(":nth-child(0 of .keep)", nodes))
    }

    @Test
    fun 选择器特异性和结构依赖参与级联() {
        assertEquals(CssSpecificity(classes = 1, types = 1), selector("p:lang(zh)").specificity)
        assertEquals(CssSpecificity(ids = 1, types = 1), selector("p:has(.a, #id)").specificity)
        val nth = selector("li:nth-child(2n of .a, #id)")
        assertEquals(CssSpecificity(ids = 1, classes = 1, types = 1), nth.specificity)
        assertTrue(nth.usesTreePosition)
        assertTrue(selector("div:is(:has(p), .label)").usesTreePosition)
        for (invalid in listOf("p:lang()", "p:lang(en,)", "p:lang(en de)", "p:has(> )",
            "p:has(::before)", "p:has(img,)", ":nth-of-type(1 of .x)", ":nth-child(2 of )",
            ":nth-child(1 of ::after)")) assertNull(parseCssSelectors(invalid), invalid)
    }

    @Test
    fun 长列表匹配响应本次构流的取消检查() {
        val rule = selector("body:has(> .missing)")
        val body = EpubElement("body", emptyMap(), List(500) { element("p", "p$it") })
        var checks = 0
        val context = CssElementContext(body, checkCancellation = { check(++checks < 100) })
        assertFailsWith<IllegalStateException> { rule.matches(context) }
    }

    @Test
    fun 类选择器与属性分词只识别五种CSS空白和完整类名() {
        val values = listOf("gallery", "gallery-extra", "xgallery", "gallery-extra\tgallery",
            " gallery\nend", "a\rgallery", "a\u000Cgallery", "a\u000Bgallery", "a\u00A0gallery",
            "a\u3000gallery", "\tgallery  ", "GALLERY", "")
        val nodes = values.mapIndexed { index, value -> element("p", index.toString(), "class" to value) }
        val expected = listOf("0", "3", "4", "5", "6", "10")
        assertEquals(expected, selected(".gallery", nodes))
        assertEquals(expected, selected("[class~='gallery']", nodes))
        assertEquals(expected + "11", selected("[class~='GALLERY' i]", nodes))
        assertEquals(emptyList(), selected("[class~='']", nodes))
        assertEquals(emptyList(), selected("[class~='a gallery']", nodes))
    }

    private fun selector(source: String) = assertNotNull(parseCssSelectors(source), source).single()

    private fun selected(selector: String, nodes: List<EpubNode>): List<String> {
        val html = EpubElement("html", mapOf("xml:lang" to "zh-Hans-CN", "lang" to "fr"),
            listOf(EpubElement("body", emptyMap(), nodes)))
        val sheet = EpubStyleSheet("OPS/book.css", "body > $selector { color: red }")
        val root = styleChapter(EpubChapter(0, "OPS/chapter.xhtml", html, listOf(sheet)))
        val body = root.children.single() as StyledElement
        return body.children.filterIsInstance<StyledElement>()
            .filter { it.style.color == 0xFFFF0000u }.map { it.attributes.getValue("id") }
    }

    private fun element(
        tag: String, id: String, vararg attributes: Pair<String, String>, children: List<EpubNode> = emptyList(),
    ) = EpubElement(tag, mapOf("id" to id, *attributes), children)
}
