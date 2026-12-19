package dev.composeepub.demo.library

import dev.composeepub.demo.position.ReaderPageHint

/** 原书 SHA-256 是本地身份；书库拥有原书和封面，阅读会话只借用它们。 */
internal data class BookEntry(
    override val id: String,
    val title: String,
    val author: String,
    val hasCover: Boolean,
    val cfi: String? = null,
    /** UTC 毫秒；v1 索引没有历史时间，迁移后继续保留 null。 */
    val addedAt: Long? = null,
    val lastReadAt: Long? = null,
    val groupId: String? = null,
    /** 软移除时间；保留身份、封面和阅读数据，重导入同 SHA 原书时清空。 */
    val removedAt: Long? = null,
    val tagIds: Set<String> = emptySet(),
    val pageHint: ReaderPageHint? = null,
    /** 只有旧索引中未复核的无封面记录需要重新读取原书。 */
    val needsCoverCheck: Boolean = false,
) : dev.composeepub.demo.ui.CoverSource

internal data class BookRemovalResult(val removedIds: Set<String>, val cleanupPendingIds: Set<String>)
