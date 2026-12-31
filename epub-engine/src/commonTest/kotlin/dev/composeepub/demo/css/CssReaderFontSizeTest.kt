package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubLayoutExtension
import dev.composeepub.demo.epub.EpubLayoutType
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

class CssReaderFontSizeTest {
    @Test
    fun 整段逐字加粗的固定标题保留字号且不影响普通段落和相对字号() {
        fun run(size: String) = node("span", node("b", EpubText("甲")), node("b", EpubText("乙")),
            attributes = mapOf("style" to "font-size:$size;font-weight:bold"))
        val source = chapter("",
            node("h2", EpubText(" "), run("19px")),
            node("p", run("15px")), node("p", run("17px")),
            node("p", node("span", EpubText("正文"), attributes = mapOf("style" to "font-size:16px"))),
            node("p", run("17px"), EpubText("普通强调")), node("p", run("1.2em")),
        )
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f)
        val body = styleChapter(source, reader, baseFontSize = 16f).element(0)
        val title = body.element(0).children.filterIsInstance<StyledElement>().single()
        assertEquals(19f, title.element(0).style.fontSize)
        assertEquals(900, title.element(0).style.fontWeight)
        assertEquals(listOf(15f, 17f, 16f, 17f, 24f), (1..5).map { body.element(it).element(0).style.fontSize })
        val fixed = source.copy(layoutExtension = EpubLayoutExtension(EpubLayoutType.FixedPage))
        assertEquals(17f, styleChapter(fixed, reader).element(0).element(2).element(0).style.fontSize)
    }

    @Test
    fun 上标链接默认蓝色下划线且作者可覆盖颜色和装饰() {
        fun link(style: String = "") = node("a", EpubText("注"), attributes = mapOf("href" to "#note", "style" to style))
        val source = chapter("p {color:#123456}",
            node("p", node("sup", link(), link("color:#884422;text-decoration:none"), link("color:inherit"),
                node("a", EpubText("锚点"), attributes = mapOf("id" to "note"))), link()))
        val paragraph = reading(source).element(0)
        val sup = paragraph.element(0)
        assertEquals(CssVerticalAlign.Superscript, sup.style.verticalAlign)
        assertEquals(18f * .83f, sup.style.fontSize, .001f)
        assertEquals(0xff0000eeu, sup.element(0).style.color)
        assertEquals(setOf(CssTextDecorationLine.Underline), sup.element(0).style.textDecorationLines)
        assertEquals(0xff884422u, sup.element(1).style.color)
        assertEquals(emptySet(), sup.element(1).style.textDecorationLines)
        assertEquals(0xff123456u, sup.element(2).style.color)
        assertEquals(0xff123456u, sup.element(3).style.color)
        assertEquals(0xff123456u, paragraph.element(1).style.color)
    }

    @Test
    fun 阅读样式保留标题短题和表格字号并调整长正文() {
        val source = chapter("""
            body { font-size:20px }
            p { font-size:14px; text-align:center; padding:1em }
            h1 { font-size:24px; width:200px }
            span { font-size:50% } b { font-size:12pt }
            p::before { content:'前';font-size:10px } p::after { content:'后';font-size:1em }
            h1::first-letter { font-size:32px } h1::first-line { font-size:22px }
            td { font-size:12px } td::before { content:'表';font-size:8px }
        """, node("h1", EpubText("标题")),
            node("p", EpubText("文".repeat(40))), node("p", EpubText("文".repeat(41))),
            node("div", node("span", EpubText("说明"), node("b", EpubText("标记")))),
            node("table", node("tr", node("td", EpubText("格")))))
        for (layout in listOf(EpubLayoutType.Reflow, EpubLayoutType.FixedPage)) {
            val chapter = source.copy(layoutExtension = EpubLayoutExtension(layout))
            for (size in listOf(24f, 12f, 16f, null)) {
                val body = styleChapter(chapter, CssReaderStyle(fontSize = size), baseFontSize = 16f).element(0)
                val heading = body.element(0)
                assertEquals(24f, heading.style.fontSize)
                assertEquals(CssLength(200f), heading.style.width)
                assertEquals(32f, heading.firstLetterStyle?.fontSize)
                assertEquals(22f, heading.style.firstLine?.style?.fontSize)
                for (index in 1..2) {
                    val paragraph = body.element(index)
                    val used = if (index == 1) 14f else size ?: 14f
                    assertEquals(used, paragraph.style.fontSize)
                    assertEquals(14f, paragraph.style.padding.left.value)
                    assertEquals(10f, paragraph.element(0).style.fontSize)
                    assertEquals(used, paragraph.element(2).style.fontSize)
                }
                assertEquals((size ?: 20f) * .5f, body.element(3).element(0).style.fontSize)
                assertEquals(16f, body.element(3).element(0).element(1).style.fontSize)
                val cell = body.element(4).element(0).element(0)
                assertEquals(12f, cell.style.fontSize)
                assertEquals(8f, cell.element(0).style.fontSize)
            }
        }
    }

    @Test
    fun 块级固定宽高和负外边距保留像素值() {
        val chapter = chapter(
            ".frame{width:80px;height:280px;border:1px solid black}" +
                ".title{margin:-225px auto 0;padding-bottom:1em}" +
                ".small{margin:3px auto -2px 10%}",
            node("div", attributes = mapOf("class" to "frame")),
            node("div", EpubText("书名"), attributes = mapOf("class" to "title")),
            node("div", attributes = mapOf("class" to "small")),
        )
        val body = styleChapter(chapter, CssReaderStyle(fontSize = 20f), baseFontSize = 16f).element(0)
        val frame = body.element(0).style
        val title = body.element(1).style
        val small = body.element(2).style
        assertEquals(CssLength(80f), frame.width)
        assertEquals(CssLength(280f), frame.height)
        assertEquals(1f, frame.border.top.width, .001f)
        assertEquals(-225f, title.margin.top.value)
        assertEquals(20f, title.padding.bottom.value)
        assertEquals(3f, small.margin.top.value)
        assertEquals(-2f, small.margin.bottom.value)
    }

    @Test
    fun `阅读字号保留固定圆形尺寸并以实际取胜的圆角和宽度判断`() {
        val variants = listOf(
            "" to 100f,
            "--round:50%;border-radius:var(--round)" to 100f,
            "border-radius:75%;border-top-left-radius:75% 75%" to 100f,
            "border-radius:50%;border-top-left-radius:25%" to 100f,
            "border-top-left-radius:25%;border-radius:50%" to 100f,
            "border-top-left-radius:25%!important;border-radius:50%" to 100f,
            "border-radius:70% / 50%" to 100f,
            "border-radius:70% 50%" to 100f,
            "border-radius:50%;inline-size:120px" to 100f,
        )
        val source = chapter("div{width:100px;height:100px}", *variants.map { (css, _) ->
            node("div", EpubText("说明"), attributes = mapOf("style" to css))
        }.toTypedArray())
        val body = styleChapter(source, CssReaderStyle(fontSize = 18f), baseFontSize = 16f).element(0)
        variants.forEachIndexed { index, (css, height) ->
            assertEquals(CssLength(height), body.element(index).style.height, css)
        }
        assertEquals(CssLength(120f), body.element(variants.lastIndex).style.width)
    }

    @Test
    fun 固定弹性列间距长属性简写和继承均保留像素值() {
        val source = chapter("""
            div { gap:0 8px } span { column-gap:8px } b { column-gap:inherit }
        """, node("div", node("span", node("b", EpubText("栏")))))
        val row = styleChapter(source, CssReaderStyle(fontSize = 24f)).element(0).element(0)
        assertEquals(8f, row.style.columnGap)
        assertEquals(8f, row.element(0).style.columnGap)
        assertEquals(8f, row.element(0).element(0).style.columnGap)
    }

    @Test
    fun 混合表达式中只有相对单位依赖字号() {
        val source = chapter("""
            body { --size: 14px; font-size:var(--size); line-height:20px; letter-spacing:2px; word-spacing:4px }
            p { margin:8px 10%; margin-inline-start:-4px; padding:calc(1em + 2px); text-indent:12pt }
            span { font-size:calc(50% + 3px); vertical-align:2px; margin-left:inherit }
            span::before { content:'前'; padding-inline-end:4px; line-height:calc(1em + 2px) }
            table { border-spacing:4px 6px } td { padding:2px; line-height:1.5 }
            div { display:flex; gap:4px 8px }
        """, node("p", node("span", EpubText("文"))), node("table", node("tr", node("td", EpubText("格")))),
            node("div", EpubText("栏")))
        val reader = CssReaderStyle(fontSize = 24f, lineHeightMultiplier = null)
        val body = styleChapter(source, reader).element(0)
        val text = body.element(0)
        assertEquals(14f, text.style.fontSize)
        assertEquals(20f, text.style.lineHeight)
        assertEquals(8f, text.style.margin.top.value)
        assertEquals(CssLength(10f, CssLengthUnit.Percent), text.style.margin.right)
        assertEquals(16f, text.style.padding.left.value)
        assertEquals(16f, text.style.textIndent)
        val span = text.element(0)
        assertEquals(10f, span.style.fontSize)
        assertEquals(20f, span.style.lineHeight)
        assertEquals(2f, span.style.letterSpacing)
        assertEquals(4f, span.style.wordSpacing)
        assertEquals(-4f, span.style.margin.left.value)
        assertEquals(2f, span.style.verticalAlignOffset?.value)
        assertEquals(4f, span.element(0).style.padding.right.value)
        assertEquals(12f, span.element(0).style.lineHeight)
        val table = body.element(1)
        assertEquals(CssBorderSpacing(CssLength(4f), CssLength(6f)), table.style.borderSpacing)
        assertEquals(2f, table.element(0).element(0).style.padding.top.value)
        assertEquals(21f, table.element(0).element(0).style.lineHeight)
        assertEquals(4f, body.element(2).style.rowGap)
        assertEquals(8f, body.element(2).style.columnGap)
    }

    @Test
    fun 相对定位的单行窄列卷名按书内相对字号计算字宽并继承行高() {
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
        assertEquals(19.2f, main.fontSize, .01f)
        assertEquals(13.44f, number.fontSize, .01f)
        assertEquals(23.04f, main.width!!.value, .01f)
        assertEquals(16.128f, number.width!!.value, .01f)
        assertEquals(main.fontSize * 1.6f, main.lineHeight!!, .01f)
        assertEquals(number.fontSize * 1.6f, number.lineHeight!!, .01f)
        assertEquals(24f, row("body{line-height:1.25}").element(0).style.lineHeight!!, .01f)
        assertEquals(19.2f, row("div{position:static}").element(0).style.fontSize, .01f)
    }

    @Test
    fun 单字宽浮动列继承默认行高且局部声明优先() {
        val chapter = chapter(
            "p{float:right;width:1em;font-size:.8em} .fixed{line-height:1.3}",
            node("p", EpubText("滦阳消夏录")),
            node("p", EpubText("滦阳消夏录"), attributes = mapOf("class" to "fixed")),
        )
        val body = reading(chapter)
        assertEquals(14.4f * 1.6f, checkNotNull(body.element(0).style.lineHeight), .001f)
        assertEquals(18.72f, checkNotNull(body.element(1).style.lineHeight), .001f)
    }

    @Test
    fun 行内装饰图不影响浮动列行高继承() {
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
        assertEquals(17f * 1.6f, checkNotNull(author.style.lineHeight), .001f)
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
    fun 阅读字号覆盖各级选择器及内联简写的正文固定字号() {
        val chapter = chapter(
            "p { font-size:18.4px } .local { font-size:19.4px } #local { font-size:20.4px !important }",
            text(), text(mapOf("class" to "local")), text(mapOf("id" to "local")),
            text(mapOf("style" to "font-size:21.4px !important")),
            text(mapOf("style" to "font:normal 22.4px serif")),
            node("div", text(mapOf("style" to "font-size:inherit")), attributes = mapOf("style" to "font-size:22px")),
            node("div", text(mapOf("style" to "font-size:18.4px")), attributes = mapOf("style" to "font-size:.8em")),
        )
        val body = reading(chapter)
        for (index in 0..4) assertEquals(18f, body.element(index).style.fontSize)
        assertEquals(18f, body.element(5).element(0).style.fontSize)
        assertEquals(18f, body.element(6).element(0).style.fontSize)
        val authored = styleChapter(chapter, baseFontSize = 16f).element(0)
        listOf(18.4f, 19.4f, 20.4f, 21.4f, 22.4f).forEachIndexed { index, size ->
            assertEquals(size, authored.element(index).style.fontSize)
        }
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
    fun 行内与生成内容继承最终段落字号并同步更新相对尺寸() {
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
        assertEquals(36f, paragraph.style.textIndent, .00001f)
        assertEquals(180f, paragraph.style.width!!.value, .0001f)
        assertEquals(18.4f, paragraph.style.margin.top.value, .00001f)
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
    fun 独立预排文本与正文跟随阅读字号而局部短题和紧凑组件保留作者值() {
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
        for (index in 0..2) assertEquals(18.4f, body.element(index).style.fontSize)
        assertEquals(18f, body.element(3).style.fontSize)
        assertEquals(18f, body.element(4).element(0).style.fontSize)
        assertEquals(12.75f, body.element(5).element(0).style.fontSize)
        val unscoped = reading(chapter("p { font-size:18.4px } .center { text-align:center } .padded { padding:1px }",
            text(mapOf("class" to "center")), text(mapOf("class" to "padded"))))
        assertEquals(18.4f, unscoped.element(0).style.fontSize)
        assertEquals(18f, unscoped.element(1).style.fontSize)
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
    fun `表题格内和生成内容保留书内字号及作者行高倍率`() {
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
        assertEquals(18f * 1.6f, checkNotNull(body.element(0).style.lineHeight), .00001f)
        assertEquals(22.5f, body.element(0).element(0).style.fontSize)
        assertEquals(22.5f * 1.6f, body.element(0).element(0).style.lineHeight)
        val table = body.element(1)
        val caption = table.element(0).style
        assertEquals(16f, authored.element(1).element(0).style.fontSize)
        assertEquals(16f, caption.fontSize)
        assertEquals(27.2f, caption.lineHeight)
        assertEquals(8f, caption.margin.bottom.value)
        val row = table.element(1).element(0)
        assertEquals(16f, row.element(0).style.fontSize)
        val cell = row.element(1)
        assertEquals(6.4f, cell.style.padding.top.value, .00001f)
        assertEquals(8f, cell.element(0).style.fontSize)
        assertEquals(20f, cell.element(2).style.fontSize)
        assertEquals(10f, cell.element(2).element(0).style.fontSize)
        for ((css, expected) in listOf("" to 16f * 1.6f, "body { line-height:normal }" to null)) {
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
