package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

class CssReaderFontSizeTest {
    @Test
    fun 相对定位的单行窄列卷名按阅读字号重算字宽且不套用正文行距() {
        val title = node("div", node("table", node("tbody", node("tr",
            node("td", EpubText("卷名")), node("td", EpubText("第一卷")),
        ))))
        val css = """
            div { position:relative; top:30%; left:60% }
            table { font-size:1.2em }
            td { width:1.2em; text-align:center; vertical-align:top }
            td:last-child { font-size:.7em }
        """
        fun row(extra: String) = reading(chapter(css + extra, title)).element(0).element(0).element(0).element(0)
        val cells = row("")
        val main = cells.element(0).style
        val number = cells.element(1).style
        assertEquals(21.6f, main.fontSize, .01f)
        assertEquals(15.12f, number.fontSize, .01f)
        assertEquals(25.92f, main.width!!.value, .01f)
        assertEquals(18.144f, number.width!!.value, .01f)
        assertEquals(main.width!!.value, main.lineHeight!!, .01f)
        assertEquals(number.width!!.value, number.lineHeight!!, .01f)
        assertEquals(27f, row("body{line-height:1.25}").element(0).style.lineHeight!!, .01f)
        assertEquals(19.2f, row("div{position:static}").element(0).style.fontSize, .01f)
    }

    @Test
    fun 单字宽浮动列未写作者行高时按列宽分格并保留作者行高() {
        val chapter = chapter(
            "p{float:right;width:1em;font-size:.8em} .fixed{line-height:1.3}",
            node("p", EpubText("滦阳消夏录")),
            node("p", EpubText("滦阳消夏录"), attributes = mapOf("class" to "fixed")),
        )
        val body = reading(chapter)
        assertEquals(14.4f, checkNotNull(body.element(0).style.lineHeight), .001f)
        assertEquals(18.72f, checkNotNull(body.element(1).style.lineHeight), .001f)
    }

    @Test
    fun 体积较小的行内装饰图不阻止竖排列按自身列宽分格() {
        val chapter = chapter(
            ".poetry-author{float:right;width:1em;margin:0;font-size:.85em} img{height:1em}",
            node("p", EpubText("观弈道人自题"), node("img", attributes = mapOf("src" to "seal.png")),
                attributes = mapOf("class" to "poetry-author")),
        )
        val body = styleChapter(
            chapter, CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f), baseFontSize = 16f, baseLineHeight = null,
        ).element(0)
        val author = body.element(0)
        assertEquals(17f, author.style.fontSize, .001f)
        assertEquals(17f, checkNotNull(author.style.lineHeight), .001f)
    }

    @Test
    fun relativeHeadingSizeRoundsOnlyAfterScaling() {
        val chapter = chapter(
            "h1 { font-size:1.35em } h2 { font:bold 1.35em serif }",
            node("h1", EpubText("注释结构总测")), node("h2", EpubText("普通链接对照页")),
        )
        val authored = styleChapter(chapter, baseFontSize = 18f).element(0)
        for (body in listOf(authored, reading(chapter))) {
            assertEquals(24.3f, body.element(0).style.fontSize)
            assertEquals(24.3f, body.element(1).style.fontSize)
        }
    }

    @Test
    fun ordinaryAbsoluteSizesYieldToReadingSizeRegardlessOfScope() {
        val chapter = chapter(
            "p { font-size:18.4px } .local { font-size:19.4px } #local { font-size:20.4px !important }",
            text(), text(mapOf("class" to "local")), text(mapOf("id" to "local")),
            text(mapOf("style" to "font-size:21.4px !important")),
            text(mapOf("style" to "font:normal 22.4px serif")),
            node("div", text(mapOf("style" to "font-size:inherit")), attributes = mapOf("style" to "font-size:22px")),
            node("div", text(mapOf("style" to "font-size:18.4px")), attributes = mapOf("style" to "font-size:.8em")),
        )
        val body = reading(chapter)
        assertEquals(List(5) { 18f }, body.children.take(5).map { (it as StyledElement).style.fontSize })
        assertEquals(18f, body.element(5).element(0).style.fontSize)
        assertEquals(18f, body.element(6).element(0).style.fontSize)
    }

    @Test
    fun 相对字号标题卡的边框留白字距及生成装饰按最终字号重算() {
        val chapter = chapter(
            """
            h2.card { margin:3.8em 0 2.5em; padding:.9em 1em .95em 1.1em;
                border-top:1px solid black; border-left:.24em solid #1598cf;
                font-size:1.35em; line-height:1.55; letter-spacing:.1em }
            h2.card::before { content:"ISAAC ASIMOV · COMPLETE STORIES"; display:block;
                margin:0 0 .9em; font-size:.46em; line-height:1.2; letter-spacing:.16em }
            h2.card::after { content:""; display:block; width:3.2em; margin:.85em 0 0;
                border-top:.18em solid #d8a21b }
            .mark { display:inline-block; width:1em; height:1em }
            """.trimIndent(),
            node("h2", EpubText("过去已死"), node("span", EpubText(" "), attributes = mapOf("class" to "mark")),
                attributes = mapOf("class" to "card")),
        )
        val heading = styleChapter(chapter, CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f),
            baseFontSize = 16f).element(0).element(0)
        val style = heading.style
        assertEquals(27f, style.fontSize, .001f)
        assertEquals(2.7f, style.letterSpacing, .001f)
        assertEquals(102.6f, style.margin.top.value, .001f)
        assertEquals(67.5f, style.margin.bottom.value, .001f)
        assertEquals(24.3f, style.padding.top.value, .001f)
        assertEquals(27f, style.padding.right.value, .001f)
        assertEquals(25.65f, style.padding.bottom.value, .001f)
        assertEquals(29.7f, style.padding.left.value, .001f)
        assertEquals(1f, style.border.top.width, .001f)
        assertEquals(6.48f, style.border.left.width, .001f)

        val (before, mark, after) = heading.children.filterIsInstance<StyledElement>()
        assertEquals(12.42f, before.style.fontSize, .001f)
        assertEquals(1.9872f, before.style.letterSpacing, .001f)
        assertEquals(11.178f, before.style.margin.bottom.value, .001f)
        assertEquals(27f, mark.style.width!!.value, .001f)
        assertEquals(27f, mark.style.height!!.value, .001f)
        assertEquals(2.7f, mark.style.letterSpacing, .001f)
        assertEquals(27f, after.style.fontSize, .001f)
        assertEquals(2.7f, after.style.letterSpacing, .001f)
        assertEquals(22.95f, after.style.margin.top.value, .001f)
        assertEquals(86.4f, after.style.width!!.value, .001f)
        assertEquals(4.86f, after.style.border.top.width, .001f)
    }

    @Test
    fun finalBlockSizePrecedesInlineAndGeneratedInheritanceWithoutChangingBoxes() {
        val chapter = chapter(
            """
            p.local { font-size:18.4px; width:10em; margin:1em; text-indent:2em }
            p::before { content:'前' } p::after { content:'后'; font-size:.5em }
            """.trimIndent(),
            node("p", node("span", EpubText("继承")),
                node("span", EpubText("相对"), attributes = mapOf("style" to "font-size:1.1em")),
                node("span", EpubText("根"), attributes = mapOf("style" to "font-size:.5rem")),
                node("span", EpubText("大"), attributes = mapOf("style" to "font-size:25.2px")),
                node("span", EpubText("小"), attributes = mapOf("style" to "font-size:12.75px")),
                attributes = mapOf("class" to "local")),
        )
        val paragraph = reading(chapter).element(0)
        assertEquals(18f, paragraph.style.fontSize)
        val expected = listOf(18f, 18f, 19.8f, 9f, 25.2f, 12.75f, 9f)
        expected.forEachIndexed { index, size -> assertEquals(size, paragraph.element(index).style.fontSize, .00001f) }
        assertEquals(36f, paragraph.style.textIndent)
        assertEquals(CssLength(184f), paragraph.style.width)
        assertEquals(18.4f, paragraph.style.margin.top.value)
        assertEquals(listOf(0, 0, 0), paragraph.element(1).sourcePath)
        assertEquals(StyledElementSource.Before, paragraph.element(0).source)
        assertEquals(StyledElementSource.After, paragraph.element(6).source)
    }

    @Test
    fun absoluteKeywordSizesUseTheRootBasisInsteadOfTheParentOrReaderSize() {
        val expected = linkedMapOf(
            "xx-small" to 9f,
            "x-small" to 10f,
            "small" to 13f,
            "medium" to 16f,
            "large" to 18f,
            "x-large" to 24f,
            "xx-large" to 32f,
            "xxx-large" to 48f,
        )
        val children = expected.keys.map { keyword ->
            node("span", EpubText(keyword), attributes = mapOf("class" to keyword))
        }.toTypedArray()
        val chapter = chapter(
            expected.keys.joinToString(" ") { ".${it} { font-size:$it }" } + " .parent { font-size:30px }",
            node("div", *children, attributes = mapOf("class" to "parent")),
        )

        val authored = styleChapter(chapter, baseFontSize = 16f).element(0).element(0)
        assertEquals(30f, authored.style.fontSize)
        expected.values.forEachIndexed { index, size ->
            assertEquals(size, authored.element(index).style.fontSize, .00001f)
        }

        val reading = styleChapter(chapter, CssReaderStyle(fontSize = 18f), baseFontSize = 16f)
            .element(0).element(0)
        expected.values.forEachIndexed { index, size ->
            assertEquals(size * 18f / 16f, reading.element(index).style.fontSize, .00001f)
        }
    }

    @Test
    fun structuredHeadingAndComponentAbsoluteSizesRemainAuthored() {
        val chapter = chapter(
            """
            .absolute { font-size:18.4px } .center { text-align:center } .padded { padding:1px }
            .tight { line-height:1 } .compact { font-size:12.75px }
            """.trimIndent(),
            text(mapOf("class" to "absolute center")), text(mapOf("class" to "absolute padded")),
            node("h1", EpubText("标题"), attributes = mapOf("class" to "absolute")),
            node("pre", EpubText("代码"), attributes = mapOf("class" to "absolute")),
            node("section", text(mapOf("class" to "absolute")), attributes = mapOf("class" to "poem")),
            node("div", text(mapOf("class" to "compact")), attributes = mapOf("class" to "tight")),
        )
        val body = reading(chapter)
        for (index in 0..3) assertEquals(18.4f, body.element(index).style.fontSize)
        assertEquals(18.4f, body.element(4).element(0).style.fontSize)
        assertEquals(12.75f, body.element(5).element(0).style.fontSize)
        val unscoped = reading(chapter("p { font-size:18.4px } .center { text-align:center } .padded { padding:1px }",
            text(mapOf("class" to "center")), text(mapOf("class" to "padded"))))
        assertEquals(18.4f, unscoped.element(0).style.fontSize)
        assertEquals(18.4f, unscoped.element(1).style.fontSize)
    }

    @Test
    fun scopedRelativeSizesAndTheirInlineSuffixKeepReadingRatios() {
        val chapter = chapter(
            ".em { font-size:.8em } .rem { font-size:.7rem } .percent { font-size:75% } .panel { font-size:.9em }",
            text(mapOf("class" to "em")), text(mapOf("class" to "rem")), text(mapOf("class" to "percent")),
            node("div", node("p", node("span", EpubText("继承"))), attributes = mapOf("class" to "panel")),
        )
        val body = reading(chapter)
        listOf(14.4f, 12.6f, 13.5f).forEachIndexed { index, size ->
            assertEquals(size, body.element(index).style.fontSize, .00001f)
        }
        assertEquals(16.2f, body.element(3).element(0).style.fontSize, .00001f)
        assertEquals(16.2f, body.element(3).element(0).element(0).style.fontSize, .00001f)
    }

    @Test
    fun `表格标题格内与生成内容保留作者字体排版而普通正文继续阅读覆盖`() {
        val chapter = chapter(
            """
            body { line-height:1.7 } td { padding:.4em .6em }
            caption { margin-bottom:8px } td::before { content:'前'; font-size:.5rem }
            td p { font-size:20px } td p span { font-size:.5em } .large { font-size:1.25em }
            """.trimIndent(),
            node("p", node("span", EpubText("正文"), attributes = mapOf("class" to "large"))),
            node("table", node("caption", EpubText("表题")), node("tbody", node("tr",
                node("th", EpubText("表头")),
                node("td", EpubText("格内"), node("p", node("span", EpubText("局部")))),
            ))),
        )
        val authored = styleChapter(chapter, CssReaderStyle(fontSize = null, lineHeightMultiplier = null), baseFontSize = 16f).element(0)
        val body = reading(chapter)
        assertEquals(18f, body.element(0).style.fontSize)
        assertEquals(28.8f, checkNotNull(body.element(0).style.lineHeight), .00001f)
        assertEquals(22.5f, body.element(0).element(0).style.fontSize)
        assertEquals(36f, body.element(0).element(0).style.lineHeight)
        fun sameStyles(expected: StyledElement, actual: StyledElement) {
            assertEquals(expected.style, actual.style, actual.tag)
            expected.children.filterIsInstance<StyledElement>().zip(actual.children.filterIsInstance<StyledElement>())
                .forEach { (before, after) -> sameStyles(before, after) }
        }
        sameStyles(authored.element(1), body.element(1))
        assertEquals(16f, body.element(1).element(0).style.fontSize)
        assertEquals(27.2f, body.element(1).element(0).style.lineHeight)
        for ((css, expected) in listOf("" to 25.6f, "body { line-height:normal }" to null)) {
            val defaults = styleChapter(chapter(css, node("table", node("caption", EpubText("表题")))),
                CssReaderStyle(fontSize = 18f), baseFontSize = 16f, baseLineHeight = null).element(0)
            assertEquals(expected, defaults.element(0).element(0).style.lineHeight)
            assertEquals(16f, defaults.element(0).element(0).style.fontSize)
        }
    }

    @Test
    fun absentReadingSizePreservesAbsoluteBlockAndSuffixSizes() {
        val chapter = chapter(
            "p { font-size:18.4px } p::before { content:'前' }",
            node("p", node("span", EpubText("继承")),
                node("b", EpubText("局部"), attributes = mapOf("style" to "font-size:25.2px"))),
        )
        val authored = styleChapter(chapter, baseFontSize = 16f).element(0).element(0)
        val reading = styleChapter(chapter, CssReaderStyle(fontSize = null), baseFontSize = 16f).element(0).element(0)
        assertEquals(authored.style.fontSize, reading.style.fontSize)
        assertEquals(authored.style.margin, reading.style.margin)
        assertEquals(listOf(18.4f, 18.4f, 25.2f), reading.children.map { (it as StyledElement).style.fontSize })
        assertEquals(authored.children.map { (it as StyledElement).style.fontSize },
            reading.children.map { (it as StyledElement).style.fontSize })
    }

    private fun reading(chapter: EpubChapter) =
        styleChapter(chapter, CssReaderStyle(fontSize = 18f), baseFontSize = 16f).element(0)

    private fun text(attributes: Map<String, String> = emptyMap()) = node("p", EpubText("正文"), attributes = attributes)

    private fun node(tag: String, vararg children: EpubNode, attributes: Map<String, String> = emptyMap()) =
        EpubElement(tag, attributes, children.toList())

    private fun chapter(css: String, vararg children: EpubNode) = EpubChapter(
        0, "OPS/chapter.xhtml", node("html", node("body", *children)), listOf(EpubStyleSheet("OPS/book.css", css)),
    )

    private fun StyledElement.element(index: Int) = children[index] as StyledElement
}
