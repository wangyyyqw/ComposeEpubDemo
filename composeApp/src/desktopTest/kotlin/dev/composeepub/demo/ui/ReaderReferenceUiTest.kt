package dev.composeepub.demo.ui

import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderReferenceUiTest {
    @Test
    fun `新默认为白天白纸窄边距且恢复排版不覆盖其他偏好`() {
        val defaults = ReaderPreferences()
        assertEquals(20f, defaults.fontSizePx)
        assertEquals(1.6f, defaults.lineHeightMultiplier)
        assertEquals(ReaderContentMargins(10f, 8f, 10f, 8f), defaults.margins)
        assertEquals(ReaderColorMode.Light, defaults.appearance.mode)
        assertEquals("white", defaults.appearance.resolve(systemDark = true).id)
        assertTrue(defaults.showDeviceStatus)
        val selected = defaults.copy(fontSizePx = 28f, margins = ReaderContentMargins(2f, 3f, 4f, 5f),
            appearance = defaults.appearance.toggleNight(false), fullScreenTapNext = true, showDeviceStatus = false)
        assertEquals(selected.copy(fontSizePx = 20f, lineHeightMultiplier = 1.6f,
            margins = ReaderContentMargins(10f, 8f, 10f, 8f), paragraphSpacingPx = 10f), selected.resetTypography())
    }

    @Test
    fun `快捷日夜切换来回保留用户自定义日间与夜间主题`() {
        val day = ReaderColorTheme("custom:day", "日纸", 0xFFFFF6DDu, 0xFF333333u)
        val night = ReaderColorTheme("custom:night", "夜纸", 0xFF101010u, 0xFFCCCCCCu)
        val appearance = ReaderAppearance(ReaderColorMode.Light, day.id, day.id, night.id, listOf(day, night))
        val dark = appearance.toggleNight(systemDark = true)
        assertEquals(night, dark.resolve(false))
        assertEquals(ReaderColorMode.Dark, dark.mode)
        assertEquals(appearance, dark.toggleNight(systemDark = false))
    }

    @Test
    fun `底部三个设置入口分段独立且返回只退回菜单`() {
        val state = ReaderMenuState(emptyList())
        for ((open, section) in listOf(state::showTheme to ReaderSettingsSection.Theme,
            state::showTypography to ReaderSettingsSection.Typography, state::showSettings to ReaderSettingsSection.Controls)) {
            state.open()
            open()
            assertEquals(ReaderMenuLayer.Settings, state.layer)
            assertEquals(section, state.settingsSection)
            assertTrue(state.back())
            assertEquals(ReaderMenuLayer.Menu, state.layer)
            assertTrue(state.back())
            assertEquals(ReaderMenuLayer.Reading, state.layer)
        }
    }

    @Test
    fun `进度固定两位小数且无效值不造数`() {
        assertEquals("0.00%", readerProgressLabel(0.0))
        assertEquals("9.92%", readerProgressLabel(.0992))
        assertEquals("9.93%", readerProgressLabel(.09926))
        assertEquals("100.00%", readerProgressLabel(1.0))
        for (value in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, -.1, 1.1)) assertNull(readerProgressLabel(value))
    }

    @Test
    fun `章页只显示真实总页数而未知总数保留省略号`() {
        assertEquals("2/8", readerChapterPageLabel(2, 8))
        assertEquals("2/…", readerChapterPageLabel(2, null))
        assertEquals("2/…", readerChapterPageLabel(2, 1))
        assertNull(readerChapterPageLabel(null, 8))
        assertNull(readerChapterPageLabel(0, 8))
    }

    @Test
    fun `电量按真实比例换算且缺失数据保持未知`() {
        assertEquals(50, readerBatteryPercent(100, 200))
        assertEquals(0, readerBatteryPercent(0, 100))
        assertEquals(100, readerBatteryPercent(100, 100))
        for ((level, scale) in listOf(-1 to 100, 101 to 100, 0 to 0, 10 to -1)) assertNull(readerBatteryPercent(level, scale))
        assertNull(ReaderDeviceStatus("00:52").batteryPercent)
        assertNull(ReaderDeviceStatus("00:52").charging)
    }

    @Test
    fun `设备状态在隐藏全部四角时仍独立预留页脚且不改正文原点`() {
        val hidden = ReaderCornerInfo(ReaderCornerContent.Hidden, ReaderCornerContent.Hidden,
            ReaderCornerContent.Hidden, ReaderCornerContent.Hidden)
        assertFalse(hidden.hasFooter)
        val margins = ReaderContentMargins()
        val without = readerPaperGeometry(IntSize(400, 800), 1f, margins, hidden, showDeviceStatus = false)
        val withStatus = readerPaperGeometry(IntSize(400, 800), 1f, margins, hidden, showDeviceStatus = true)
        assertEquals(without.contentOrigin, withStatus.contentOrigin)
        assertEquals(IntSize(without.viewport.width, without.viewport.height - 24), withStatus.viewport)
    }
}
