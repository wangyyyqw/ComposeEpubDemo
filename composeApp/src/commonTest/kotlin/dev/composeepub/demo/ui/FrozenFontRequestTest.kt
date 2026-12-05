package dev.composeepub.demo.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class FrozenFontRequestTest {
    @Test
    fun `空声明和宋体族使用固定默认顺序`() {
        val expected = listOf("builtin_song", "builtin_hei", "Noto Serif CJK SC", "Noto Sans CJK SC")
        for (names in listOf(emptyList(), listOf("serif"), listOf("宋体"), listOf(" Source Han Serif SC "),
            listOf("\ufeffSOURCE\u3000HAN\u00a0SERIF\u2009SC\ufeff"), listOf("仿宋"))) {
            assertEquals(expected, FrozenFontRequest(names).sequence, names.toString())
        }
    }

    @Test
    fun `黑体不追加宋体且系统名追加后不再映射`() {
        val expected = listOf("builtin_hei", "PingFang SC", "Heiti SC", "Noto Sans CJK SC", "Source Han Sans SC", "Microsoft YaHei")
        for (name in listOf("sans-serif", "黑体", "Noto Sans CJK SC", "思源黑体", "Microsoft YaHei")) {
            assertEquals(expected, FrozenFontRequest(listOf(name)).sequence)
        }
    }

    @Test
    fun `声明重复保留而追加只去除主族及已存在项`() {
        assertEquals(listOf("builtin_song", "builtin_song", "builtin_hei", "Noto Serif CJK SC", "Noto Sans CJK SC"),
            FrozenFontRequest(listOf("serif", "SongTi")).sequence)
        assertEquals(listOf("宋体黑", "builtin_hei", "builtin_song", "Noto Serif CJK SC", "Noto Sans CJK SC"),
            FrozenFontRequest(listOf("宋体黑", "sans-serif")).sequence)
    }

    @Test
    fun `楷体及未知generic保留冻结语义`() {
        assertEquals("builtin_kai", FrozenFontRequest(listOf("KaiTi")).primary)
        for (name in listOf("system-ui", "monospace", "cursive", "  未知族  ")) {
            assertEquals(name, FrozenFontRequest(listOf(name)).primary)
        }
    }

    @Test
    fun `已匹配书内face的声明保留且不影响追加默认族`() {
        assertEquals(listOf("SERIF", "builtin_song", "builtin_hei", "Noto Serif CJK SC", "Noto Sans CJK SC"),
            FrozenFontRequest(listOf("SERIF"), setOf("serif")).sequence)
        assertEquals(listOf("builtin_song", "builtin_song", "builtin_hei", "Noto Serif CJK SC", "Noto Sans CJK SC"),
            FrozenFontRequest(listOf("builtin_song"), setOf("builtin_song")).sequence)
        assertEquals(listOf("builtin_hei", "builtin_song", "builtin_hei", "Noto Serif CJK SC", "Noto Sans CJK SC"),
            FrozenFontRequest(listOf("builtin_hei"), setOf("builtin_hei")).sequence)
        assertEquals(listOf("custom", "builtin_song", "builtin_song", "builtin_hei", "Noto Serif CJK SC", "Noto Sans CJK SC"),
            FrozenFontRequest(listOf("custom", "builtin_song"), setOf("custom", "builtin_song")).sequence)
    }
}
