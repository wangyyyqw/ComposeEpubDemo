package dev.composeepub.demo.position

/** 页号只消歧同一原书中重复显示的来源；不能脱离 CFI 单独恢复位置。 */
internal data class ReaderPageHint(
    val pageIndex: Int,
    val contentRevision: String,
    val layoutFingerprint: String? = null,
    /** 连续切片内的真实 CSS 像素偏移；仅同布局指纹可复用，分页记录为空。 */
    val scrollOffset: Float? = null,
)

/** 一次已确认的阅读位置；旧宿主只保存 CFI 时不提供页号提示。 */
internal data class ReaderPosition(val cfi: String, val pageHint: ReaderPageHint? = null)
