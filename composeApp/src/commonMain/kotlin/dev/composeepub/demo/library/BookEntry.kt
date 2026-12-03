package dev.composeepub.demo.library

/** 原书 SHA-256 是本地身份；书库拥有原书和封面，阅读会话只借用它们。 */
internal data class BookEntry(
    val id: String,
    val title: String,
    val author: String,
    val hasCover: Boolean,
    val cfi: String? = null,
)
