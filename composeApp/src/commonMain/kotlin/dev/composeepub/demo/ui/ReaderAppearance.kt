package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.composeepub.demo.layout.ReaderPaintPalette
import kotlin.random.Random

internal enum class ReaderColorMode { System, Light, Dark }

/** 只保存本段已消费的纸色与字色，不夹带排版或背景图设置。 */
internal data class ReaderColorTheme(val id: String, val name: String, val background: UInt, val text: UInt) {
    init {
        require(id.isNotBlank() && id.none { it.isWhitespace() || it.code < 32 }) { "主题标识无效" }
        require(name.isNotBlank() && name.none { it.code < 32 }) { "主题名称不能为空或含控制字符" }
    }

    val isDark: Boolean get() = Color(background.toInt()).luminance() < .35f
    val palette: ReaderPaintPalette get() = ReaderPaintPalette(Color(background.toInt()), Color(text.toInt()))
}

internal object ReaderColorThemes {
    val day = listOf(
        ReaderColorTheme("white", "白", 0xFFFFFFFFu, 0xFF333333u),
        ReaderColorTheme("sepia", "米黄", 0xFFFDF2E3u, 0xFF333333u),
        ReaderColorTheme("pink", "粉", 0xFFFCE8EAu, 0xFF333333u),
        ReaderColorTheme("green", "浅绿", 0xFFDCEBE1u, 0xFF333333u),
        ReaderColorTheme("paper", "暖纸", 0xFFFFFBEBu, 0xFF1C1917u),
        ReaderColorTheme("bamboo", "青竹", 0xFFF2F7EEu, 0xFF1C1917u),
        ReaderColorTheme("mist", "晨雾", 0xFFF4F6F8u, 0xFF1C1917u),
    )
    val night = listOf(
        ReaderColorTheme("black", "纯黑", 0xFF000000u, 0xFFBABDB7u),
        ReaderColorTheme("warm", "暖黑", 0xFF17140Fu, 0xFFE7E1D7u),
        ReaderColorTheme("inkblue", "墨蓝", 0xFF10151Fu, 0xFFE7E1D7u),
        ReaderColorTheme("moss", "苔绿", 0xFF10170Fu, 0xFFE7E1D7u),
        ReaderColorTheme("plum", "紫檀", 0xFF17111Au, 0xFFE7E1D7u),
    )
    val all = day + night
}

/** 新安装默认白天白纸；已保存的系统模式和日夜各自主题仍按原选择恢复。 */
internal data class ReaderAppearance(
    val mode: ReaderColorMode = ReaderColorMode.Light,
    val themeId: String = "white",
    val dayThemeId: String = "white",
    val nightThemeId: String = "black",
    val customThemes: List<ReaderColorTheme> = emptyList(),
) {
    init {
        require(customThemes.all { it.id.startsWith("custom:") }) { "自定义主题标识无效" }
        require(customThemes.map { it.id }.distinct().size == customThemes.size) { "自定义主题标识重复" }
        requireNotNull(find(themeId)) { "所选主题不存在" }
        require(find(dayThemeId)?.isDark == false) { "日间主题无效" }
        require(find(nightThemeId)?.isDark == true) { "夜间主题无效" }
    }

    fun find(id: String): ReaderColorTheme? = customThemes.firstOrNull { it.id == id }
        ?: ReaderColorThemes.all.firstOrNull { it.id == id }

    fun resolve(systemDark: Boolean): ReaderColorTheme {
        val dark = when (mode) { ReaderColorMode.System -> systemDark; ReaderColorMode.Dark -> true; ReaderColorMode.Light -> false }
        val selected = requireNotNull(find(themeId))
        return if (selected.isDark == dark) selected else requireNotNull(find(if (dark) nightThemeId else dayThemeId))
    }

    fun select(id: String, systemDark: Boolean): ReaderAppearance {
        val theme = requireNotNull(find(id)) { "所选主题不存在" }
        val nextMode = if (theme.isDark == resolve(systemDark).isDark) mode
            else if (theme.isDark) ReaderColorMode.Dark else ReaderColorMode.Light
        return copy(mode = nextMode, themeId = id,
            dayThemeId = if (theme.isDark) dayThemeId else id, nightThemeId = if (theme.isDark) id else nightThemeId)
    }

    /** 快捷日夜切换保留日夜各自的自定义主题，不改排版或跟随系统之外的偏好。 */
    fun toggleNight(systemDark: Boolean): ReaderAppearance {
        val dark = !resolve(systemDark).isDark
        return copy(mode = if (dark) ReaderColorMode.Dark else ReaderColorMode.Light,
            themeId = if (dark) nightThemeId else dayThemeId)
    }

    fun saveCustom(theme: ReaderColorTheme, systemDark: Boolean): ReaderAppearance {
        val dark = resolve(systemDark).isDark
        return copy(
            mode = if (theme.isDark == dark) mode else if (theme.isDark) ReaderColorMode.Dark else ReaderColorMode.Light,
            themeId = theme.id,
            dayThemeId = if (!theme.isDark) theme.id else if (dayThemeId == theme.id) "white" else dayThemeId,
            nightThemeId = if (theme.isDark) theme.id else if (nightThemeId == theme.id) "black" else nightThemeId,
            customThemes = customThemes.filterNot { it.id == theme.id } + theme,
        )
    }

    fun deleteCustom(id: String, systemDark: Boolean): ReaderAppearance {
        val fallback = if (resolve(systemDark).isDark) "black" else "white"
        return copy(themeId = if (themeId == id) fallback else themeId,
            dayThemeId = if (dayThemeId == id) "white" else dayThemeId,
            nightThemeId = if (nightThemeId == id) "black" else nightThemeId,
            customThemes = customThemes.filterNot { it.id == id })
    }
}

/** 墨水屏仅派生阅读绘制调色板；已选主题仍原样保存在偏好中。 */
internal fun ReaderPreferences.readerPalette(systemDark: Boolean): ReaderPaintPalette =
    if (inkMode) ReaderPaintPalette(Color.White, Color.Black, inkMode = true)
    else appearance.resolve(systemDark).palette

internal fun newReaderThemeId(): String = "custom:${Random.nextLong().toULong().toString(16)}"
