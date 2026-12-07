package dev.composeepub.demo.ui

import dev.composeepub.demo.library.BookEntry
import dev.composeepub.demo.library.ShelfPreferences
import dev.composeepub.demo.library.ShelfTag
import dev.composeepub.demo.library.projectShelf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ShelfTagStackProjectionTest {
    private val reading = ShelfTag("reading", "待读", 1)
    private val starred = ShelfTag("starred", "重点", 2)
    private val a = BookEntry("a", "Kotlin 入门", "作者甲", false, groupId = "甲组", tagIds = setOf(reading.id, starred.id))
    private val b = BookEntry("b", "Kotlin 实战", "作者乙", false, groupId = "甲组", tagIds = setOf(reading.id))
    private val c = BookEntry("c", "Kotlin 收藏", "作者丙", false, groupId = "乙组", tagIds = setOf(reading.id, starred.id))
    private val d = BookEntry("d", "其他书", "作者丁", false, groupId = "甲组")
    private val books = listOf(d, b, c, a)

    @Test
    fun `先应用当前分组搜索与排序再投影堆叠`() {
        val visible = projectShelf(books, ShelfPreferences(sort = dev.composeepub.demo.library.ShelfSort.Title), "Kotlin", "甲组")
        val stacks = shelfStacksForVisibleBooks(visible, listOf(reading, starred), stackingEnabled = true, selectionActive = false)

        assertEquals(listOf(a, b), visible)
        assertEquals(listOf("reading"), stacks.mapNotNull { it.tag?.id })
        assertEquals(listOf(a, b), stacks.first().books)
    }

    @Test
    fun `多个堆均置前而多选时当前可见书平铺且无重复`() {
        val visible = listOf(a, b, c, d)
        val stacked = shelfStacksForVisibleBooks(visible, listOf(reading, starred), stackingEnabled = true, selectionActive = false)
        val selected = shelfStacksForVisibleBooks(visible, listOf(reading, starred), stackingEnabled = true, selectionActive = true)

        assertEquals(listOf("reading", "starred", null), stacked.map { it.tag?.id })
        assertEquals(listOf(a, b, c, a, c, d), stacked.flatMap { it.books })
        assertEquals(listOf(a, b, c, d), selected.flatMap { it.books })
        assertEquals(4, selected.flatMap { it.books }.map { it.id }.toSet().size)
        assertEquals(listOf(a, b, c, d), shelfStacksForVisibleBooks(visible, listOf(reading, starred), stackingEnabled = false, selectionActive = false).flatMap { it.books })
    }

    @Test
    fun `堆展开可返回且上下文变化重新回到书架`() {
        val context = ShelfStackViewContext("甲组", "Kotlin", stackingEnabled = true, selectionActive = false)
        val opened = ShelfStackNavigation(context).enter(reading.id)

        assertEquals(reading.id, opened.expandedTagId)
        assertNull(opened.back().expandedTagId)
        assertNull(opened.forContext(context.copy(query = "收藏")).expandedTagId)
        assertNull(opened.forContext(context.copy(groupId = "乙组")).expandedTagId)
        assertNull(opened.forContext(context.copy(stackingEnabled = false)).expandedTagId)
        assertNull(opened.forContext(context.copy(selectionActive = true)).expandedTagId)
        assertEquals(opened, opened.forContext(context))
        assertNull(opened.forContext(context.copy(groupId = "乙组")).forContext(context).expandedTagId)
        assertNull(opened.forContext(context.copy(selectionActive = true)).forContext(context).expandedTagId)
    }

    @Test
    fun `未展开时单本不能被误当成标签堆`() {
        val context = ShelfStackViewContext("甲组", "", stackingEnabled = true, selectionActive = false)
        val stacks = shelfStacksForVisibleBooks(listOf(a, b, d), listOf(reading), true, false)
        val navigation = ShelfStackNavigation(context)

        assertNull(navigation.expandedStack(stacks))
        assertEquals(listOf(a, b), navigation.enter(reading.id).expandedStack(stacks)?.books)
        assertNull(navigation.enter(reading.id).back().expandedStack(stacks))
    }
}
