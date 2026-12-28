package dev.composeepub.demo.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FrozenFontRequestTest {
    @Test
    fun 具体宋体名不能抢占后续黑体且独立别名仍有效() {
        val names = listOf("Songti", "PingFang SC", "sans-serif")
        assertEquals(listOf("Songti", "builtin_hei", "builtin_hei"), FrozenFontRequest(names).sequence.take(3))
        assertEquals("builtin_song", FrozenFontRequest(listOf("Songti")).primary)
        assertEquals("Songti", FrozenFontRequest(names, setOf("songti")).primary)
    }

    @Test
    fun 多看字体优先保留已注册的书内族() {
        val families = listOf("DK-SONGTI", "DK-FANGSONG", "DK-XIAOBIAOSONG", "DK-SERIF",
            "DK-HEITI", "DK-XIHEITI", "DK-KAITI", "DK-CODE", "DK-SYMBOL")
        assertEquals(listOf("builtin_song", "builtin_song", "builtin_song", "builtin_song",
            "builtin_hei", "builtin_hei", "builtin_kai", "monospace", "Symbol"),
            FrozenFontRequest(families).sequence.take(families.size))
        assertEquals("DK-HEITI", FrozenFontRequest(listOf("DK-HEITI"), setOf("dk-heiti")).primary)
    }

    @Test
    fun `local只接受冻结别名且canonical输出不反向变成输入`() {
        val groups = mapOf(
            "builtin_song" to "宋体,simsun,songti,st,song,serif,思源宋体,sourcehanserif,sourcehanserifsc,sourcehanserifcn,sourcehanseriftc,notoserifcjksc,notoserifcjk,dk-songti,仿宋,fangsong,dk-fangsong,stfangsong,华文仿宋",
            "builtin_kai" to "楷体,kaiti,kt,stkaiti,kai",
            "builtin_hei" to "黑体,simhei,heiti,sans-serif,微软雅黑,microsoftyahei,yahei,苹方,pingfang,pingfangsc,思源黑体,sourcehansans,sourcehansanssc,sourcehansanscn,sourcehansanstc,notosanscjksc,notosanscjk",
        )
        assertEquals(41, groups.values.sumOf { it.split(',').size })
        for ((alias, inputs) in groups) for (input in inputs.split(','))
            assertEquals(alias, FrozenFontRequest.localAlias(" \ufeff${input.uppercase()}\ufeff "))
        assertEquals("builtin_song", FrozenFontRequest.localAlias("Source\u3000Han\u00a0Serif SC"))
        for (name in listOf("builtin_song", "builtin_hei", "builtin_kai", "宋体黑", "UnknownLocalFace", "Roboto"))
            assertNull(FrozenFontRequest.localAlias(name), name)
        assertEquals(listOf("书体", "PingFang SC", "Heiti SC", "Noto Sans CJK SC", "Source Han Sans SC", "Microsoft YaHei", "builtin_hei"),
            FrozenFontRequest(listOf("书体"), setOf("书体"), "builtin_hei").sequence)
    }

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
