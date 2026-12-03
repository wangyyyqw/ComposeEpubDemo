package dev.composeepub.demo.ui

import dev.composeepub.demo.library.BookEntry
import dev.composeepub.demo.library.ShelfPreferences
import dev.composeepub.demo.library.projectShelf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShelfSelectionTest {
    private val a = BookEntry("a".repeat(64), "Kotlin 入门", "作者甲", false, groupId = "甲组")
    private val b = BookEntry("b".repeat(64), "另一本文集", "Ada", false, groupId = "甲组")
    private val c = BookEntry("c".repeat(64), "Kotlin 进阶", "作者乙", false, groupId = "乙组")
    private val books = listOf(a, b, c)

    @Test
    fun `人工选择可跨组和搜索保留且不打开阅读`() {
        val selected = ShelfSelection().toggle(a.id).toggle(c.id)
        assertTrue(selected.active)
        assertEquals(setOf(a.id, c.id), selected.ids)
        assertEquals(listOf(b), projectShelf(books, ShelfPreferences(), "Ada", "甲组"))
        assertEquals(listOf(c), projectShelf(books, ShelfPreferences(), "Kotlin", "乙组"))
        assertEquals(selected, selected.retain(books))
        assertEquals(setOf(c.id), selected.toggle(a.id).ids)
    }

    @Test
    fun `全选以当前组加查询真实投影替换整个选择集合`() {
        val selected = ShelfSelection().toggle(c.id)
        for (grid in listOf(true, false)) {
            val preferences = ShelfPreferences(grid = grid, pinnedIds = listOf(c.id, a.id))
            val visible = projectShelf(books, preferences, "Ada", "甲组")
            val all = selected.toggleAll(visible)
            assertEquals(setOf(b.id), all.ids)
            assertTrue(all.active)
            assertEquals(emptySet(), all.toggleAll(visible).ids)
        }
    }

    @Test
    fun `当前可见书均已选择时取消全选也清除隐藏选择`() {
        val selected = ShelfSelection().toggle(a.id).toggle(b.id).toggle(c.id)
        val visible = projectShelf(books, ShelfPreferences(), groupId = "甲组")
        val cleared = selected.toggleAll(visible)
        assertTrue(cleared.active)
        assertEquals(emptySet(), cleared.ids)
        assertEquals(selected, selected.toggleAll(emptyList()))
    }

    @Test
    fun `退出清空选择而删除后刷新只保留活动书ID`() {
        val selected = ShelfSelection().toggle(a.id).toggle(c.id)
        assertEquals(ShelfSelection(), selected.toggleMode())
        assertEquals(ShelfSelection(active = true), ShelfSelection().toggleMode())
        val refreshed = selected.retain(listOf(a.copy(removedAt = 100), b, c))
        assertTrue(refreshed.active)
        assertEquals(setOf(c.id), refreshed.ids)
        assertEquals(ShelfSelection(), selected.retain(emptyList()))
        assertFalse(selected.retain(books.map { it.copy(removedAt = 100) }).active)
    }
}
