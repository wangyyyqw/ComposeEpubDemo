package dev.composeepub.demo.ui

/** 纸面内部的正文边距，单位为 CSS px；不包含安全区、纸外框或页眉页脚。 */
internal data class ReaderContentMargins(
    val left: Float = 10f,
    val top: Float = 8f,
    val right: Float = 10f,
    val bottom: Float = 8f,
) {
    init {
        left.requireWithin(HorizontalRange, "左边距")
        right.requireWithin(HorizontalRange, "右边距")
        top.requireWithin(VerticalRange, "上边距")
        bottom.requireWithin(VerticalRange, "下边距")
    }

    companion object {
        val HorizontalRange = 0f..48f
        val VerticalRange = 0f..60f
    }
}

/** 阅读纸面四角的可选内容；设备状态由独立偏好控制，不混入会话数据。 */
internal enum class ReaderCornerContent(val label: String, val xmlValue: String) {
    Hidden("隐藏", "hidden"),
    ChapterTitle("章节名", "chapter-title"),
    BookTitle("书名", "book-title"),
    ChapterPage("章内页码", "chapter-page"),
    Progress("全书进度", "progress"),
}

internal enum class ReaderCornerSlot(val label: String, val xmlAttribute: String) {
    TopLeft("左上", "top-left"),
    TopRight("右上", "top-right"),
    BottomLeft("左下", "bottom-left"),
    BottomRight("右下", "bottom-right"),
}

/** 翻页行为的稳定持久化标识；Ink 模式只覆盖有效行为，不改此用户选择。 */
internal enum class PageTurnMode(val id: String, val label: String) {
    Cover("cover", "覆盖"),
    CoverStack("coverStack", "堆叠覆盖"),
    SimulationBessel("simulationBessel", "贝塞尔仿真"),
    Simulation3d("simulation3d", "3D"),
    Continuation("continuation", "接续"),
    SlideHorizontal("slideHorizontal", "水平滑动"),
    None("none", "无动画");

    companion object {
        fun fromId(id: String): PageTurnMode? = entries.firstOrNull { it.id == id }
    }
}

/** 阅读内容的布局方式，与页面切换动画独立持久化。 */
internal enum class ReadingLayoutMode(val id: String, val label: String) {
    Paged("paged", "分页"),
    ContinuousScroll("scroll", "连续滚动");

    companion object {
        fun fromId(id: String): ReadingLayoutMode? = entries.firstOrNull { it.id == id }
    }
}

/** 每个角独立配置；默认保留章节名、章内页码和全书进度。 */
internal data class ReaderCornerInfo(
    val topLeft: ReaderCornerContent = ReaderCornerContent.ChapterTitle,
    val topRight: ReaderCornerContent = ReaderCornerContent.ChapterPage,
    val bottomLeft: ReaderCornerContent = ReaderCornerContent.Hidden,
    val bottomRight: ReaderCornerContent = ReaderCornerContent.Progress,
) {
    val hasHeader: Boolean get() = topLeft != ReaderCornerContent.Hidden || topRight != ReaderCornerContent.Hidden
    val hasFooter: Boolean get() = bottomLeft != ReaderCornerContent.Hidden || bottomRight != ReaderCornerContent.Hidden

    fun contentAt(slot: ReaderCornerSlot): ReaderCornerContent = when (slot) {
        ReaderCornerSlot.TopLeft -> topLeft
        ReaderCornerSlot.TopRight -> topRight
        ReaderCornerSlot.BottomLeft -> bottomLeft
        ReaderCornerSlot.BottomRight -> bottomRight
    }

    fun withContent(slot: ReaderCornerSlot, content: ReaderCornerContent): ReaderCornerInfo = when (slot) {
        ReaderCornerSlot.TopLeft -> copy(topLeft = content)
        ReaderCornerSlot.TopRight -> copy(topRight = content)
        ReaderCornerSlot.BottomLeft -> copy(bottomLeft = content)
        ReaderCornerSlot.BottomRight -> copy(bottomRight = content)
    }
}

/** 正文排版的持久设置；作者字号基准与用户目标字号分开传入 CSS。 */
internal data class ReaderPreferences(
    val fontSizePx: Float = 20f,
    val lineHeightMultiplier: Float = 1.6f,
    val margins: ReaderContentMargins = ReaderContentMargins(),
    val paragraphSpacingPx: Float = DefaultParagraphSpacing,
    val appearance: ReaderAppearance = ReaderAppearance(),
    val fullScreenTapNext: Boolean = false,
    val tapZones: ReaderTapZones? = ReaderTapZones.Defaults,
    val keepScreenOn: Boolean = false,
    val volumeKeyPaging: Boolean = false,
    val cornerInfo: ReaderCornerInfo = ReaderCornerInfo(),
    val showDeviceStatus: Boolean = true,
    val pageTurnMode: PageTurnMode = PageTurnMode.Cover,
    val readingLayoutMode: ReadingLayoutMode = ReadingLayoutMode.Paged,
    val inkMode: Boolean = false,
) {
    val noAnimationPageTurn: Boolean get() = pageTurnMode == PageTurnMode.None
    val effectivePageTurnMode: PageTurnMode get() = when {
        inkMode -> PageTurnMode.None
        pageTurnMode == PageTurnMode.Simulation3d && !pageTurnMeshAvailable() -> PageTurnMode.SlideHorizontal
        else -> pageTurnMode
    }

    val isFullScreenTapNext: Boolean get() = tapZones?.isFullScreenNext ?: fullScreenTapNext

    init {
        fontSizePx.requireWithin(FontSizeRange, "字号")
        lineHeightMultiplier.requireWithin(LineHeightRange, "行高")
        paragraphSpacingPx.requireWithin(ParagraphSpacingRange, "段距")
    }

    companion object {
        const val DefaultParagraphSpacing = 10f
        val ParagraphSpacingRange = 0f..40f
        val FontSizeRange = 12f..32f
        val LineHeightRange = 1.2f..3f
    }

    fun resetTypography(): ReaderPreferences = copy(fontSizePx = 20f, lineHeightMultiplier = 1.6f,
        margins = ReaderContentMargins(), paragraphSpacingPx = DefaultParagraphSpacing)

    fun resetAllSettings(): ReaderPreferences = ReaderPreferences(
        appearance = ReaderAppearance(customThemes = appearance.customThemes),
    )

    fun withFullScreenTapNext(enabled: Boolean): ReaderPreferences = copy(
        fullScreenTapNext = enabled,
        tapZones = if (enabled) ReaderTapZones.FullScreenNext else ReaderTapZones.Defaults,
    )

    fun withTapZones(zones: ReaderTapZones): ReaderPreferences = copy(
        fullScreenTapNext = zones.isFullScreenNext,
        tapZones = zones,
    )

    /** 墨水屏开启时冻结阅读配色；关闭后才接受主题编辑结果。 */
    fun withReaderAppearance(next: ReaderAppearance): ReaderPreferences =
        if (inkMode) this else copy(appearance = next)
}

private fun Float.requireWithin(range: ClosedFloatingPointRange<Float>, label: String) {
    require(isFinite() && this in range) { "$label 必须在 ${range.start} 到 ${range.endInclusive} 之间" }
}
