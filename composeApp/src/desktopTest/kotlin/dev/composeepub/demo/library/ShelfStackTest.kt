package dev.composeepub.demo.library

import kotlin.test.Test
import kotlin.test.assertEquals

class ShelfStackTest {
    private val firstTag = ShelfTag("z", "后创建标签", 20)
    private val secondTag = ShelfTag("a", "先创建标签", 10)

    @Test
    fun `空书列表不会产生空堆叠`() {
        assertEquals(emptyList(), stackBooksByTags(emptyList(), listOf(firstTag)))
    }

    @Test
    fun `调用方传空标签停用堆叠并保留全部单书顺序`() {
        val books = listOf(book("c", firstTag.id), book("a", firstTag.id), book("b"))

        assertEquals(books.map { ShelfStack(listOf(it)) }, stackBooksByTags(books, emptyList()))
    }

    @Test
    fun `没有匹配标签时未知标签关联不影响单书及顺序`() {
        val books = listOf(book("b", "未知标签"), book("a", "未知标签"), book("c"))

        assertEquals(books.map { ShelfStack(listOf(it)) }, stackBooksByTags(books, listOf(firstTag)))
    }

    @Test
    fun `每个标签只匹配一本时不形成堆叠也不吞掉单书`() {
        val books = listOf(book("b", firstTag.id), book("a", secondTag.id), book("c"))

        assertEquals(
            books.map { ShelfStack(listOf(it)) },
            stackBooksByTags(books, listOf(firstTag, secondTag)),
        )
    }

    @Test
    fun `两本匹配即成堆且标签按标识匹配而非名称`() {
        val renamedTag = firstTag.copy(name = "新名称")
        val first = book("b", firstTag.id)
        val second = book("a", firstTag.id)

        assertEquals(
            listOf(ShelfStack(listOf(first, second), renamedTag)),
            stackBooksByTags(listOf(first, second), listOf(renamedTag)),
        )
    }

    @Test
    fun `堆叠按标签输入顺序在前且重叠归属不丢书并保留各处书序`() {
        val singleTag = ShelfTag("single", "单本标签", 0)
        val looseFirst = book("loose-z")
        val secondOnly = book("second", secondTag.id)
        val shared = book("shared", firstTag.id, secondTag.id)
        val looseSecond = book("loose-a", singleTag.id)
        val firstOnly = book("first", firstTag.id)
        val books = listOf(looseFirst, secondOnly, shared, looseSecond, firstOnly)

        assertEquals(
            listOf(
                ShelfStack(listOf(shared, firstOnly), firstTag),
                ShelfStack(listOf(secondOnly, shared), secondTag),
                ShelfStack(listOf(looseFirst)),
                ShelfStack(listOf(looseSecond)),
            ),
            stackBooksByTags(books, listOf(firstTag, singleTag, secondTag)),
        )
    }

    @Test
    fun `先投影分组和搜索再堆叠且不从其他组或搜索外补齐`() {
        val first = book("a", firstTag.id).copy(title = "目标甲", groupId = "甲组")
        val second = book("b", firstTag.id).copy(title = "目标乙", groupId = "甲组")
        val hidden = book("c", firstTag.id).copy(title = "其他书", groupId = "甲组")
        val otherGroup = book("d", firstTag.id).copy(title = "目标丁", groupId = "乙组")
        val ungrouped = book("e", firstTag.id).copy(title = "目标默认")
        val books = listOf(hidden, otherGroup, first, ungrouped, second)
        val preferences = ShelfPreferences(pinnedIds = listOf(second.id, first.id, hidden.id))
        val tags = listOf(firstTag)

        assertEquals(
            listOf(ShelfStack(listOf(second, first, hidden), firstTag)),
            stackBooksByTags(projectShelf(books, preferences, groupId = "甲组"), tags),
        )
        assertEquals(
            listOf(ShelfStack(listOf(second, first), firstTag)),
            stackBooksByTags(projectShelf(books, preferences, "目标", "甲组"), tags),
        )
        assertEquals(
            listOf(ShelfStack(listOf(first))),
            stackBooksByTags(projectShelf(books, preferences, "目标甲", "甲组"), tags),
        )
        assertEquals(
            listOf(ShelfStack(listOf(otherGroup))),
            stackBooksByTags(projectShelf(books, preferences, "目标", "乙组"), tags),
        )
        assertEquals(
            listOf(ShelfStack(listOf(ungrouped))),
            stackBooksByTags(projectShelf(books, preferences, "目标"), tags),
        )
        assertEquals(
            emptyList(),
            stackBooksByTags(projectShelf(books, preferences, "无匹配", "甲组"), tags),
        )
    }

    private fun book(id: String, vararg tagIds: String) =
        BookEntry(id, "书名", "作者", hasCover = false, tagIds = tagIds.toSet())
}
