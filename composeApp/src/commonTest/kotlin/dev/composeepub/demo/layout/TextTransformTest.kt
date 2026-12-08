package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssTextTransform
import kotlin.test.Test
import kotlin.test.assertEquals

/** 固定 Dart 3.13.4 公开转换的代表值；不从产品区间表计算期望。 */
class TextTransformTest {
    @Test
    fun `真实simple大小写不扩展字符且保留新Unicode恒等和孤立代理码元`() {
        val input = "Straße İΣΟΣ𐐨😀 ﬃ ȿაꭰ𐓘𞤢\uD800a\uDC00"
        val upper = "STRAßE İΣΟΣ𐐀😀 ﬃ ȿაꭰ𐓘𞤢\uD800A\uDC00"
        val lower = "straße iσοσ𐐨😀 ﬃ ȿაꭰ𐓘𞤢\uD800a\uDC00"
        assertEquals(upper, transformText(input, CssTextTransform.Uppercase))
        assertEquals(lower, transformText(input, CssTextTransform.Lowercase))
        assertEquals(input.length, upper.length)
        assertEquals(input.length, lower.length)
        assertEquals("ßﬃŉΐ", transformText("ßﬃŉΐ", CssTextTransform.Uppercase))
        assertEquals("σiǆ", transformText("ΣİǄ", CssTextTransform.Lowercase))
    }

    @Test
    fun `capitalize只使用冻结26空白且所有非空白都消耗词首`() {
        val spaces = (0x09..0x0D).toList() + listOf(0x20, 0x85, 0xA0, 0x1680) +
            (0x2000..0x200A).toList() + listOf(0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF)
        assertEquals(26, spaces.size)
        for (code in spaces) {
            val boundary = code.toChar()
            assertEquals("Ab${boundary}Cd", transformText("ab${boundary}cd", CssTextTransform.Capitalize))
        }
        for (prefix in listOf("!", "9", "\uFFFC", "\u180E", "\u200B", "😀")) {
            assertEquals("A ${prefix}bc", transformText("a ${prefix}bc", CssTextTransform.Capitalize))
        }
        assertEquals("Next-word 9lives", transformText("next-word 9lives", CssTextTransform.Capitalize))
    }
}
