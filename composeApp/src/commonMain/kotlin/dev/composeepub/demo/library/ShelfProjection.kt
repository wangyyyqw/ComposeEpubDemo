package dev.composeepub.demo.library

/** 两种书架视图共用同一结果；平局保持索引顺序，旧书未知时间不伪造。 */
internal fun projectShelf(books: List<BookEntry>, preferences: ShelfPreferences, query: String = "", groupId: String? = null): List<BookEntry> {
    val needle = query.trim().lowercase()
    val sorted = books.withIndex().filter { (_, book) ->
        book.removedAt == null && book.groupId == groupId &&
            (needle.isEmpty() || book.title.lowercase().contains(needle) || book.author.lowercase().contains(needle))
    }.sortedWith { a, b ->
        val compared = compareBooks(a.value, b.value, preferences)
        if (compared == 0) a.index.compareTo(b.index) else compared
    }.map { it.value }
    val byId = sorted.associateBy { it.id }
    val pinned = preferences.pinnedIds.distinct()
    val pinnedSet = pinned.toSet()
    return pinned.mapNotNull(byId::get) + sorted.filterNot { it.id in pinnedSet }
}

/** 已保存的有效组序在前，未列出的组按创建时间及 ID 补后。 */
internal fun orderedShelfGroups(groups: List<ShelfGroup>, order: List<String>): List<ShelfGroup> {
    val remaining = groups.sortedWith(compareBy(ShelfGroup::createdAt, ShelfGroup::id)).associateBy { it.id }.toMutableMap()
    return order.distinct().mapNotNull { remaining.remove(it) } + remaining.values
}

/** 默认组是否存在由书籍归属决定，搜索无结果不改变页签。 */
internal fun shelfGroupIds(books: List<BookEntry>, groups: List<ShelfGroup>, order: List<String>): List<String?> =
    buildList {
        if (books.any { it.removedAt == null && it.groupId == null }) add(null)
        addAll(orderedShelfGroups(groups, order).map { it.id })
    }

private fun compareBooks(a: BookEntry, b: BookEntry, preferences: ShelfPreferences): Int = when (preferences.sort) {
    ShelfSort.Title -> a.title.compareTo(b.title)
    ShelfSort.Added -> compareTime(a.addedAt, b.addedAt, preferences.newBooksFirst)
    ShelfSort.Recent -> compareRecent(a, b, preferences.newBooksFirst)
}

private fun compareRecent(a: BookEntry, b: BookEntry, newBooksFirst: Boolean): Int {
    if (!newBooksFirst) {
        // 旧条目的 CFI 只证明读过，不能补造其最后阅读时间。
        val aRead = a.lastReadAt != null || a.cfi != null
        val bRead = b.lastReadAt != null || b.cfi != null
        if (aRead != bRead) return if (aRead) -1 else 1
        if (!aRead) return compareTime(a.addedAt, b.addedAt, descending = false)
    }
    val compared = compareTime(a.lastReadAt ?: a.addedAt, b.lastReadAt ?: b.addedAt, descending = true)
    return if (compared != 0) compared else compareTime(a.addedAt, b.addedAt, descending = true)
}

/** 已知时间优先；未知时间之间返回平局，让调用方沿用旧索引顺序。 */
private fun compareTime(a: Long?, b: Long?, descending: Boolean): Int = when {
    a == null -> if (b == null) 0 else 1
    b == null -> -1
    descending -> b.compareTo(a)
    else -> a.compareTo(b)
}
