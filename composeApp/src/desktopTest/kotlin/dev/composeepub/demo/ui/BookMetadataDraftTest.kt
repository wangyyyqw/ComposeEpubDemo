package dev.composeepub.demo.ui

import dev.composeepub.demo.library.BookEntry
import kotlin.test.Test
import kotlin.test.assertEquals

class BookMetadataDraftTest {
    @Test
    fun `取消编辑丢弃未保存书名和作者并恢复原值`() {
        val book = BookEntry("a".repeat(64), "原书名", "原作者", hasCover = false)
        val edited = BookMetadataDraft("未保存书名", "")

        assertEquals(BookMetadataDraft(book.title, book.author), edited.cancel(book))
    }
}
