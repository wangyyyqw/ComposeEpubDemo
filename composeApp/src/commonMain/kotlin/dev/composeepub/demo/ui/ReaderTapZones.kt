package dev.composeepub.demo.ui

internal enum class ReaderTapAction(val label: String, val xmlValue: String) {
    PreviousPage("上一页", "previous-page"),
    NextPage("下一页", "next-page"),
    Menu("菜单", "menu"),
    None("无动作", "none"),
}

internal enum class ReaderTapZone(val label: String) {
    TopLeft("左上"), TopCenter("上中"), TopRight("右上"),
    CenterLeft("左中"), Center("正中"), CenterRight("右中"),
    BottomLeft("左下"), BottomCenter("下中"), BottomRight("右下"),
}

/** Row-major actions over the complete reader paper, not just its text viewport. */
internal data class ReaderTapZones(val actions: List<ReaderTapAction>) {
    init {
        require(actions.size == ReaderTapZone.entries.size) { "点击区域必须恰好包含九个动作" }
    }

    fun actionAt(xFraction: Float, yFraction: Float): ReaderTapAction {
        val column = (xFraction * 3).toInt().coerceIn(0, 2)
        val row = (yFraction * 3).toInt().coerceIn(0, 2)
        return actions[row * 3 + column]
    }

    fun actionAt(index: Int): ReaderTapAction = actions[index]

    val isFullScreenNext: Boolean get() = actions == FullScreenNext.actions

    fun withAction(index: Int, action: ReaderTapAction): ReaderTapZones =
        copy(actions = actions.toMutableList().also { it[index] = action })

    fun cycleAction(index: Int): ReaderTapZones = withAction(index, when (actionAt(index)) {
        ReaderTapAction.PreviousPage -> ReaderTapAction.NextPage
        ReaderTapAction.NextPage -> ReaderTapAction.Menu
        ReaderTapAction.Menu -> ReaderTapAction.None
        ReaderTapAction.None -> ReaderTapAction.PreviousPage
    })

    companion object {
        val Defaults = ReaderTapZones(listOf(
            ReaderTapAction.PreviousPage, ReaderTapAction.PreviousPage, ReaderTapAction.NextPage,
            ReaderTapAction.PreviousPage, ReaderTapAction.Menu, ReaderTapAction.NextPage,
            ReaderTapAction.PreviousPage, ReaderTapAction.NextPage, ReaderTapAction.NextPage,
        ))

        val FullScreenNext = ReaderTapZones(List(9) { index ->
            if (index == 4) ReaderTapAction.Menu else ReaderTapAction.NextPage
        })

        fun legacyFallback(fullScreenNext: Boolean): ReaderTapZones = if (fullScreenNext) FullScreenNext else
            ReaderTapZones(List(3) { listOf(
                ReaderTapAction.PreviousPage, ReaderTapAction.Menu, ReaderTapAction.NextPage,
            ) }.flatten())
    }
}
