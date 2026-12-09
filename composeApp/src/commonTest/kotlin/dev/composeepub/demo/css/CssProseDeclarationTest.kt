package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CssProseDeclarationTest {
    @Test
    fun `手工样式不带级联来源而正式缺省节点记录继承`() {
        val manual = CssStyle()
        assertFalse(manual.hasDeclaredTextAlign)
        assertFalse(manual.hasDeclaredTextSpacingTrim)
        assertFalse(manual.inheritsTextAlign)
        assertFalse(manual.inheritsTextSpacingTrim)
        assertTrue(manual.allowProseJustify)
        assertNull(manual.authoredProseCompact)
        for ((id, style) in styled("")) {
            assertFalse(style.hasDeclaredTextAlign, id)
            assertFalse(style.hasDeclaredTextSpacingTrim, id)
            assertTrue(style.inheritsTextAlign, id)
            assertTrue(style.inheritsTextSpacingTrim, id)
        }
    }

    @Test
    fun `声明来源沿父链累计且initial不会抹除祖先来源`() {
        val styles = styled("body{text-align:right}#target{text-align:initial;text-spacing-trim:trim-both}" +
            "#child{color:red}#grandchild{text-spacing-trim:initial}")
        assertFalse(styles.getValue("root").hasDeclaredTextAlign)
        assertTrue(styles.getValue("body").hasDeclaredTextAlign)
        assertFalse(styles.getValue("body").hasDeclaredTextSpacingTrim)
        for (id in listOf("target", "child", "grandchild")) {
            val style = styles.getValue(id)
            assertTrue(style.hasDeclaredTextAlign, id)
            assertTrue(style.hasDeclaredTextSpacingTrim, id)
            assertEquals(CssTextAlign.Start, style.textAlign, id)
        }
        assertFalse(styles.getValue("target").inheritsTextAlign)
        assertTrue(styles.getValue("child").inheritsTextAlign)
        assertTrue(styles.getValue("child").inheritsTextSpacingTrim)
        assertFalse(styles.getValue("grandchild").inheritsTextSpacingTrim)
        assertEquals(CssTextSpacingTrim.TrimAdjacent, styles.getValue("grandchild").textSpacingTrim)
    }

    @Test
    fun `显式inherit和unset有作者来源且需要重新继承`() {
        for (value in listOf("inherit", "unset")) {
            val standalone = styled("#target{text-align:$value;text-spacing-trim:$value}").getValue("target")
            assertTrue(standalone.hasDeclaredTextAlign, value)
            assertTrue(standalone.hasDeclaredTextSpacingTrim, value)
            assertTrue(standalone.inheritsTextAlign, value)
            assertTrue(standalone.inheritsTextSpacingTrim, value)
            val inherited = styled("body{text-align:right;text-spacing-trim:trim-both}" +
                "#target{text-align:$value;text-spacing-trim:$value}").getValue("target")
            assertEquals(CssTextAlign.Right, inherited.textAlign, value)
            assertEquals(CssTextSpacingTrim.TrimBoth, inherited.textSpacingTrim, value)
        }
    }

    @Test
    fun `initial和有效typed值阻止重新继承但保留本地声明来源`() {
        for ((value, align, trim) in listOf(
            Triple("initial", CssTextAlign.Start, CssTextSpacingTrim.TrimAdjacent),
            Triple("center", CssTextAlign.Center, CssTextSpacingTrim.TrimStart),
        )) {
            val trimValue = if (value == "initial") value else "trim-start"
            val style = styled("body{text-align:right;text-spacing-trim:trim-both}" +
                "#target{text-align:$value;text-spacing-trim:$trimValue}").getValue("target")
            assertEquals(align, style.textAlign, value)
            assertEquals(trim, style.textSpacingTrim, value)
            assertTrue(style.hasDeclaredTextAlign, value)
            assertTrue(style.hasDeclaredTextSpacingTrim, value)
            assertFalse(style.inheritsTextAlign, value)
            assertFalse(style.inheritsTextSpacingTrim, value)
        }
    }

    @Test
    fun `直接非法对齐与revert丢弃而非法trim仍是继承赢家`() {
        for (value in listOf("invalid", "revert", "revert-layer")) {
            val ignored = styled("#target{text-align:$value !important}").getValue("target")
            assertFalse(ignored.hasDeclaredTextAlign, value)
            assertTrue(ignored.inheritsTextAlign, value)
            val retained = styled("body{text-align:right;text-spacing-trim:trim-both}" +
                "p{text-align:center;text-spacing-trim:trim-start}" +
                "#target{text-align:$value !important;text-spacing-trim:$value !important}").getValue("target")
            assertEquals(CssTextAlign.Center, retained.textAlign, value)
            assertFalse(retained.inheritsTextAlign, value)
            assertEquals(CssTextSpacingTrim.TrimBoth, retained.textSpacingTrim, value)
            assertTrue(retained.hasDeclaredTextSpacingTrim, value)
            assertTrue(retained.inheritsTextSpacingTrim, value)
            val invalidTrim = styled("#target{text-spacing-trim:$value}").getValue("target")
            assertTrue(invalidTrim.hasDeclaredTextSpacingTrim, value)
            assertTrue(invalidTrim.inheritsTextSpacingTrim, value)
        }
    }

    @Test
    fun `变量失败保留作者赢家并按unset继承而不恢复旧对齐`() {
        for (variables in listOf("", "--choice:invalid;", "--choice:revert;")) {
            val styles = styled("body{text-align:right;text-spacing-trim:trim-both}" +
                "#target{$variables text-align:center;text-align:var(--choice);" +
                "text-spacing-trim:trim-start;text-spacing-trim:var(--choice)}")
            val target = styles.getValue("target")
            assertEquals(CssTextAlign.Right, target.textAlign, variables)
            assertEquals(CssTextSpacingTrim.TrimBoth, target.textSpacingTrim, variables)
            assertTrue(target.hasDeclaredTextAlign, variables)
            assertTrue(target.hasDeclaredTextSpacingTrim, variables)
            assertTrue(target.inheritsTextAlign, variables)
            assertTrue(target.inheritsTextSpacingTrim, variables)
        }
        val valid = styled("#target{--align:center;--trim:trim-all;" +
            "text-align:var(--align);text-spacing-trim:var(--trim)}").getValue("target")
        assertEquals(CssTextAlign.Center, valid.textAlign)
        assertEquals(CssTextSpacingTrim.TrimAll, valid.textSpacingTrim)
        assertFalse(valid.inheritsTextAlign)
        assertFalse(valid.inheritsTextSpacingTrim)
    }

    @Test
    fun `对齐原值按冻结Dart空白裁切后记录作者来源`() {
        for (whitespace in listOf("\u0085", "\ufeff")) {
            val centered = styled("#target{text-align:${whitespace}CeNtEr${whitespace}}")
                .getValue("target")
            assertEquals(CssTextAlign.Center, centered.textAlign)
            assertTrue(centered.hasDeclaredTextAlign)
            assertFalse(centered.inheritsTextAlign)
            val initial = styled("body{text-align:right}#target{text-align:${whitespace}initial${whitespace}}")
                .getValue("target")
            assertEquals(CssTextAlign.Start, initial.textAlign)
            assertTrue(initial.hasDeclaredTextAlign)
            assertFalse(initial.inheritsTextAlign)
        }
    }

    @Test
    fun `UA与展示提示不计正文声明来源而作者和行内赢家计入`() {
        val declarations = "text-align:center;text-spacing-trim:trim-both"
        for (origin in CssOrigin.entries) {
            val cascade = CssCascade()
            cascade.add(parseCssDeclarations(declarations), origin)
            val style = CssStyleComputer(cascade, ComputedCss(CssStyle(), null), null, DEFAULT_FONT_SIZE)
                .compute().style
            val authored = origin == CssOrigin.Author || origin == CssOrigin.Inline
            assertEquals(authored, style.hasDeclaredTextAlign, origin.name)
            assertEquals(authored, style.hasDeclaredTextSpacingTrim, origin.name)
            assertFalse(style.inheritsTextAlign, origin.name)
            assertFalse(style.inheritsTextSpacingTrim, origin.name)
        }
        val cascade = CssCascade()
        cascade.add(parseCssDeclarations(declarations), CssOrigin.Author)
        cascade.add(parseCssDeclarations("text-align:left !important;text-spacing-trim:space-all !important"),
            CssOrigin.UserAgent)
        val ua = CssStyleComputer(cascade, ComputedCss(CssStyle(), null), null, DEFAULT_FONT_SIZE).compute().style
        assertFalse(ua.hasDeclaredTextAlign)
        assertFalse(ua.hasDeclaredTextSpacingTrim)
        assertEquals(CssTextAlign.Left, ua.textAlign)
        assertEquals(CssTextSpacingTrim.Normal, ua.textSpacingTrim)
        val hint = styled("", mapOf("align" to "center")).getValue("target")
        assertEquals(CssTextAlign.Center, hint.textAlign)
        assertFalse(hint.hasDeclaredTextAlign)
        assertFalse(hint.hasDeclaredTextSpacingTrim)
        val inherited = styled("", mapOf("align" to "center")).getValue("grandchild")
        assertEquals(CssTextAlign.Center, inherited.textAlign)
        assertFalse(inherited.hasDeclaredTextAlign)
        val author = styled("body{text-align:left}", mapOf("align" to "center")).getValue("target")
        assertEquals(CssTextAlign.Center, author.textAlign)
        assertTrue(author.hasDeclaredTextAlign)
    }

    private fun styled(css: String, attributes: Map<String, String> = emptyMap()): Map<String, CssStyle> {
        val grandchild = EpubElement("strong", mapOf("id" to "grandchild"), listOf(EpubText("正文。")))
        val child = EpubElement("span", mapOf("id" to "child"), listOf(grandchild))
        val paragraph = EpubElement("p", attributes + ("id" to "target"), listOf(child))
        val body = EpubElement("body", mapOf("id" to "body"), listOf(paragraph))
        val root = EpubElement("html", mapOf("id" to "root"), listOf(body))
        val path = "OPS/prose.xhtml"
        val chapter = EpubChapter(0, path, root, listOf(EpubStyleSheet(path, css)))
        return buildMap {
            fun collect(element: StyledElement) {
                element.attributes["id"]?.let { put(it, element.style) }
                element.children.filterIsInstance<StyledElement>().forEach(::collect)
            }
            collect(styleChapter(chapter))
        }
    }
}
