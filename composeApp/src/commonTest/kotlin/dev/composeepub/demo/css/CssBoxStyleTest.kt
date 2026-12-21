package dev.composeepub.demo.css

import dev.composeepub.demo.epub.withEpubBook
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CssBoxStyleTest {
    @Test
    fun 四边零一写法只关闭零值边并保留其他边的原有样式() = withBody(
        """
        p { border: 3px dashed #123; border-right-width: 2px }
        .up { border-width: 1 1 0 1 }
        .down { border-width: 0 1 1 1 !important; border-top-width: 4px }
        .invalid { border-width: 1 2 0 1 }
        """.trimIndent(),
        "<p class='up'>上</p><p class='down'>下</p><p class='invalid'>普通</p>",
    ) { body ->
        val up = body.element().style.border
        val down = body.element(1).style.border
        val original = body.element(2).style.border
        assertEquals(3f, original.bottom.width)
        assertEquals(2f, original.right.width)
        assertEquals(original.copy(bottom = original.bottom.copy(width = 0f)), up)
        assertEquals(original.copy(top = original.top.copy(width = 0f)), down)
    }

    @Test
    fun borderShorthandsResetComponentsAndInvalidDeclarationsDoNotWin() = withBody(
        """
        p { color: #345; border: 2px dashed red; border-left: solid; border-top-width: 1em;
            border-right-color: rgb(17 34 51 / 50%); border-bottom-style: double !important;
            border: 4px dotted green; border-left: 5% solid blue; border-top-style: 2px; }
        """.trimIndent(),
        "<p>正文</p>",
    ) { body ->
        val border = body.element().style.border
        assertEquals(CssBorderSide(4f, CssBorderStyle.Dotted, 0xFF008000u), border.top)
        assertEquals(border.top, border.left)
        assertEquals(CssBorderStyle.Double, border.bottom.style)
        assertEquals(4f, border.bottom.width)
        assertEquals(8f, border.horizontal)
        assertEquals(8f, border.vertical)
    }

    @Test
    fun logicalBordersCompeteWithPhysicalSidesInSourceOrder() = withBody(
        """
        p { direction: rtl; color: #123; border: .25em solid; border-right-width: 3px;
            border-inline-start: 5px dashed; border-inline-end: thick dotted blue;
            border-block-width: 1px 2px; border-block-style: double solid; }
        """.trimIndent(),
        "<p>右起横排</p>",
    ) { body ->
        val border = body.element().style.border
        assertEquals(CssBorderSide(5f, CssBorderStyle.Dashed, 0xFF112233u), border.right)
        assertEquals(CssBorderSide(5f, CssBorderStyle.Dotted, 0xFF0000FFu), border.left)
        assertEquals(CssBorderSide(1f, CssBorderStyle.Double, 0xFF112233u), border.top)
        assertEquals(CssBorderSide(2f, CssBorderStyle.Solid, 0xFF112233u), border.bottom)
    }

    @Test
    fun verticalLogicalInheritanceUsesTheParentsLogicalSide() = withBody(
        """
        section { writing-mode: vertical-rl; direction: rtl; color: #123;
            border-inline-start: 2em dashed; border-block-start: 4px double blue; }
        p { writing-mode: horizontal-tb; direction: ltr; color: red;
            border-inline-start: inherit; border-block-start: inherit; }
        """.trimIndent(),
        "<section><p>继承逻辑边</p></section>",
    ) { body ->
        val parent = body.element()
        val child = parent.element().style.border
        assertEquals(36f, parent.style.border.bottom.width)
        assertEquals(parent.style.border.bottom, child.left)
        assertEquals(parent.style.border.right, child.top)
        assertEquals(0f, child.right.effectiveWidth)
        assertEquals(0f, child.bottom.effectiveWidth)
    }

    @Test
    fun borderStyleNoneAndHiddenKeepSpecifiedWidthsWithoutTakingSpace() = withBody(
        "p { border-width: 1px 2px 3px 4px; border-style: solid hidden none dashed; border-color: red green blue currentColor; color: #456; }",
        "<p>边框</p>",
    ) { body ->
        val border = body.element().style.border
        assertEquals(2f, border.right.width)
        assertEquals(3f, border.bottom.width)
        assertEquals(0f, border.right.effectiveWidth)
        assertEquals(0f, border.bottom.effectiveWidth)
        assertEquals(4f, border.horizontal)
        assertEquals(1f, border.vertical)
        assertEquals(0xFF445566u, border.left.color)
    }

    @Test
    fun logicalConstraintsAndGlobalKeywordsKeepTheirPhysicalReferences() = withBody(
        """
        section { writing-mode: vertical-rl; min-inline-size: 10em; max-block-size: 80%; box-sizing: border-box; }
        p { writing-mode: horizontal-tb; min-inline-size: inherit; max-block-size: inherit; box-sizing: inherit; }
        span { min-width: unset; max-height: initial; box-sizing: unset; }
        """.trimIndent(),
        "<section><p><span>盒尺寸</span></p></section>",
    ) { body ->
        val parent = body.element()
        val child = parent.element()
        assertEquals(CssLength(180f), parent.style.minHeight)
        assertEquals(CssLength(80f, CssLengthUnit.Percent), parent.style.maxWidth)
        assertEquals(parent.style.minHeight, child.style.minWidth)
        assertEquals(parent.style.maxWidth, child.style.maxHeight)
        assertEquals(CssBoxSizing.BorderBox, child.style.boxSizing)
        assertNull(child.element().style.minWidth)
        assertNull(child.element().style.maxHeight)
        assertEquals(CssBoxSizing.ContentBox, child.element().style.boxSizing)
    }

    @Test
    fun widthResolutionPreservesNegativeMarginsOverflowAndMinimumPriority() = withBody(
        """
        p { padding: 10px; border: 2px solid; margin: 0 -10px; }
        .fixed { width: 200%; }
        .bounds { width: 100px; min-width: 80%; max-width: 50%; box-sizing: border-box; }
        .invalid { min-width: 20px; max-width: 90px; min-width: -1px; max-width: auto; }
        """.trimIndent(),
        "<p>自动</p><p class='fixed'>溢出</p><p class='bounds'>下限优先</p><p class='invalid'>非法声明</p>",
    ) { body ->
        assertEquals(196f, body.element(0).style.resolveBoxWidth(200f))
        assertEquals(400f, body.element(1).style.resolveBoxWidth(200f))
        assertEquals(136f, body.element(2).style.resolveBoxWidth(200f))
        assertEquals(CssLength(20f), body.element(3).style.minWidth)
        assertEquals(CssLength(90f), body.element(3).style.maxWidth)
        assertEquals(90f, body.element(3).style.resolveBoxWidth(200f))
    }

    @Test
    fun heightResolutionUsesActualContainingHeightAndBoxSizing() = withBody(
        "p { height: 50%; padding: 5%; border: 2px solid; box-sizing: border-box; min-height: 10px; max-height: 90%; }",
        "<p>百分比高</p>",
    ) { body ->
        val style = body.element().style
        assertEquals(126f, style.resolveBoxHeight(200f, 50f, containingHeight = 300f))
        assertEquals(76f, style.resolveBoxHeight(200f, 50f))
        assertEquals(0f, style.resolveBoxHeight(200f, 50f, containingHeight = 0f))
    }

    @Test
    fun breakInsideAliasesShareCascadeAndDoNotInheritImplicitly() = withBody(
        """
        section { break-inside: avoid; }
        p { page-break-inside: auto; break-inside: avoid-page; }
        .reset { break-inside: initial; }
        .inherit { break-inside: inherit; }
        .columns { break-inside: avoid-column; }
        """.trimIndent(),
        "<section><p>成组<span>不继承</span></p><p class='reset'>重置</p><div class='inherit'>继承</div><p class='columns'>列值</p></section>",
    ) { body ->
        val section = body.element()
        assertTrue(section.style.breakInsideAvoid)
        assertTrue(section.element(0).style.breakInsideAvoid)
        assertFalse(section.element(0).element().style.breakInsideAvoid)
        assertFalse(section.element(1).style.breakInsideAvoid)
        assertTrue(section.element(2).style.breakInsideAvoid)
        assertFalse(section.element(3).style.breakInsideAvoid)
    }

    private fun StyledElement.element(index: Int = 0): StyledElement = children.filterIsInstance<StyledElement>()[index]

    private fun withBody(css: String, html: String, check: (StyledElement) -> Unit) {
        val entries = mapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf' media-type='application/oebps-package+xml'/></rootfiles></container>",
            "OPS/book.opf" to "<package><manifest><item id='chapter' href='book.xhtml' media-type='application/xhtml+xml'/></manifest><spine><itemref idref='chapter'/></spine></package>",
            "OPS/book.xhtml" to "<html xmlns='http://www.w3.org/1999/xhtml'><head><link rel='stylesheet' href='style.css'/></head><body>$html</body></html>",
            "OPS/style.css" to css,
        ).mapValues { (_, text) -> text.encodeToByteArray() }
        withEpubBook(entries) { book ->
            val styled = prepareChapterStyles(book.loadChapter(0), loadResource = book::readResource)
            check(styled.root.children.filterIsInstance<StyledElement>().single { it.tag == "body" })
        }
    }
}
