package dev.composeepub.demo.library

internal enum class ShelfSort(val label: String, val value: String) {
    Recent("最近阅读", "recent"),
    Added("导入时间", "added"),
    Title("书名", "title");

    companion object {
        fun fromValue(value: String): ShelfSort = entries.firstOrNull { it.value == value } ?: Recent
    }
}

internal data class ShelfPreferences(
    val sort: ShelfSort = ShelfSort.Recent,
    val newBooksFirst: Boolean = true,
    val grid: Boolean = true,
    val showTitles: Boolean = true,
    val pinnedIds: List<String> = emptyList(),
    val groupOrder: List<String> = emptyList(),
    val tagStacking: Boolean = false,
) {
    fun togglePinned(id: String): ShelfPreferences = copy(
        pinnedIds = if (id in pinnedIds) pinnedIds.filterNot { it == id } else listOf(id) + pinnedIds,
    )
}

internal data class LibrarySnapshot(
    val books: List<BookEntry> = emptyList(),
    val preferences: ShelfPreferences = ShelfPreferences(),
    val groups: List<ShelfGroup> = emptyList(),
    val tags: List<ShelfTag> = emptyList(),
)
