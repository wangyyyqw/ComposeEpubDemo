package dev.composeepub.demo.library

/** 标签可跨书籍复用，每本书可同时关联多个标签。 */
internal data class ShelfTag(val id: String, val name: String, val createdAt: Long)

internal class ShelfTagException(message: String) : IllegalArgumentException(message)
