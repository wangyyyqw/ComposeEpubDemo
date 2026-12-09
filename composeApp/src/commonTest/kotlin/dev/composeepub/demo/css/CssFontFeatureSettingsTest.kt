package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

class CssFontFeatureSettingsTest {
    @Test
    fun `特性标签保留大小写同名后值覆盖并按标签排序`() {
        assertEquals(
            listOf(CssFontFeatureSetting("LIGA", 16L), CssFontFeatureSetting("kern", 1L),
                CssFontFeatureSetting("liga", 1L), CssFontFeatureSetting("ss01", 2L)),
            features("\"liga\" off, 'ss01' +2, \"kern\" ON, \"LIGA\"0X10, \"liga\" on"),
        )
        assertEquals(listOf(CssFontFeatureSetting("  ,a", 1L)), features("\"  ,a\""))
        assertEquals(listOf(CssFontFeatureSetting("a\\bc", 1L)), features("\"a\\bc\""))
        assertEquals(listOf(CssFontFeatureSetting("liga", 2L)), features("\u0085\"liga\"\u00a0+2\ufeff"))
    }

    @Test
    fun `空组不闭引号非四字ASCII及字符串转义不产生有效标签`() {
        val values = listOf(
            "\"liga\",", ",\"liga\"", "\"liga\",,\"kern\"", "\"liga", "liga 1",
            "\"\"", "\"bad\" 1", "\"abcde\"", "\"éabc\"", "\"ab\u007fc\"",
            "\"ab\\\"c\"", "\"\\6c iga\"", "\"liga\" on off", "\"liga\" 1, \"bad\" 1",
        )
        for (value in values) {
            assertEquals(listOf(CssFontFeatureSetting("kern", 0L)), features(value), value)
        }
    }

    @Test
    fun `数值按冻结Dart原生六十四位十进制及十六进制解析`() {
        val values = mapOf(
            "+2" to 2L, "-1" to -1L, "0002" to 2L, "2147483648" to 2147483648L,
            "+0X10" to 16L, "-0x10" to -16L,
            "9223372036854775807" to Long.MAX_VALUE, "-9223372036854775808" to Long.MIN_VALUE,
            "0x7fffffffffffffff" to Long.MAX_VALUE, "0x8000000000000000" to Long.MIN_VALUE,
            "0xffffffffffffffff" to -1L, "+0xffffffffffffffff" to -1L,
            "-0x8000000000000000" to Long.MIN_VALUE,
        )
        for ((number, expected) in values) {
            assertEquals(listOf(CssFontFeatureSetting("liga", expected)), features("\"liga\"$number"), number)
        }
    }

    @Test
    fun `整数溢出小数指数非ASCII数字和非冻结基数均回父值`() {
        val values = listOf(
            "9223372036854775808", "-9223372036854775809", "0x10000000000000000",
            "-0xffffffffffffffff", "-0x8000000000000001", "1.0", "1e2", "1_000",
            "１２", "++1", "+ 1", "0x", "0b11", "+",
        )
        for (number in values) {
            assertEquals(listOf(CssFontFeatureSetting("kern", 0L)), features("\"liga\" $number"), number)
        }
    }

    @Test
    fun `隐式继承类型化列表但隔代显式inherit只读直接父原始值`() {
        val css = "body{font-feature-settings:\"kern\" off}"
        val implicit = styled(css)
        for (id in listOf("target", "child", "grandchild")) {
            assertEquals(listOf(CssFontFeatureSetting("kern", 0L)), implicit.getValue(id).fontFeatureSettings, id)
        }
        val explicit = styled("$css#child{font-feature-settings:inherit}")
        assertEquals(listOf(CssFontFeatureSetting("kern", 0L)), explicit.getValue("target").fontFeatureSettings)
        assertEquals(emptyList(), explicit.getValue("child").fontFeatureSettings)
        assertEquals(emptyList(), explicit.getValue("grandchild").fontFeatureSettings)

        val direct = styled("$css#target,#child,#grandchild{font-feature-settings:inherit}")
        for (id in listOf("target", "child", "grandchild")) {
            assertEquals(listOf(CssFontFeatureSetting("kern", 0L)), direct.getValue(id).fontFeatureSettings, id)
        }
    }

    @Test
    fun `normal初始unset清空而非法及revert赢家回父且保留后代继承行为`() {
        for (value in listOf("normal", "initial", "unset", "inherit", "invalid", "revert")) {
            val expected = if (value in listOf("normal", "initial", "unset")) emptyList()
                else listOf(CssFontFeatureSetting("kern", 0L))
            val styles = styled("body{font-feature-settings:\"kern\" off}" +
                "p{font-feature-settings:\"liga\"}#target{font-feature-settings:$value}" +
                "#child,#grandchild{font-feature-settings:inherit}")
            for (id in listOf("target", "child", "grandchild")) {
                assertEquals(expected, styles.getValue(id).fontFeatureSettings, "$value/$id")
            }
        }
        for (value in listOf("inherit", "initial", "unset", "revert")) {
            assertEquals(emptyList(), styled("html{font-feature-settings:$value}").getValue("root").fontFeatureSettings, value)
        }
    }

    @Test
    fun `连字模式继承初始重置及非法高优先级赢家与冻结一致`() {
        for (value in listOf("normal", "common-ligatures", "none", "no-common-ligatures", "inherit", "unset", "initial", "invalid", "revert")) {
            val expected = if (value in listOf("normal", "common-ligatures", "initial")) CssFontVariantLigatures.Normal
                else CssFontVariantLigatures.None
            val styles = styled("body{font-variant-ligatures:none}p{font-variant-ligatures:normal}" +
                "#target{font-variant-ligatures:$value}")
            assertEquals(expected, styles.getValue("target").fontVariantLigatures, value)
            assertEquals(expected, styles.getValue("child").fontVariantLigatures, value)
        }
        assertEquals(CssFontVariantLigatures.Normal, styled("").getValue("target").fontVariantLigatures)
        assertEquals(CssFontVariantLigatures.None,
            styled("body{font-variant-ligatures:NO-COMMON-LIGATURES}").getValue("target").fontVariantLigatures)
        assertEquals(CssFontVariantLigatures.Normal,
            styled("body{font-variant-ligatures:none}", "font-variant-ligatures:\u0085initial\ufeff")
                .getValue("target").fontVariantLigatures)
        assertEquals(listOf(CssFontFeatureSetting("kern", 0L)),
            styled("body{font-feature-settings:\"kern\" off}p{font-feature-settings:\"liga\"!important}" +
                "#target{font-feature-settings:invalid!important}").getValue("target").fontFeatureSettings)
    }

    @Test
    fun `font简写不重置本地或父级特性列表及连字模式`() {
        for (font in listOf("normal 16px serif", "initial", "unset", "inherit")) {
            val local = styled("#target{font-feature-settings:\"ss01\" 2;font-variant-ligatures:none;font:$font}")
            assertEquals(listOf(CssFontFeatureSetting("ss01", 2L)), local.getValue("target").fontFeatureSettings, font)
            assertEquals(CssFontVariantLigatures.None, local.getValue("target").fontVariantLigatures, font)
        }
        val inherited = styled("body{font-feature-settings:\"kern\" off;font-variant-ligatures:none}#target{font:16px serif}")
        assertEquals(listOf(CssFontFeatureSetting("kern", 0L)), inherited.getValue("target").fontFeatureSettings)
        assertEquals(CssFontVariantLigatures.None, inherited.getValue("target").fontVariantLigatures)
    }

    @Test
    fun `变量替换沿正式入口保留标签且缺失变量按各属性unset计算`() {
        val css = "body{font-feature-settings:\"kern\" off;font-variant-ligatures:none}" +
            "p{font-feature-settings:\"liga\";font-variant-ligatures:normal}"
        val valid = styled("$css#target{--features:\"LIGA\" off;font-feature-settings:var(--features);font-variant-ligatures:var(--missing)}")
        assertEquals(listOf(CssFontFeatureSetting("LIGA", 0L)), valid.getValue("target").fontFeatureSettings)
        assertEquals(CssFontVariantLigatures.None, valid.getValue("target").fontVariantLigatures)
        assertEquals(emptyList(),
            styled("$css#target{font-feature-settings:var(--missing)}").getValue("target").fontFeatureSettings)
    }

    private fun features(value: String): List<CssFontFeatureSetting> = styled(
        "body{font-feature-settings:\"kern\" off}p{font-feature-settings:\"ss01\"}",
        "font-feature-settings:$value",
    ).getValue("target").fontFeatureSettings

    private fun styled(css: String, inline: String = ""): Map<String, CssStyle> {
        val grandchild = EpubElement("strong", mapOf("id" to "grandchild"), listOf(EpubText("ffi")))
        val child = EpubElement("span", mapOf("id" to "child"), listOf(grandchild))
        val paragraph = EpubElement("p", mapOf("id" to "target", "style" to inline), listOf(child))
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
