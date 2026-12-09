package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

class CssTextSpacingTrimTest {
    @Test
    fun `默认值与normal采用冻结trimAdjacent而space-all才关闭`() {
        assertEquals(CssTextSpacingTrim.TrimAdjacent, styled("").getValue("target").textSpacingTrim)
        assertEquals(CssTextSpacingTrim.TrimAdjacent,
            styled("body{text-spacing-trim:normal}").getValue("target").textSpacingTrim)
        assertEquals(CssTextSpacingTrim.TrimAdjacent,
            styled("body{text-spacing-trim:auto}").getValue("target").textSpacingTrim)
        assertEquals(CssTextSpacingTrim.TrimAdjacent,
            styled("body{text-spacing-trim:trim-adjacent}").getValue("target").textSpacingTrim)
        assertEquals(CssTextSpacingTrim.Normal,
            styled("body{text-spacing-trim:space-all}").getValue("target").textSpacingTrim)
    }

    @Test
    fun `六种冻结模式解析且保留独立typed值`() {
        val cases = mapOf(
            "normal" to CssTextSpacingTrim.TrimAdjacent,
            "trim-adjacent" to CssTextSpacingTrim.TrimAdjacent,
            "trim-start" to CssTextSpacingTrim.TrimStart,
            "trim-both" to CssTextSpacingTrim.TrimBoth,
            "space-first" to CssTextSpacingTrim.SpaceFirst,
            "trim-all" to CssTextSpacingTrim.TrimAll,
            "space-all" to CssTextSpacingTrim.Normal,
        )
        for ((value, expected) in cases) {
            assertEquals(expected, styled("body{text-spacing-trim:$value}").getValue("target").textSpacingTrim, value)
        }
        assertEquals(CssTextSpacingTrim.TrimBoth,
            styled("body{text-spacing-trim: TRIM-BOTH }").getValue("target").textSpacingTrim)
    }

    @Test
    fun `继承initial与unset按冻结计算且非法高优先级winner回父`() {
        val inherited = styled("body{text-spacing-trim:trim-both}")
        for (id in listOf("target", "child", "grandchild")) {
            assertEquals(CssTextSpacingTrim.TrimBoth, inherited.getValue(id).textSpacingTrim, id)
        }
        assertEquals(CssTextSpacingTrim.TrimBoth,
            styled("body{text-spacing-trim:trim-both}p{text-spacing-trim:trim-start}" +
                "#target{text-spacing-trim:invalid}").getValue("target").textSpacingTrim)
        assertEquals(CssTextSpacingTrim.TrimAdjacent,
            styled("body{text-spacing-trim:trim-both}#target{text-spacing-trim:initial}")
                .getValue("target").textSpacingTrim)
        assertEquals(CssTextSpacingTrim.TrimBoth,
            styled("body{text-spacing-trim:trim-both}#target{text-spacing-trim:unset}")
                .getValue("target").textSpacingTrim)
        assertEquals(CssTextSpacingTrim.TrimBoth,
            styled("body{text-spacing-trim:trim-both}#target{text-spacing-trim:inherit}")
                .getValue("target").textSpacingTrim)
        assertEquals(CssTextSpacingTrim.TrimBoth,
            styled("body{text-spacing-trim:trim-both}#target{text-spacing-trim:revert}")
                .getValue("target").textSpacingTrim)
        assertEquals(CssTextSpacingTrim.TrimAdjacent,
            styled("#target{text-spacing-trim:initial}").getValue("target").textSpacingTrim)
    }

    @Test
    fun `变量替换有效值生效而缺失变量沿unset继承`() {
        val valid = styled("body{text-spacing-trim:trim-both}#target{--trim:trim-all;text-spacing-trim:var(--trim)}")
        assertEquals(CssTextSpacingTrim.TrimAll, valid.getValue("target").textSpacingTrim)
        val missing = styled("body{text-spacing-trim:trim-both}#target{text-spacing-trim:var(--missing)}")
        assertEquals(CssTextSpacingTrim.TrimBoth, missing.getValue("target").textSpacingTrim)
    }

    @Test
    fun `标点挤压按冻结Dart空白裁切属性值与全局关键字`() {
        val unusualWhitespace = "\u0085"
        assertEquals(CssTextSpacingTrim.TrimStart,
            styled("#target{text-spacing-trim:${unusualWhitespace}trim-start${unusualWhitespace}}")
                .getValue("target").textSpacingTrim)
        assertEquals(CssTextSpacingTrim.TrimAdjacent,
            styled("body{text-spacing-trim:trim-both}#target{text-spacing-trim:${unusualWhitespace}initial${unusualWhitespace}}")
                .getValue("target").textSpacingTrim)
    }

    private fun styled(css: String): Map<String, CssStyle> {
        val grandchild = EpubElement("strong", mapOf("id" to "grandchild"), listOf(EpubText("中。")))
        val child = EpubElement("span", mapOf("id" to "child"), listOf(grandchild))
        val paragraph = EpubElement("p", mapOf("id" to "target"), listOf(child))
        val body = EpubElement("body", mapOf("id" to "body"), listOf(paragraph))
        val html = EpubElement("html", mapOf("id" to "root"), listOf(body))
        val chapter = EpubChapter(0, "OPS/text.xhtml", html, listOf(EpubStyleSheet("OPS/text.xhtml", css)))
        return buildMap {
            fun collect(element: StyledElement) {
                element.attributes["id"]?.let { put(it, element.style) }
                element.children.filterIsInstance<StyledElement>().forEach(::collect)
            }
            collect(styleChapter(chapter))
        }
    }
}
