package dev.composeepub.demo.library

/** 默认分组没有独立记录；每本书最多引用一个自定义分组。 */
internal data class ShelfGroup(val id: String, val name: String, val createdAt: Long)

internal class ShelfGroupException(message: String) : IllegalArgumentException(message)
