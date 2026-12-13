package dev.composeepub.demo.ui

/** 阅读纸面四角的可选内容；设备状态由独立偏好控制，不混入会话数据。 */
enum class ReaderCornerContent(val label: String, val xmlValue: String) {
    Hidden("隐藏", "hidden"),
    ChapterTitle("章节名", "chapter-title"),
    BookTitle("书名", "book-title"),
    ChapterPage("章内页码", "chapter-page"),
    Progress("全书进度", "progress"),
}

/** 阅读内容的布局方式，与页面切换动画独立持久化。 */
enum class ReadingLayoutMode(val id: String, val label: String) {
    Paged("paged", "分页"),
    ContinuousScroll("scroll", "连续滚动");

    companion object {
        fun fromId(id: String): ReadingLayoutMode? = entries.firstOrNull { it.id == id }
    }
}
