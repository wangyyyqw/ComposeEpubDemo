package dev.composeepub.demo.library

import dev.composeepub.demo.position.comparePointCfis
import okio.IOException

/** 独立于分页的书内点书签；CFI 的真实正文端点由阅读会话导航时核验。 */
internal data class ReaderBookmark(
    val id: String,
    val cfi: String,
    val chapterIndex: Int,
    val label: String,
    val createdAt: Long,
)

internal class ReaderBookmarkException(message: String) : IOException(message)

/** 章序优先，章内比较解析后的数值路径和 UTF-16 偏移；断言不是排序文本。 */
internal val readerBookmarkOrder: Comparator<ReaderBookmark> = Comparator { first, second ->
    val chapter = first.chapterIndex.compareTo(second.chapterIndex)
    if (chapter != 0) chapter else {
        val point = checkNotNull(comparePointCfis(first.cfi, second.cfi))
        if (point != 0) point else {
            val time = first.createdAt.compareTo(second.createdAt)
            if (time != 0) time else first.id.compareTo(second.id)
        }
    }
}
