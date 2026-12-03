package dev.composeepub.demo.library

import kotlin.test.Test
import kotlin.test.assertEquals

class ShelfProjectionTest {
    private val a = book("a", "Bravo").copy(addedAt = 10, lastReadAt = 40)
    private val b = book("b", "Delta").copy(addedAt = 20)
    private val c = book("c", "Alpha").copy(addedAt = 30, lastReadAt = 35)
    private val d = book("d", "Charlie").copy(addedAt = 40)
    private val books = listOf(a, b, c, d)

    @Test
    fun `三种排序和新书位置组合沿用正式比较行为`() {
        val expected = mapOf(
            (ShelfSort.Recent to true) to listOf(d, a, c, b),
            (ShelfSort.Recent to false) to listOf(a, c, b, d),
            (ShelfSort.Added to true) to listOf(d, c, b, a),
            (ShelfSort.Added to false) to listOf(a, b, c, d),
            (ShelfSort.Title to true) to listOf(c, a, d, b),
            (ShelfSort.Title to false) to listOf(c, a, d, b),
        )
        for ((choice, result) in expected) {
            assertEquals(result, projectShelf(books, ShelfPreferences(sort = choice.first, newBooksFirst = choice.second)))
        }
    }

    @Test
    fun `时间和书名平局保持索引次序且未知历史时间不伪造`() {
        val tied = books.map { it.copy(title = "同名", addedAt = 100, lastReadAt = 200) }
        val legacy = tied.map { it.copy(addedAt = null, lastReadAt = null) }
        for (sort in ShelfSort.entries) {
            for (newFirst in listOf(true, false)) {
                val preferences = ShelfPreferences(sort = sort, newBooksFirst = newFirst)
                assertEquals(tied, projectShelf(tied, preferences))
                assertEquals(legacy, projectShelf(legacy, preferences))
            }
        }
        assertEquals(listOf(b, legacy[0], legacy[2]), projectShelf(listOf(legacy[0], b, legacy[2]), ShelfPreferences()))
    }

    @Test
    fun `旧CFI只参与已读分组并保留未知阅读时间的稳定次序`() {
        val unread = book("a")
        val first = book("b").copy(cfi = "epubcfi(/6/2!/4/2/1:1)")
        val second = book("c").copy(cfi = "epubcfi(/6/2!/4/2/1:2)")
        val legacy = listOf(unread, first, second)
        assertEquals(legacy, projectShelf(legacy, ShelfPreferences()))
        assertEquals(listOf(first, second, unread), projectShelf(legacy, ShelfPreferences(newBooksFirst = false)))
    }

    @Test
    fun `有序置顶覆盖各排序且两种视图使用相同投影`() {
        val pins = listOf("不存在", c.id, a.id, c.id)
        for (sort in ShelfSort.entries) {
            val preferences = ShelfPreferences(sort = sort, pinnedIds = pins)
            val normal = projectShelf(books, preferences.copy(pinnedIds = emptyList()))
            val expected = listOf(c, a) + normal.filterNot { it.id == a.id || it.id == c.id }
            assertEquals(expected, projectShelf(books, preferences.copy(grid = true)))
            assertEquals(expected, projectShelf(books, preferences.copy(grid = false)))
        }
        val pinned = ShelfPreferences().togglePinned(a.id).togglePinned(c.id).togglePinned(d.id)
        assertEquals(listOf(d.id, c.id, a.id), pinned.pinnedIds)
        assertEquals(listOf(d.id, a.id), pinned.togglePinned(c.id).pinnedIds)
    }

    @Test
    fun `搜索去首尾空白并匹配真实书名作者且只置顶匹配项`() {
        val title = book("a", "Kotlin 入门", "")
        val author = book("b", "另一本书", "Ada Lovelace")
        val preferences = ShelfPreferences(pinnedIds = listOf(title.id))
        val searchable = listOf(title, author)
        assertEquals(listOf(title), projectShelf(searchable, preferences, "  kOTLIN  "))
        assertEquals(listOf(author), projectShelf(searchable, preferences, "  aDA  "))
        assertEquals(searchable, projectShelf(searchable, preferences, " \t "))
        assertEquals(emptyList(), projectShelf(searchable, preferences, "作者未知"))
        assertEquals(emptyList(), projectShelf(searchable, preferences, "没有此书"))
        assertEquals(searchable, projectShelf(searchable, preferences, ""))
    }

    @Test
    fun `默认只在有未分组书时固定首位且空自定义组保留`() {
        val first = ShelfGroup("a", "甲组", 20)
        val second = ShelfGroup("b", "乙组", 10)
        val third = ShelfGroup("c", "丙组", 10)
        val groups = listOf(first, third, second)
        val order = listOf("失效", first.id, first.id)
        assertEquals(listOf(first, second, third), orderedShelfGroups(groups, order))
        assertEquals(listOf(null, first.id, second.id, third.id), shelfGroupIds(books, groups, order))
        assertEquals(listOf(first.id, second.id, third.id), shelfGroupIds(books.map { it.copy(groupId = first.id) }, groups, order))
        assertEquals(listOf(first.id, second.id, third.id), shelfGroupIds(emptyList(), groups, order))
        assertEquals(emptyList(), shelfGroupIds(emptyList(), emptyList(), order))
        assertEquals(listOf<String?>(null), shelfGroupIds(books, emptyList(), order))
    }

    @Test
    fun `先按唯一分组和搜索过滤再应用置顶及排序且两种视图一致`() {
        val grouped = listOf(a.copy(groupId = "甲组"), b.copy(groupId = "乙组"), c.copy(groupId = "甲组"), d)
        for (sort in ShelfSort.entries) {
            for (grid in listOf(true, false)) {
                val preferences = ShelfPreferences(sort = sort, grid = grid, pinnedIds = listOf(b.id, c.id, a.id))
                assertEquals(listOf(grouped[2], grouped[0]), projectShelf(grouped, preferences, groupId = "甲组"))
                assertEquals(listOf(grouped[1]), projectShelf(grouped, preferences, groupId = "乙组"))
                assertEquals(listOf(d), projectShelf(grouped, preferences))
                assertEquals(listOf(grouped[2]), projectShelf(grouped, preferences, "alpha", "甲组"))
                assertEquals(emptyList(), projectShelf(grouped, preferences, "delta", "甲组"))
                assertEquals(emptyList(), projectShelf(grouped, preferences, groupId = "失效组"))
            }
        }
    }

    @Test
    fun `软移除不出现在任何视图且默认组忽略墓碑而置顶可恢复`() {
        val grouped = a.copy(groupId = "甲组")
        val removed = b.copy(removedAt = 100)
        val preferences = ShelfPreferences(pinnedIds = listOf(b.id, a.id))
        val all = listOf(grouped, removed, c)
        for (grid in listOf(true, false)) {
            assertEquals(listOf(c), projectShelf(all, preferences.copy(grid = grid)))
            assertEquals(listOf(grouped), projectShelf(all, preferences.copy(grid = grid), groupId = "甲组"))
            assertEquals(emptyList(), projectShelf(all, preferences.copy(grid = grid), "delta"))
        }
        val groups = listOf(ShelfGroup("甲组", "甲组", 100))
        assertEquals(listOf("甲组"), shelfGroupIds(listOf(grouped, removed), groups, emptyList()))
        assertEquals(listOf(null, "甲组"), shelfGroupIds(all, groups, emptyList()))
        assertEquals(listOf(b, c), projectShelf(listOf(grouped, b, c), preferences))
        assertEquals(listOf(b.id, a.id), preferences.pinnedIds)
    }

    private fun book(id: String, title: String = "书名", author: String = "作者") =
        BookEntry(id.repeat(64), title, author, hasCover = false)
}
