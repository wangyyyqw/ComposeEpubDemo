package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class StyleChapterTest {
    @Test
    fun 混合选择器按原始声明顺序级联并区分伪元素() {
        val chapter = chapter(
            """
            P { font-size: 20px }
            .b.a { color: red }
            .a.b { color: green }
            .a { font-weight: 400 }
            [data-x] { font-weight: 650 }
            #main { text-align: left }
            :is(#main, .other) { text-align: right }
            body > .intro + p.b { background-color: blue !important }
            #main { background-color: red }
            :where(.missing, .a)::before { content: '前' }
            .b::before { color: red }
            [data-x]::before { color: blue }
            section #main { display: none }
            """.trimIndent(),
            node("p", attributes = mapOf("class" to "intro")),
            node("p", EpubText("正文"), attributes = mapOf("id" to "main", "class" to "a b a", "data-x" to "1")),
        )
        val paragraph = styleChapter(chapter).element(0).element(1)
        assertEquals(20f, paragraph.style.fontSize)
        assertEquals(0xFF008000u, paragraph.style.color)
        assertEquals(650, paragraph.style.fontWeight)
        assertEquals(CssTextAlign.Right, paragraph.style.textAlign)
        assertEquals(0xFF0000FFu, paragraph.style.backgroundColor)
        assertEquals(CssDisplay.Block, paragraph.style.display)
        val before = paragraph.element(0)
        assertEquals(StyledElementSource.Before, before.source)
        assertEquals(StyledText("前"), before.children.single())
        assertEquals(0xFF0000FFu, before.style.color)
    }

    @Test
    fun `兼容对齐值沿用声明级联继承和无效值丢弃`() {
        val cases = listOf(
            "-webkit-center" to CssTextAlign.Center, "-webkit-left" to CssTextAlign.Left,
            "-webkit-right" to CssTextAlign.Right, "-webkit-auto" to CssTextAlign.Start, "auto" to CssTextAlign.Start,
        )
        for ((value, expected) in cases) {
            val previous = if (expected == CssTextAlign.Left) CssTextAlign.Right else CssTextAlign.Left
            val old = previous.name.lowercase()
            val declarations = listOf(
                "text-align: $old; text-align: $value" to expected,
                "text-align: $old; TEXT-ALIGN: \t${value.uppercase()}\n" to expected,
                "text-align: $value; text-align: $old" to previous,
                "text-align: $old !important; text-align: $value !important; text-align: $old" to expected,
                "text-align: $value !important; text-align: $old !important" to previous,
                "text-align: $old; text-align: $value; text-align: -webkit-justify !important; text-align: center right" to expected,
                "text-align: $old; text-align: -webkit-unknown !important" to previous,
            )
            val chapter = chapter(
                "body { text-align: $old }" + declarations.mapIndexed { index, (css, _) ->
                    ".case$index { $css }"
                }.joinToString(""),
                *declarations.mapIndexed { index, _ ->
                    node("p", node("span", EpubText("继承")),
                        node("span", EpubText("显式继承"), attributes = mapOf("style" to "text-align: $old; text-align: inherit")),
                        attributes = mapOf("class" to "case$index"))
                }.toTypedArray(),
            )
            for (root in listOf(styleChapter(chapter), prepareChapterStyles(chapter, readerStyle = CssReaderStyle()).root)) {
                val body = root.element(0)
                declarations.forEachIndexed { index, (_, alignment) ->
                    val paragraph = body.element(index)
                    assertEquals(alignment, paragraph.style.textAlign, "$value / $index")
                    assertEquals(alignment, paragraph.element(0).style.textAlign)
                    assertEquals(alignment, paragraph.element(1).style.textAlign)
                }
            }
        }
    }

    @Test
    fun cascadeUsesOriginSpecificityOrderAndValidValues() {
        val chapter = chapter(
            """
            body { color: #234; font-style: italic }
            .entry { color: blue; background-color: green !important; font-weight: 630 }
            #main { color: purple; background-color: teal !important }
            .entry { font-weight: 650; font-weight: 1200; color: black !important }
            #main { color: red ! /* 书籍注释 */ important; display: inline-block }
            """.trimIndent(),
            EpubElement("p", mapOf(
                "id" to "main", "class" to "entry",
                "style" to "color: yellow; background: rgba(0, 40, 80, .5) !important; display: revert",
            ), listOf(EpubText("正文"), EpubElement("i", mapOf("style" to "font-style: unset"), emptyList()))),
            EpubElement("p", mapOf("class" to "entry", "style" to "color: white !important"), emptyList()),
        )
        val body = styleChapter(chapter).element(0)
        val paragraph = body.element(0)
        assertEquals(0xFF223344u, body.style.color)
        assertEquals(0xFFFF0000u, paragraph.style.color)
        assertEquals(0x80002850u, paragraph.style.backgroundColor)
        assertEquals(650, paragraph.style.fontWeight)
        assertEquals(CssDisplay.Block, paragraph.style.display)
        assertEquals(true, paragraph.element(1).style.italic)
        assertEquals(paragraph.style.color, paragraph.element(1).style.color)
        assertNull(paragraph.element(1).style.backgroundColor)
        assertEquals(0xFFFFFFFFu, body.element(1).style.color)
    }

    @Test
    fun importsUseEachSheetPathAndKeepCascadeOrder() {
        val chapter = chapter(
            """
            @import url('./theme.css') screen;
            @import 'missing.css';
            @import 'ignored.css' print;
            @import 'https://example.invalid/theme.css';
            p { color: #234; }
            @import 'late.css';
            @media screen { p { text-align: justify } }
            @media print { p { display: none !important } }
            @media print, { p { display: none !important } }
            """.trimIndent(),
            EpubElement("p", emptyMap(), listOf(EpubText("正文"))),
        ).let { chapter ->
            chapter.copy(styleSheets = chapter.styleSheets + EpubStyleSheet(
                "OPS/css/print.css", "p { display: none !important }", media = "print",
            ))
        }
        val resources = mapOf(
            "OPS/css/theme.css" to "@import '../shared/type.css'; p { color: red; font-weight: bold }",
            "OPS/shared/type.css" to "@import '../css/book.css'; @import '../css/theme.css'; p { font-family: '书内 字体', serif }",
        )
        val requests = mutableListOf<String>()
        val paragraph = styleChapter(chapter) { path ->
            requests += path
            resources[path]?.encodeToByteArray()
        }.element(0).element(0).style
        assertEquals(listOf("OPS/css/theme.css", "OPS/shared/type.css", "OPS/css/missing.css"), requests)
        assertEquals(0xFF223344u, paragraph.color)
        assertEquals(listOf("书内 字体", "serif"), paragraph.fontFamilies)
        assertEquals(700, paragraph.fontWeight)
        assertEquals(CssTextAlign.Justify, paragraph.textAlign)
        assertEquals(CssDisplay.Block, paragraph.display)
    }

    @Test
    fun selectorsSeeElementSiblingsAndHiddenNodesKeepSourceSlots() {
        val root = styleChapter(chapter(
            """
            section.reader > p.lead + p[data-mode^='QUI' i] { white-space: pre-line }
            main > p span { font-weight: 900 }
            section .lead ~ p:nth-child(2n + 1) span[data-part~='word'] { color: navy }
            section p:where(#final) span { color: orange }
            """.trimIndent(),
            EpubElement("section", mapOf("class" to "reader"), listOf(
                EpubElement("p", mapOf("class" to "lead"), emptyList()),
                EpubText("\n  "),
                EpubElement("p", mapOf("data-mode" to "quiet", "hidden" to ""), listOf(
                    EpubElement("span", emptyMap(), listOf(EpubText("隐藏"))),
                )),
                EpubElement("p", mapOf("id" to "final"), listOf(
                    EpubElement("span", mapOf("data-part" to "other word"), listOf(EpubText("可见"))),
                )),
            )),
        ))
        val section = root.element(0).element(0)
        val hidden = section.element(2)
        assertEquals(CssDisplay.None, hidden.style.display)
        assertEquals(CssWhiteSpace.PreLine, hidden.element(0).style.whiteSpace)
        assertEquals(StyledText("隐藏", listOf(0, 0, 2, 0, 0)), hidden.element(0).children.single())
        val visible = section.element(3).element(0)
        assertEquals(0xFF000080u, visible.style.color)
        assertEquals(400, visible.style.fontWeight)
        assertEquals(emptyList(), root.sourcePath)
        assertEquals(listOf(0, 0, 3, 0), visible.sourcePath)
    }

    @Test
    fun measuresPreservePercentAndDistinguishLineHeightInheritance() {
        val root = styleChapter(chapter(
            """
            html { font-size: 20px }
            body { line-height: 1.5 }
            #unit {
                font: italic 600 125%/1.4 '书;text', serif;
                margin: 1em 10% -2px;
                padding: 4pt 1rem;
                letter-spacing: .1em;
                text-indent: 2em;
                width: 60%; height: 2pc;
                break-before: page; page-break-after: always;
            }
            p span { font-size: .8em }
            #fixed { line-height: 120%; text-indent: 10% }
            #fixed span { line-height: inherit }
            #normal { line-height: normal }
            """.trimIndent(),
            EpubElement("p", mapOf("id" to "unit"), listOf(EpubElement("span", emptyMap(), emptyList()))),
            EpubElement("p", mapOf("id" to "fixed"), listOf(EpubElement("span", emptyMap(), emptyList()))),
            EpubElement("p", mapOf("id" to "normal"), emptyList()),
        ))
        val body = root.element(0)
        val paragraph = body.element(0)
        val style = paragraph.style
        assertEquals(25f, style.fontSize)
        assertEquals(35f, style.lineHeight)
        assertEquals(600, style.fontWeight)
        assertEquals(true, style.italic)
        assertEquals(listOf("书;text", "serif"), style.fontFamilies)
        assertEquals(25f, style.margin.top.value)
        assertEquals(40f, style.margin.left.resolve(400f))
        assertEquals(-2f, style.margin.bottom.value)
        assertEquals(16f / 3f, style.padding.top.value, 0.001f)
        assertEquals(20f, style.padding.right.value)
        assertEquals(2.5f, style.letterSpacing)
        assertEquals(50f, style.textIndent)
        val width = assertNotNull(style.width)
        assertEquals(CssLength(60f, CssLengthUnit.Percent), width)
        assertEquals(240f, width.resolve(400f), 0.001f)
        assertEquals(32f, style.height?.value)
        assertEquals(true, style.breakBefore)
        assertEquals(true, style.breakAfter)
        assertEquals(28f, paragraph.element(0).style.lineHeight)
        assertEquals(2.5f, paragraph.element(0).style.letterSpacing)
        assertEquals(24f, body.element(1).element(0).style.lineHeight)
        assertEquals(30f, body.element(1).element(0).style.textIndentLength.resolve(300f), 0.001f)
        assertNull(body.element(2).style.lineHeight)
    }

    @Test
    fun logicalSidesAndGeneratedContentRetainTheirOrigin() {
        val root = styleChapter(chapter(
            """
            #text { direction: rtl; writing-mode: vertical-rl; margin-bottom: 9px !important; margin-inline: 2em 4px;
                    padding-block: 1rem 0; inline-size: 50%; width: 1in }
            #text::before { content: '[' attr(data-label) '\1F4D6]'; color: #123a }
            #text:after { content: '!;'; font-size: larger }
            #undrawn::before { content: '隐藏' }
            """.trimIndent(),
            EpubElement("p", mapOf("id" to "text", "data-label" to "章"), listOf(EpubText("甲📖乙"))),
            EpubElement("p", mapOf("id" to "undrawn", "hidden" to ""), listOf(EpubText("乙"))),
        ))
        val paragraph = root.element(0).element(0)
        val style = paragraph.style
        assertEquals(CssDirection.Rtl, style.direction)
        assertEquals(CssWritingMode.VerticalRl, style.writingMode)
        assertEquals(4f, style.margin.top.value)
        assertEquals(9f, style.margin.bottom.value)
        assertEquals(18f, style.padding.right.value)
        assertEquals(96f, style.width?.value)
        assertEquals(CssLength(50f, CssLengthUnit.Percent), style.height)
        val before = paragraph.element(0)
        val after = paragraph.element(2)
        assertEquals(StyledElementSource.Before, before.source)
        assertEquals(StyledText("[章📖]"), before.children.single())
        assertEquals(0xAA112233u, before.style.color)
        assertEquals(StyledText("甲📖乙", listOf(0, 0, 0)), paragraph.children[1])
        assertEquals(StyledElementSource.After, after.source)
        assertEquals(StyledText("!;"), after.children.single())
        assertNull(before.sourcePath)
        assertNull(after.sourcePath)
        assertEquals(StyledText("乙", listOf(0, 1, 0)), root.element(0).element(1).children.single())
    }

    @Test
    fun baseInputsArePerCallAndAuthorsCanOverrideThem() {
        val chapter = chapter(
            "html { font-size: 1.25rem } h1 { font-size: large } code { line-height: 36px }",
            EpubElement("h1", emptyMap(), listOf(EpubText("标题"))),
            EpubElement("code", emptyMap(), listOf(EpubText("正文"))),
        )
        val defaults = styleChapter(chapter)
        val resized = styleChapter(chapter, baseFontSize = 24f, baseLineHeight = 1.8f)
        assertEquals(22.5f, defaults.style.fontSize)
        assertEquals(36f, defaults.style.lineHeight)
        assertEquals(30f, resized.style.fontSize)
        assertEquals(54f, resized.style.lineHeight!!, 0.001f)
        assertEquals(27f, resized.element(0).element(0).style.fontSize, 0.001f)
        assertEquals(36f, resized.element(0).element(1).style.lineHeight)
        assertEquals(defaults, styleChapter(chapter))
    }

    @Test
    fun normalBaseLineHeightRemainsDistinctFromReadingOverride() {
        val chapter = chapter(
            "pre { line-height: normal } code { line-height: 36px }",
            EpubElement("p", emptyMap(), listOf(EpubText("正文"))),
            EpubElement("pre", emptyMap(), listOf(EpubText("预格式"))),
            EpubElement("code", emptyMap(), listOf(EpubText("代码"))),
        )
        val authored = styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
        assertNull(authored.style.lineHeight)
        assertNull(authored.element(0).element(0).style.lineHeight)
        val reader = styleChapter(chapter, CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f),
            baseFontSize = 16f, baseLineHeight = null).element(0)
        assertEquals(28.8f, reader.element(0).style.lineHeight!!, 0.001f)
        assertNull(reader.element(1).style.lineHeight)
        assertEquals(36f, reader.element(2).style.lineHeight)
    }

    @Test
    fun readerStyleAppliesToProseWhilePreservingBookTypography() {
        val chapter = chapter(
            """
            body { line-height: 1.7 }
            h1 { font-size: 1.4em }
            h2 { line-height: 1.25 }
            p { line-height: 1.2 !important }
            .left { text-align: left }
            .poem p { line-height: 1.1 !important }
            span { font-size: 125%; font-family: '书内字体', sans-serif }
            """.trimIndent(),
            EpubElement("h1", emptyMap(), listOf(EpubText("章标题"))),
            EpubElement("h2", emptyMap(), listOf(EpubText("小节"))),
            EpubElement("p", emptyMap(), listOf(EpubText("阅读正文"),
                EpubElement("span", emptyMap(), listOf(EpubText("大字"))))),
            EpubElement("section", mapOf("class" to "left"), listOf(EpubElement("p", emptyMap(), listOf(EpubText("左对齐"))))),
            EpubElement("section", mapOf("class" to "poem"), listOf(EpubElement("p", emptyMap(), listOf(EpubText("诗行"))))),
        )
        val body = styleChapter(chapter, readerStyle = CssReaderStyle()).element(0)
        val heading = body.element(0).style
        val paragraph = body.element(2)
        assertEquals(listOf("serif"), heading.fontFamilies)
        assertEquals(40.32f, assertNotNull(heading.lineHeight), 0.001f)
        assertEquals(33.75f, body.element(1).style.lineHeight)
        assertEquals(CssTextAlign.Start, paragraph.style.textAlign)
        assertFalse(paragraph.style.hasDeclaredTextAlign)
        assertFalse(paragraph.style.hasDeclaredTextSpacingTrim)
        assertEquals(28.8f, assertNotNull(paragraph.style.lineHeight), 0.001f)
        assertEquals(22.5f, paragraph.element(1).style.fontSize)
        assertEquals(listOf("书内字体", "sans-serif"), paragraph.element(1).style.fontFamilies)
        assertEquals(CssTextAlign.Left, body.element(3).element(0).style.textAlign)
        val poem = body.element(4).element(0).style
        assertEquals(CssTextAlign.Start, poem.textAlign)
        assertEquals(28.8f, assertNotNull(poem.lineHeight), 0.001f)
        assertEquals(CssTextAlign.Start, styleChapter(chapter).element(0).element(2).style.textAlign)
    }

    @Test
    fun readerLineHeightReachesInlineRunsAndGeneratedText() {
        val chapter = chapter(
            """
            body { line-height: 36px }
            p::before { content: '前'; line-height: inherit }
            p::after { content: '后'; line-height: 26px }
            b { font-size: .75em; line-height: unset }
            .local { font-size: 1.25em; line-height: 120% }
            .normal { line-height: normal }
            """.trimIndent(),
            node("p", EpubText("正文"), node("em", node("b", EpubText("强调"))),
                node("span", node("small", EpubText("局部")), attributes = mapOf("class" to "local")),
                node("span", node("em", EpubText("默认")), attributes = mapOf("class" to "normal"))),
        )
        val authored = styleChapter(chapter, baseFontSize = 16f).element(0).element(0)
        assertEquals(36f, authored.element(2).element(0).style.lineHeight)
        assertEquals(24f, authored.element(3).element(0).style.lineHeight)

        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f)
        val paragraph = styleChapter(chapter, reader, baseFontSize = 16f).element(0).element(0)
        assertEquals(32f, paragraph.style.lineHeight)
        assertEquals(32f, paragraph.element(0).style.lineHeight)
        assertEquals(32f, paragraph.element(2).style.lineHeight)
        assertEquals(24f, paragraph.element(2).element(0).style.lineHeight)
        assertEquals(30f, assertNotNull(paragraph.element(3).style.lineHeight), 0.001f)
        assertEquals(30f, assertNotNull(paragraph.element(3).element(0).style.lineHeight), 0.001f)
        assertNull(paragraph.element(4).element(0).style.lineHeight)
        assertEquals(26f, paragraph.element(5).style.lineHeight)
        assertNull(paragraph.element(0).sourcePath)
        assertEquals(StyledText("强调", listOf(0, 0, 1, 0, 0)), paragraph.element(2).element(0).children.single())

        val lineHeightOnly = styleChapter(chapter, reader.copy(fontSize = null), baseFontSize = 16f).element(0).element(0)
        assertEquals(19.2f, assertNotNull(lineHeightOnly.element(2).element(0).style.lineHeight), 0.001f)
    }

    @Test
    fun readerLineHeightKeepsIndependentStructuredBlockMetrics() {
        val chapter = chapter(
            "body { line-height: 36px } .poem p::before { content: '前' }",
            node("div", EpubText("正文"), node("em", EpubText("强调")),
                node("section", node("p", node("i", EpubText("诗行"))), attributes = mapOf("class" to "poem"))),
        )
        val prose = styleChapter(chapter, CssReaderStyle(fontSize = 20f), baseFontSize = 16f).element(0).element(0)
        assertEquals(36f, prose.style.lineHeight)
        assertEquals(36f, prose.element(1).style.lineHeight)
        val poem = prose.element(2).element(0)
        assertEquals(32f, poem.style.lineHeight)
        assertEquals(32f, poem.element(0).style.lineHeight)
        assertEquals(32f, poem.element(1).style.lineHeight)
    }

    @Test
    fun fontFacesFollowStyleSheetPathsAndTryPackagedSourcesInOrder() {
        val chapter = chapter(
            """
            @import '../theme/regular.css';
            @media print { @font-face { font-family: 印刷; src: url(print.ttf) } }
            @font-face { font-family: '书体'; font-weight: bold; font-style: italic; src: url('../fonts/Bold.otf') format(opentype) }
            p { font-family: '书体', serif }
            """.trimIndent(),
            EpubElement("p", emptyMap(), listOf(EpubText("正文"))),
        )
        val prepared = prepareChapterStyles(chapter, readerStyle = CssReaderStyle()) { path ->
            assertEquals("OPS/theme/regular.css", path)
            """
            @font-face {
                font-family: '书体'; font-weight: 400 600; font-style: oblique;
                src: local('系统字体'), url(https://example.invalid/font.ttf), url(web.woff2) format('WOFF2'),
                     url(missing.ttf), url(corrupt.ttf), url('Face Regular.ttf') format('truetype');
            }
            """.trimIndent().encodeToByteArray()
        }
        val (regular, bold) = prepared.fontFaces
        assertEquals(2, prepared.fontFaces.size)
        assertEquals("书体", regular.family)
        assertEquals(400..600, regular.weight)
        assertEquals(CssFontFaceStyle.Oblique, regular.style)
        assertEquals(CssFontSource.Local("系统字体"), regular.sources.first())
        assertEquals(700..700, bold.weight)
        assertEquals(CssFontFaceStyle.Italic, bold.style)
        assertEquals(CssFontSource.Resource("OPS/fonts/Bold.otf", "opentype"), bold.sources.single())
        assertEquals(listOf("书体", "serif"), prepared.root.element(0).element(0).style.fontFamilies)
        val requests = mutableListOf<String>()
        val source = regular.firstBookSource(
            loadResource = { path -> requests.add(path); if (path.endsWith("missing.ttf")) null else byteArrayOf(1) },
            acceptFormat = { it != "woff2" },
        ) { candidate, _ -> candidate.path.takeUnless { it.endsWith("corrupt.ttf") } }
        assertEquals("OPS/theme/Face Regular.ttf", source)
        assertEquals(listOf("OPS/theme/missing.ttf", "OPS/theme/corrupt.ttf", "OPS/theme/Face Regular.ttf"), requests)
    }

    @Test
    fun `local允许合法format提示且保留其与URL的来源顺序`() {
        val prepared = prepareChapterStyles(chapter("""
            @font-face { font-family: 提示; src: local('宋体') format('woff2'), url(good.ttf) format(truetype) }
            @font-face { font-family: 非法; src: local('黑体') unexpected, url(next.ttf) }
        """.trimIndent(), EpubElement("p", emptyMap(), listOf(EpubText("正文")))))
        assertEquals(listOf(CssFontSource.Local("宋体"), CssFontSource.Resource("OPS/css/good.ttf", "truetype")),
            prepared.fontFaces.first().sources)
        assertEquals(listOf(CssFontSource.Resource("OPS/css/next.ttf")), prepared.fontFaces.last().sources)
    }

    @Test
    fun visibilityCanBeRestoredInsideAHiddenElement() {
        val body = styleChapter(chapter(
            """
            section { visibility: hidden }
            section::before { content: '隐藏' }
            section::after { content: '可见'; visibility: visible }
            .show { visibility: visible !important }
            .collapse { visibility: collapse }
            """.trimIndent(),
            node("section", node("span", EpubText("继承")),
                node("span", EpubText("恢复"), attributes = mapOf("class" to "show", "style" to "visibility: hidden")),
                node("span", EpubText("初始"), attributes = mapOf("style" to "visibility: initial"))),
            node("div", node("span", EpubText("折叠"), attributes = mapOf("style" to "visibility: unset")),
                attributes = mapOf("class" to "collapse")),
        )).element(0)
        val section = body.element(0)
        assertEquals(CssDisplay.Block, section.style.display)
        assertEquals(CssVisibility.Hidden, section.style.visibility)
        assertEquals(CssVisibility.Hidden, section.element(0).style.visibility)
        assertEquals(CssVisibility.Hidden, section.element(1).style.visibility)
        assertEquals(CssVisibility.Visible, section.element(2).style.visibility)
        assertEquals(StyledText("恢复", listOf(0, 0, 1, 0)), section.element(2).children.single())
        assertEquals(CssVisibility.Visible, section.element(3).style.visibility)
        assertEquals(CssVisibility.Visible, section.element(4).style.visibility)
        assertEquals(CssVisibility.Collapse, body.element(1).element(0).style.visibility)
    }

    @Test
    fun decorationShorthandResetsLonghandsAndPreservesCascade() {
        val paragraph = styleChapter(chapter(
            """
            p { color: #456; text-decoration: underline line-through dotted rgb(17 34 51);
                text-decoration-style: wavy !important; text-decoration: underline underline; }
            .inherit { text-decoration: inherit }
            u { text-decoration-style: dashed; text-decoration-color: green; text-decoration: overline; }
            """.trimIndent(),
            node("p", node("span", EpubText("普通")), node("span", EpubText("继承"), attributes = mapOf("class" to "inherit")),
                node("u", EpubText("上划线")), node("del", EpubText("删除")),
                node("abbr", EpubText("缩写"), attributes = mapOf("title" to "缩写说明"))),
        )).element(0).element(0)
        val style = paragraph.style
        assertEquals(setOf(CssTextDecorationLine.Underline, CssTextDecorationLine.LineThrough), style.textDecorationLines)
        assertEquals(CssTextDecorationStyle.Wavy, style.textDecorationStyle)
        assertEquals(0xFF112233u, style.textDecorationColor)
        assertEquals(emptySet(), paragraph.element(0).style.textDecorationLines)
        assertEquals(style.textDecorationLines, paragraph.element(1).style.textDecorationLines)
        assertEquals(style.textDecorationStyle, paragraph.element(1).style.textDecorationStyle)
        assertEquals(style.textDecorationColor, paragraph.element(1).style.textDecorationColor)
        val overline = paragraph.element(2).style
        assertEquals(setOf(CssTextDecorationLine.Overline), overline.textDecorationLines)
        assertEquals(CssTextDecorationStyle.Solid, overline.textDecorationStyle)
        assertNull(overline.textDecorationColor)
        assertEquals(setOf(CssTextDecorationLine.LineThrough), paragraph.element(3).style.textDecorationLines)
        assertEquals(CssTextDecorationStyle.Dotted, paragraph.element(4).style.textDecorationStyle)
    }

    @Test
    fun wordSpacingAndVerticalAlignUseTheirOwnFontReferences() {
        val paragraph = styleChapter(chapter(
            """
            p { font-size: 17px; line-height: 1.6; word-spacing: -.25em }
            sup { font-size: .7em }
            sub { font-size: 2em }
            .percent { vertical-align: 10%; word-spacing: 10% }
            .half { font-size: 20px; vertical-align: -.5em; word-spacing: .5rem }
            .top { vertical-align: text-top; word-spacing: normal }
            """.trimIndent(),
            node("p", node("sup", node("em", EpubText("上标"))), node("sub", EpubText("下标")),
                node("span", EpubText("百分比"), attributes = mapOf("class" to "percent")),
                node("span", EpubText("长度"), attributes = mapOf("class" to "half")),
                node("span", EpubText("顶部"), attributes = mapOf("class" to "top"))),
        ), baseFontSize = 16f).element(0).element(0)
        val sup = paragraph.element(0)
        val sub = paragraph.element(1).style
        val percent = paragraph.element(2).style
        val length = paragraph.element(3).style
        assertEquals(-4.25f, paragraph.style.wordSpacing)
        assertEquals(-4.25f, sub.wordSpacing)
        assertEquals(-4.25f, percent.wordSpacing)
        assertEquals(8f, length.wordSpacing)
        assertEquals(0f, paragraph.element(4).style.wordSpacing)
        assertEquals(CssVerticalAlign.Superscript, sup.style.verticalAlign)
        assertEquals(-6.6667f, sup.style.verticalAlignShift(17f, 19.04f), 0.001f)
        assertEquals(CssVerticalAlign.Baseline, sup.element(0).style.verticalAlign)
        assertEquals(CssVerticalAlign.Subscript, sub.verticalAlign)
        assertEquals(4.4f, sub.verticalAlignShift(17f, 54.4f), 0.001f)
        assertEquals(CssLength(10f, CssLengthUnit.Percent), percent.verticalAlignOffset)
        assertEquals(-2.72f, percent.verticalAlignShift(17f, assertNotNull(percent.lineHeight)), 0.001f)
        assertEquals(10f, length.verticalAlignShift(17f, 32f))
        assertEquals(CssVerticalAlign.Top, paragraph.element(4).style.verticalAlign)
    }

    @Test
    fun verticalRubyUsesAuthoredOrientationAndRelativeAnnotationSize() {
        val paragraph = styleChapter(chapter(
            """
            html, body { writing-mode: vertical-rl; text-orientation: upright }
            p { inline-size: 10em; block-size: 45%; text-indent: 2em }
            ruby { ruby-position: over }
            .under { ruby-position: under; text-orientation: sideways !important }
            .sample rt { font-size: .55em; text-orientation: unset }
            rt span { ruby-position: initial; text-orientation: initial }
            """.trimIndent(),
            node("p", node("ruby", EpubText("山"), node("rt", EpubText("shān"))),
                node("ruby", EpubText("川"), node("rt", node("span", EpubText("chuān"))),
                    attributes = mapOf("class" to "sample under", "style" to "text-orientation: upright"))),
        )).element(0).element(0)
        val first = paragraph.element(0).element(1).style
        val second = paragraph.element(1).element(1)
        assertEquals(CssLength(180f), paragraph.style.height)
        assertEquals(CssLength(45f, CssLengthUnit.Percent), paragraph.style.width)
        assertEquals(CssWritingMode.VerticalRl, first.writingMode)
        assertEquals(CssTextOrientation.Upright, first.textOrientation)
        assertEquals(CssRubyPosition.Over, first.rubyPosition)
        assertEquals(9f, first.fontSize)
        assertEquals(0f, first.textIndent)
        assertEquals(CssTextOrientation.Sideways, second.style.textOrientation)
        assertEquals(CssRubyPosition.Under, second.style.rubyPosition)
        assertEquals(9.9f, second.style.fontSize, 0.001f)
        assertEquals(CssTextOrientation.Mixed, second.element(0).style.textOrientation)
        assertEquals(CssRubyPosition.Over, second.element(0).style.rubyPosition)
    }

    @Test
    fun readerSizeScalesNestedEmAndInlineTextOnceAtEachSize() {
        val chapter = chapter(
            """
            body.page { font-size: .75em; }
            .panel { font-size: .9em; width: 70%; padding: 2em 1.3em; }
            h1 { font-size: 1.2em; text-align: center; }
            p { margin: 0; line-height: 130%; } .tips { font-size: .7em; }
            .tips::after { content: '!'; font-size: .5em; }
            """.trimIndent(),
            node("div", node("h1", EpubText("制作说明")),
                node("p", EpubText("正文"), node("b", EpubText("加粗"), attributes = mapOf("style" to "font-size: 1.1em"))),
                node("p", EpubText("提示"), attributes = mapOf("class" to "tips")), attributes = mapOf("class" to "panel")),
            bodyAttributes = mapOf("class" to "page"),
        )
        for (target in listOf(21f, 25f, 21f, null)) {
            val reader = CssReaderStyle(fontSize = target)
            val panel = styleChapter(chapter, reader, baseFontSize = 16f).element(0).element(0)
            val proseSize = (target ?: 16f) * .75f * .9f
            assertEquals(proseSize * 1.2f, panel.element(0).style.fontSize, 0.001f)
            assertEquals(proseSize, panel.element(1).style.fontSize, 0.001f)
            assertEquals(proseSize * 1.1f, panel.element(1).element(1).style.fontSize, 0.001f)
            assertEquals(proseSize * .7f, panel.element(2).style.fontSize, 0.001f)
            val generated = panel.element(2).element(1)
            assertEquals(proseSize * .7f * .5f, generated.style.fontSize, 0.001f)
            assertEquals(StyledElementSource.After, generated.source)
            assertNull(generated.sourcePath)
            assertEquals(proseSize, panel.style.fontSize, 0.001f)
            val boxSize = 16f * .75f * .9f
            assertEquals(boxSize * 2f, panel.style.padding.top.value, 0.001f)
            assertEquals(boxSize * 1.3f, panel.style.padding.left.value, 0.001f)
            assertEquals(CssLength(70f, CssLengthUnit.Percent), panel.style.width)
        }
    }

    @Test
    fun 绝对根与正文字号为相对单位提供稳定基准() {
        val chapter = chapter(
            """
            html { font-size: 20px; } body { font-size: 14px; }
            p { margin: .5em 0; text-indent: 2em; }
            .panel { font-size: 75%; padding: .5rem 1em; width: 12em; }
            .root { font-size: .8rem; }
            """.trimIndent(),
            node("h1", EpubText("标题"), attributes = mapOf("style" to "font-size: 1.4em")),
            node("p", EpubText("普通正文")),
            node("div", node("p", EpubText("继承说明")),
                node("p", EpubText("根字号"), node("b", EpubText("小"), attributes = mapOf("style" to "font-size:.5em")),
                    attributes = mapOf("class" to "root")),
                node("div", node("p", EpubText("继承根字号")),
                    node("p", EpubText("根内相对字号"), attributes = mapOf("style" to "font-size: .5em")),
                    attributes = mapOf("class" to "root")), attributes = mapOf("class" to "panel")),
        )
        for (target in listOf(16f, 18f, 22f)) {
            val body = styleChapter(chapter, CssReaderStyle(fontSize = target), baseFontSize = 16f).element(0)
            val heading = body.element(0).style
            val prose = body.element(1).style
            val panel = body.element(2)
            val base = 14f
            val root = 20f
            assertEquals(target * 1.4f, heading.fontSize, 0.001f)
            assertEquals(target * 1.4f * 1.6f, assertNotNull(heading.lineHeight), 0.001f)
            assertEquals(target, prose.fontSize)
            assertEquals(target * 1.6f, assertNotNull(prose.lineHeight), 0.001f)
            assertEquals(target * 2f, prose.textIndent, 0.001f)
            assertEquals(base * .5f, prose.margin.top.value, 0.001f)
            assertEquals(root * .5f, panel.style.padding.top.value, 0.001f)
            assertEquals(base * .75f, panel.style.padding.left.value, 0.001f)
            assertEquals(CssLength(126f), panel.style.width)
            assertEquals(target * .75f, panel.element(0).style.fontSize, 0.001f)
            assertEquals(target * .8f, panel.element(1).style.fontSize, 0.001f)
            assertEquals(target * .8f * .5f, panel.element(1).element(1).style.fontSize, 0.001f)
            assertEquals(target * .8f, panel.element(2).element(0).style.fontSize, 0.001f)
            assertEquals(target * .8f * .5f, panel.element(2).element(1).style.fontSize, 0.001f)
        }
    }

    @Test
    fun 普通文本块覆盖通用比例且保留局部比例与固定标题() {
        val chapter = chapter(
            "div, pre, blockquote { font-size:.75em } .small { font-size:.75em } " +
                "section { font-size:14px } h1 { font-size:1.25em } h2 { font-size:17px; margin-left:1rem }",
            node("div", EpubText("正文")), node("pre", EpubText("对照")), node("blockquote", EpubText("引句")),
            node("pre", EpubText("小字"), attributes = mapOf("class" to "small")),
            node("section", node("h1", EpubText("相对标题")), node("h2", EpubText("固定标题"))),
        )
        val body = styleChapter(chapter, CssReaderStyle(fontSize = 20f), baseFontSize = 16f).element(0)
        assertEquals(listOf(20f, 20f, 20f, 15f), (0..3).map { body.element(it).style.fontSize })
        assertEquals(25f, body.element(4).element(0).style.fontSize)
        assertEquals(17f, body.element(4).element(1).style.fontSize)
        assertEquals(16f, body.element(4).element(1).style.margin.left.value)
    }

    @Test
    fun 标题边距按最终字号而普通段距按书内字号计算() {
        val chapter = chapter(
            """
            body { margin: 1em 1.2em; line-height: 1.7; }
            h1 { text-align: center; margin: 1.2em 0 1em; font-size: 1.4em; }
            p { text-indent: 2em; margin: .5em 0; }
            div { margin: .5em 0; }
            """.trimIndent(),
            node("h1", EpubText("盒模型标题")),
            node("p", EpubText("普通正文保留作者外边距")),
            node("div", EpubText("普通文本块同样保留作者外边距")),
        )
        for (target in listOf(18f, 22f, 18f, null)) {
            val body = styleChapter(chapter, CssReaderStyle(fontSize = target), baseFontSize = 16f).element(0)
            val size = target ?: 16f
            val heading = body.element(0).style
            assertEquals(16f, body.style.margin.top.value)
            assertEquals(16f * 1.2f, body.style.margin.left.value, 0.001f)
            assertEquals(size * 1.4f, heading.fontSize, 0.001f)
            assertEquals(size * 1.4f * 1.2f, heading.margin.top.value, 0.001f)
            assertEquals(size * 1.4f, heading.margin.bottom.value, 0.001f)
            assertEquals(8f, body.element(1).style.margin.top.value)
            assertEquals(size * .5f, body.element(2).style.margin.bottom.value)
        }
    }

    @Test
    fun readerMarginsFollowNestedStructuredAndPreservedTypography() {
        val chapter = chapter(
            """
            p, pre { margin: 1em; }
            .panel { font-size: .75em; margin: 1em; padding: 1em; border: .1em solid; width: 8em; }
            .root { font-size: .5rem; margin: 1rem; }
            .local { font-size: 75%; }
            .structured { text-align: center; }
            pre { font-size: .75em; }
            .tight { line-height: 1; } .compact { font-size: .7em; }
            .absolute { font-size: 12px; }
            """.trimIndent(),
            node("div", node("p", EpubText("继承局部相对字号")),
                node("p", EpubText("相对根字号"), attributes = mapOf("class" to "root")),
                attributes = mapOf("class" to "panel")),
            node("p", EpubText("局部字号"), attributes = mapOf("class" to "local")),
            node("p", EpubText("结构化标题"), attributes = mapOf("class" to "structured")),
            node("pre", EpubText("保留组件")),
            node("div", node("p", EpubText("紧凑文本"), attributes = mapOf("class" to "compact")),
                attributes = mapOf("class" to "tight")),
            node("p", EpubText("绝对字号"), attributes = mapOf("class" to "absolute")),
        )
        val body = styleChapter(chapter, CssReaderStyle(fontSize = 20f), baseFontSize = 16f).element(0)
        val panel = body.element(0)
        assertEquals(15f, panel.element(0).style.margin.top.value)
        assertEquals(10f, panel.element(1).style.fontSize)
        assertEquals(20f, panel.element(1).style.margin.top.value)
        assertEquals(12f, panel.style.margin.top.value)
        assertEquals(12f, panel.style.padding.left.value)
        assertEquals(1.2f, panel.style.border.left.width, 0.001f)
        assertEquals(CssLength(96f), panel.style.width)
        assertEquals(15f, body.element(1).style.margin.top.value)
        assertEquals(20f, body.element(2).style.margin.top.value)
        assertEquals(20f, body.element(3).style.fontSize)
        assertEquals(12f, body.element(3).style.margin.top.value)
        assertEquals(14f, body.element(4).element(0).style.margin.top.value, 0.001f)
        assertEquals(12f, body.element(5).style.margin.top.value)
    }

    @Test
    fun 局部文字的根相对外边距按字号变化的比例换算() {
        val chapter = chapter(
            "body { font-size:14px } p { margin:.5em 0 0 1rem } .small { font-size:.75em }",
            node("p", EpubText("局部字号"), attributes = mapOf("class" to "small")),
            node("p", EpubText("固定字号"), attributes = mapOf("style" to "font-size:14px")),
        )
        val body = styleChapter(chapter, CssReaderStyle(fontSize = 18f), baseFontSize = 16f).element(0)
        val small = body.element(0).style
        assertEquals(13.5f, small.fontSize)
        assertEquals(6.75f, small.margin.top.value)
        assertEquals(16f * 18f / 14f, small.margin.left.value, .001f)
        val fixed = body.element(1).style
        assertEquals(18f, fixed.fontSize)
        assertEquals(7f, fixed.margin.top.value)
        assertEquals(16f, fixed.margin.left.value)
    }

    @Test
    fun 全局相对字号由普通正文覆盖而书内盒间距保持原值() {
        val chapter = chapter(
            "body { font-size: .75em; margin: 1em; } p { margin: 1em; }",
            node("p", EpubText("继承正文相对基准")),
        )
        val body = styleChapter(chapter, CssReaderStyle(fontSize = 18f), baseFontSize = 16f).element(0)
        assertEquals(12f, body.style.margin.top.value)
        assertEquals(18f, body.element(0).style.fontSize)
        assertEquals(12f, body.element(0).style.margin.top.value)
    }

    @Test
    fun 逻辑边距按级联结果换算并保留百分比和关键字() {
        val chapter = chapter(
            """
            body { margin: 2em 3em; }
            h1 { font-size: 1.5em; margin: 1em 2rem 10% -.5em; margin-block-start: .5em !important; margin-left: 7px; }
            h1.vertical { writing-mode: vertical-rl; direction: rtl; margin: 1em;
                margin-inline: 2rem 3px; margin-block: 4px -.5em !important; margin-right: 3em; }
            """.trimIndent(),
            node("h1", EpubText("逻辑外边距"), attributes = mapOf(
                "style" to "margin-top: 3px; margin-inline-start: -.25em !important; margin-right: inherit",
            )),
            node("h1", EpubText("竖排外边距"), attributes = mapOf("class" to "vertical")),
            node("h1", EpubText("关键字外边距"), attributes = mapOf(
                "style" to "margin: 1em !important; margin-top: initial !important; margin-right: unset !important; " +
                    "margin-bottom: auto !important; margin-left: inherit !important",
            )),
        )
        val body = styleChapter(chapter, CssReaderStyle(fontSize = 20f), baseFontSize = 16f).element(0)
        val horizontal = body.element(0).style.margin
        assertEquals(15f, horizontal.top.value)
        assertEquals(48f, horizontal.right.value)
        assertEquals(CssLength(10f, CssLengthUnit.Percent), horizontal.bottom)
        assertEquals(-7.5f, horizontal.left.value)
        val vertical = body.element(1).style.margin
        assertEquals(3f, vertical.top.value)
        assertEquals(4f, vertical.right.value)
        assertEquals(40f, vertical.bottom.value)
        assertEquals(-15f, vertical.left.value)
        val keywords = body.element(2).style.margin
        assertEquals(CssInsets(CssLength(0f), CssLength(0f), CssLength(0f), CssLength(48f)), keywords)
    }

    @Test
    fun 紧凑祖先下的小字段落保留书内行高和缩进且普通正文仍用阅读行高() {
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f)
        fun paragraph(line: String, size: String): CssStyle {
            val css = "section{line-height:$line}div{line-height:150%}p{line-height:130%;text-indent:2em}" +
                ".note{font-size:$size;font-family:BookFace}"
            val text = node("p", EpubText("说明"), attributes = mapOf("class" to "note"))
            val source = chapter(css, node("section", node("div", text)))
            return styleChapter(source, reader).element(0).element(0).element(0).element(0).style
        }
        val small = paragraph("105%", "80%")
        assertEquals(16f, small.fontSize)
        assertEquals(20.8f, assertNotNull(small.lineHeight), .01f)
        assertEquals(32f, small.textIndent)
        assertEquals(listOf("BookFace"), small.fontFamilies)
        assertEquals(28.8f, assertNotNull(paragraph("100%", "90%").lineHeight), .01f)
        assertEquals(25.6f, assertNotNull(paragraph("110%", "80%").lineHeight), .01f)
    }

    @Test
    fun 普通正文覆盖全局字号和行高并保留局部比例与内嵌字体() {
        val css = "body{font-size:97%}div,p{line-height:130%}p{text-indent:2em;text-align:justify}" +
            ".ink{font-family:BookFace;font-weight:200}.small{font-size:80%;line-height:125%}"
        val text = node("p", EpubText("正文"), node("b", EpubText("重点")), attributes = mapOf("class" to "ink"))
        val small = node("p", EpubText("小字"), attributes = mapOf("class" to "small"))
        val source = chapter(css, node("div", text, small))
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f)
        val panel = styleChapter(source, reader).element(0).element(0)
        val first = panel.element(0)
        assertEquals(20f, first.style.fontSize)
        assertEquals(32f, first.style.lineHeight)
        assertEquals(40f, first.style.textIndent)
        assertEquals(listOf("BookFace"), first.style.fontFamilies)
        assertEquals(200, first.style.fontWeight)
        assertEquals(20f, first.element(1).style.fontSize)
        assertEquals(32f, first.element(1).style.lineHeight)
        assertEquals(16f, panel.element(1).style.fontSize, .01f)
        assertEquals(20f, assertNotNull(panel.element(1).style.lineHeight), .01f)
        val raw = styleChapter(source, baseFontSize = 20f).element(0).element(0).element(0)
        assertEquals(25.22f, assertNotNull(raw.style.lineHeight), .01f)
    }

    private fun node(tag: String, vararg children: EpubNode, attributes: Map<String, String> = emptyMap()) =
        EpubElement(tag, attributes, children.toList())

    private fun chapter(
        css: String,
        vararg children: EpubNode,
        bodyAttributes: Map<String, String> = emptyMap(),
    ) = EpubChapter(
        0, "OPS/chapter.xhtml",
        EpubElement("html", emptyMap(), listOf(node("body", *children, attributes = bodyAttributes))),
        listOf(EpubStyleSheet("OPS/css/book.css", css)),
    )

    private fun StyledElement.element(index: Int): StyledElement = children[index] as StyledElement
}
