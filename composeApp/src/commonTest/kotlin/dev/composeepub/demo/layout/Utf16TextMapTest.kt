package dev.composeepub.demo.layout

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class Utf16TextMapTest {
    @Test
    fun `恒等不分配映射且扩展片段共享源范围`() {
        assertNull(Utf16TextMapBuilder().apply { add(12, 12); add(2, 2) }.build())
        val map = assertNotNull(Utf16TextMapBuilder().apply { add(2, 2); add(1, 4); add(3, 3) }.build())
        assertEquals(listOf(0, 1, 2, 2, 2, 2, 3, 4, 5, 6), (0..9).map { map.sourceAt(it) })
        assertEquals(listOf(0, 1, 2, 3, 3, 3, 3, 4, 5, 6), (0..9).map { map.sourceAt(it, ceiling = true) })
        assertEquals(listOf(0, 1, 2, 6, 7, 8, 9), (0..6).map(map::displayAt))
        val part = assertNotNull(map.window(3, 5))
        assertEquals(0, part.sourceAt(0))
        assertEquals(1, part.sourceAt(2, ceiling = true))
        assertNull(map.window(6, 9))
    }

    @Test
    fun `插入断点零覆盖组合映射仍回真实UTF16边界`() {
        val tabs = assertNotNull(Utf16TextMapBuilder().apply { add(1, 1); add(1, 3); add(2, 2) }.build())
        val soft = assertNotNull(Utf16TextMapBuilder().apply { add(5, 5); add(0, 1); add(1, 1) }.build())
        val map = assertNotNull(composeTextMaps(tabs, soft))
        assertEquals(3, map.sourceAt(5))
        assertEquals(3, map.sourceAt(6, ceiling = true))
        assertEquals(4, map.sourceAt(7))
        assertEquals(5, map.displayAt(3))
        assertEquals(7, map.displayAt(4))
    }
}
