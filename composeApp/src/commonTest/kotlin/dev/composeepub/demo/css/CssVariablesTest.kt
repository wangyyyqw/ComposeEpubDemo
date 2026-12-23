package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CssVariablesTest {
    @Test
    fun 变量展开后按当前字号计算默认定位并允许作者回退() {
        for (override in listOf("", "object-position: revert", "object-position: var(--other)")) {
            val cascade = CssCascade()
            cascade.add(parseCssDeclarations("object-position: var(--pos)"), CssOrigin.UserAgent)
            cascade.add(parseCssDeclarations("font-size: 20px; --pos: 2em 1em; --other: 1em 2em; $override"), CssOrigin.Author)
            val position = CssStyleComputer(cascade, ComputedCss(CssStyle(), null), null, 16f).compute().style.objectPosition
            val expected = if ("--other" in override) 20f to 40f else 40f to 20f
            assertEquals(expected, position.x.resolve(100f) to position.y.resolve(100f), override)
        }
    }

    @Test
    fun `自定义属性按大小写和重要性级联并在父节点完成求值后继承`() {
        val child = EpubElement("p", mapOf("id" to "entry", "class" to "entry", "style" to "--Tone: yellow"), listOf(
            EpubElement("span", emptyMap(), listOf(EpubText("原文"))),
        ))
        val source = chapter("""
            body { --Tone: #112233; --tone: #008000; --alias: var(--Tone); }
            p { --Tone: red !important; color: var(--Tone); background-color: var(--tone); }
            .entry { --Tone: purple !important; }
            #entry { --Tone: blue !important; }
            span { --Tone: inherit; color: var(--alias); }
        """.trimIndent(), child)
        val paragraph = styleChapter(source).element(0).element(0)
        assertEquals(0xFF0000FFu, paragraph.style.color)
        assertEquals(0xFF008000u, paragraph.style.backgroundColor)
        assertEquals(0xFF112233u, paragraph.element(0).style.color)
        val inline = chapter(source.styleSheets.single().text, child.copy(
            attributes = child.attributes + ("style" to "--Tone: yellow !important; --tone: initial"),
        ))
        val winner = styleChapter(inline).element(0).element(0).style
        assertEquals(0xFFFFFF00u, winner.color)
        assertNull(winner.backgroundColor)
    }

    @Test
    fun `嵌套引用循环和无效定义通过回退求值`() {
        val result = compute("""
            --accent: #00ff00; --alias: var(--accent);
            --a: var(--b); --b: var(--a); --bad: prefix var(--missing);
            color: var(--missing, var(--alias));
            background-color: var(--a, rgb(0, 0, 255));
            border-color: var(--bad, #123456);
        """.trimIndent())
        assertEquals(0xFF00FF00u, result.style.color)
        assertEquals(0xFF0000FFu, result.style.backgroundColor)
        assertEquals(0xFF123456u, result.style.border.left.color)
        assertFalse(result.customProperties.containsKey("--a"))
        assertFalse(result.customProperties.containsKey("--b"))
        assertFalse(result.customProperties.containsKey("--bad"))
    }

    @Test
    fun `合法空值和空回退不启用后备值且保持继承`() {
        val parent = compute("--empty: ; --alias: var(--empty); color: green;")
        assertEquals("", parent.customProperties["--empty"])
        assertEquals("", parent.customProperties["--alias"])
        val result = compute("color: blue; color: var(--empty, red); background-color: var(--missing,);", parent)
        assertEquals(0xFF008000u, result.style.color)
        assertNull(result.style.backgroundColor)
        assertEquals("", result.customProperties["--alias"])
        assertEquals(0xFFFF0000u, compute("--empty: initial; color: var(--empty, red)", parent).style.color)
        assertEquals("", compute("--empty: unset; --alias: inherit", parent).customProperties["--alias"])
    }

    @Test
    fun `替换失败或替换后非法的赢家重置属性并覆盖所有简写分量`() {
        val parent = compute("color: green; font-size: 24px; font-weight: 700")
        val result = compute("""
            --bad: not-a-color; --size: invalid;
            color: blue; color: var(--bad);
            font-size: 30px; font-size: var(--size);
            background-color: red; background-color: var(--missing);
            margin: 9px; margin: var(--missing);
            padding: 8px; padding: var(--size);
            box-decoration-break: clone; box-decoration-break: var(--missing);
        """.trimIndent(), parent).style
        assertEquals(0xFF008000u, result.color)
        assertEquals(24f, result.fontSize)
        assertEquals(700, result.fontWeight)
        assertNull(result.backgroundColor)
        assertEquals(CssInsets(), result.margin)
        assertEquals(CssInsets(), result.padding)
        assertEquals(CssBoxDecorationBreak.Other, result.boxDecorationBreak)
        assertEquals(0xFF0000FFu, compute("color:blue; color:;").style.color)
    }

    @Test
    fun `替换后展开简写并保留长属性和逻辑属性的优先级`() {
        val result = compute("""
            --space: 2px 4px; --font: italic 700 24px/1.5 serif;
            --flow: column wrap; --flex: 2 3 40px;
            font: var(--font); margin: var(--space); margin-inline-start: 7px !important;
            flex-flow: var(--flow); flex: var(--flex); gap: var(--space);
        """.trimIndent()).style
        assertEquals(24f, result.fontSize)
        assertEquals(36f, result.lineHeight)
        assertEquals(700, result.fontWeight)
        assertEquals(true, result.italic)
        assertEquals(listOf("serif"), result.fontFamilies)
        assertEquals(CssInsets(CssLength(2f), CssLength(4f), CssLength(2f), CssLength(7f)), result.margin)
        assertEquals(CssFlexDirection.Column, result.flexDirection)
        assertEquals(CssFlexWrap.Wrap, result.flexWrap)
        assertEquals(2f, result.flexGrow)
        assertEquals(3f, result.flexShrink)
        assertEquals(CssLength(40f), result.flexBasis)
        assertEquals(2f, result.rowGap)
        assertEquals(4f, result.columnGap)
    }

    @Test
    fun `导入的纯变量规则生效且生成内容不改写原文路径`() {
        val source = chapter("""
            @import '../theme/vars.css';
            @media print { body { --label: '印刷'; } }
            p { color: var(--ink); }
            p::before { --label: '前'; content: var(--label) attr(data-label); }
            p::after { content: var(--label) '后'; background-image: var(--image); }
        """.trimIndent(), EpubElement("p", mapOf("data-label" to "📖"), listOf(EpubText("前😀后"))))
        val original = source.root
        val prepared = prepareChapterStyles(source, readerStyle = CssReaderStyle(fontSize = 22f)) { path ->
            assertEquals("OPS/theme/vars.css", path)
            "body { --ink:#123456; --label:'尾'; --image:url('../images/paper.png'); }".encodeToByteArray()
        }
        val paragraph = prepared.root.element(0).element(0)
        assertEquals(0xFF123456u, paragraph.style.color)
        val before = paragraph.element(0)
        val after = paragraph.element(2)
        assertEquals(listOf(StyledText("前📖")), before.children)
        assertEquals(listOf(StyledText("尾后")), after.children)
        assertEquals("../images/paper.png", after.style.backgroundImageUrl)
        assertEquals(StyledElementSource.Before, before.source)
        assertEquals(StyledElementSource.After, after.source)
        assertNull(before.sourcePath)
        assertNull(after.sourcePath)
        assertEquals(StyledText("前😀后", listOf(0, 0, 0)), paragraph.children[1])
        assertSame(original, source.root)
    }

    @Test
    fun `引号和转义里的变量字样保持字面含义且扫描可取消`() {
        val variables = mutableMapOf("--literal" to "var(--missing)")
        resolveCustomProperties(variables, mutableMapOf("--literal" to 0)) {}
        assertNull(substituteCssVariables("var(--literal)", {}, variables::get))
        assertEquals("'var(--missing)'", substituteCssVariables("'var(--missing)'", {}, variables::get))
        assertEquals("xvar(--missing) \\var(--missing)", substituteCssVariables(
            "xvar(--missing) \\var(--missing)", {}, variables::get,
        ))
        val text = "'" + "x".repeat(32768) + "'"
        fun expandLong(check: () -> Unit): String? {
            val values = mutableMapOf("--long" to "var(--missing,$text)")
            resolveCustomProperties(values, mutableMapOf("--long" to 0), check)
            return substituteCssVariables("var(--long)", check, values::get)
        }
        val failure = IllegalStateException("变量扫描取消")
        var checks = 0
        assertSame(failure, assertFails {
            expandLong { if (++checks == 200) throw failure }
        })
        assertEquals(200, checks)
        assertEquals(text, expandLong {})
    }

    @Test
    fun 局部变量只展开自身引用且不重新扫描继承值() {
        val parent = compute("--old:#123;--gone:#345;--alias:var(--old);--long:" + "x".repeat(32768))
        val cascade = CssCascade()
        cascade.add(parseCssDeclarations("""
            --alias:inherit;--gone:var(--missing);--next:var(--later);--later:var(--old);--old:#abc;
            --a:var(--b,red);--b:var(--a,blue);--d:var(--a,#369);--c:var(--old,var(--c))
        """.trimIndent()), CssOrigin.Author)
        var checks = 0
        val child = cascade.resolveVariables(parent.customProperties) { checks++ }
        assertEquals("#123", child["--alias"])
        assertNull(child["--gone"])
        assertEquals("#abc", child["--next"])
        assertNull(child["--a"])
        assertNull(child["--b"])
        assertEquals("#369", child["--d"])
        assertEquals("#abc", child["--c"])
        assertEquals("#345", parent.customProperties["--gone"])
        assertSame(parent.customProperties["--long"], child["--long"])
        assertTrue(checks < child.getValue("--long").length)
    }

    @Test
    fun 单个本地变量不能通过引用自身获取父级同名值() {
        val parent = compute("--tone:red;--fallback:green")
        val child = compute("--tone:var(--tone, blue);color:var(--tone,var(--fallback))", parent)
        assertEquals(0xff008000u, child.style.color)
        assertNull(child.customProperties["--tone"])
        assertEquals("red", parent.customProperties["--tone"])
    }

    @Test
    fun 重复引用超过展开长度时只让相关变量失效并应用回退() {
        val css = buildString {
            append("--v0:x;")
            for (i in 1..21) append("--v$i:var(--v${i - 1})var(--v${i - 1});")
            append("color:var(--v21,green);padding:4px;")
        }
        val result = compute(css)
        assertEquals(1024 * 1024, result.customProperties.getValue("--v20").length)
        assertNull(result.customProperties["--v21"])
        assertEquals(0xff008000u, result.style.color)
        assertEquals(4f, result.style.padding.left.value)
        val variables = result.customProperties
        assertNull(substituteCssVariables("!var(--v20)", {}, variables::get))
        assertNull(substituteCssVariables("var(--v20)!", {}, variables::get))
    }

    @Test
    fun 过深的局部引用链和嵌套回退不影响同级声明() {
        val css = buildString {
            for (i in 0 until 160) append("--v$i:var(--v${i + 1});")
            append("--v160:red; color:var(--v0,green);")
            append("--nested:" + "var(--missing,".repeat(160) + "1px" + ")".repeat(160) + ";")
            append("padding:var(--nested,6px);")
        }
        val result = compute(css)
        assertEquals(0xff008000u, result.style.color)
        assertEquals(6f, result.style.padding.top.value)
        assertEquals("red", result.customProperties["--v160"])
    }

    private fun compute(source: String, parent: ComputedCss = ComputedCss(CssStyle(), null)): ComputedCss {
        val cascade = CssCascade()
        cascade.add(parseCssDeclarations(source), CssOrigin.Author)
        return CssStyleComputer(cascade, parent, null, 16f).compute()
    }

    private fun chapter(css: String, child: EpubElement) = EpubChapter(
        0, "OPS/text/chapter.xhtml",
        EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(child)))),
        listOf(EpubStyleSheet("OPS/css/book.css", css)),
    )

    private fun StyledElement.element(index: Int): StyledElement = children[index] as StyledElement
}
