package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class StyleChapterTest {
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
            """.trimIndent(),
            EpubElement("p", emptyMap(), listOf(EpubText("正文"))),
        )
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
        assertEquals(28.8f, resized.element(0).element(0).style.fontSize, 0.001f)
        assertEquals(36f, resized.element(0).element(1).style.lineHeight)
        assertEquals(defaults, styleChapter(chapter))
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
        assertEquals(CssTextAlign.Justify, paragraph.style.textAlign)
        assertEquals(28.8f, assertNotNull(paragraph.style.lineHeight), 0.001f)
        assertEquals(22.5f, paragraph.element(1).style.fontSize)
        assertEquals(listOf("书内字体", "sans-serif"), paragraph.element(1).style.fontFamilies)
        assertEquals(CssTextAlign.Left, body.element(3).element(0).style.textAlign)
        val poem = body.element(4).element(0).style
        assertEquals(CssTextAlign.Start, poem.textAlign)
        assertEquals(19.8f, assertNotNull(poem.lineHeight), 0.001f)
        assertEquals(CssTextAlign.Start, styleChapter(chapter).element(0).element(2).style.textAlign)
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

    private fun chapter(css: String, vararg children: EpubNode) = EpubChapter(
        0, "OPS/chapter.xhtml",
        EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), children.toList()))),
        listOf(EpubStyleSheet("OPS/css/book.css", css)),
    )

    private fun StyledElement.element(index: Int): StyledElement = children[index] as StyledElement
}
