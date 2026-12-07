package dev.composeepub.demo.library

/** 一个书架位置：未堆叠的单本，或同一标签下的多本书。 */
internal data class ShelfStack(val books: List<BookEntry>, val tag: ShelfTag? = null)

/** 仅处理调用方已投影的书籍；标签顺序决定堆叠顺序，空标签列表停用堆叠。 */
internal fun stackBooksByTags(books: List<BookEntry>, tags: List<ShelfTag>): List<ShelfStack> {
    val stackedIds = mutableSetOf<String>()
    return buildList {
        for (tag in tags) {
            val matches = books.filter { tag.id in it.tagIds }
            if (matches.size < 2) continue
            add(ShelfStack(matches, tag))
            stackedIds.addAll(matches.map { it.id })
        }
        for (book in books) {
            if (book.id !in stackedIds) add(ShelfStack(listOf(book)))
        }
    }
}
