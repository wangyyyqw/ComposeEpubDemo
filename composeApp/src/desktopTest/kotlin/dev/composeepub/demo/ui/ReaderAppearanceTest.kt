package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReaderAppearanceTest {
    @Test
    fun `新默认白天白纸并保持内置色值和排序`() {
        val appearance = ReaderAppearance()
        assertEquals(ReaderColorMode.Light, appearance.mode)
        assertEquals("white", appearance.resolve(false).id)
        assertEquals("white", appearance.resolve(true).id)
        assertEquals(listOf("white", "sepia", "pink", "green", "paper", "bamboo", "mist"), ReaderColorThemes.day.map { it.id })
        assertEquals(listOf("black", "warm", "inkblue", "moss", "plum"), ReaderColorThemes.night.map { it.id })
        assertEquals(0xFFFDF2E3u, ReaderColorThemes.day[1].background)
        assertEquals(0xFFBABDB7u, ReaderColorThemes.night[0].text)
        assertTrue(ReaderColorThemes.day.none { it.isDark })
        assertTrue(ReaderColorThemes.night.all { it.isDark })
    }

    @Test
    fun `同亮度保留系统模式跨亮度切换且日夜分别记忆`() {
        val appearance = ReaderAppearance(mode = ReaderColorMode.System).select("sepia", false)
        assertEquals(ReaderColorMode.System, appearance.mode)
        assertEquals("black", appearance.resolve(true).id)
        val night = appearance.select("warm", false)
        assertEquals(ReaderColorMode.Dark, night.mode)
        assertEquals("warm", night.resolve(false).id)
        val day = night.copy(mode = ReaderColorMode.Light)
        assertEquals("sepia", day.resolve(true).id)
        assertEquals("warm", day.copy(mode = ReaderColorMode.Dark).resolve(false).id)
    }

    @Test
    fun `自定义编辑跨亮度原子修复日夜引用并保持列表追加顺序`() {
        val first = ReaderColorTheme("custom:first", "浅色", 0xFFFFFFFFu, 0xFF222222u)
        val second = first.copy(id = "custom:second", name = "第二个")
        val appearance = ReaderAppearance().saveCustom(first, false).saveCustom(second, false)
        val dark = appearance.saveCustom(first.copy(background = 0xFF000000u), false)
        assertEquals(listOf("custom:second", "custom:first"), dark.customThemes.map { it.id })
        assertEquals("custom:first", dark.nightThemeId)
        assertEquals("custom:second", dark.dayThemeId)
        assertEquals(ReaderColorMode.Dark, dark.mode)
        val light = dark.saveCustom(first, false)
        assertEquals("black", light.nightThemeId)
        assertEquals("custom:first", light.dayThemeId)
        assertEquals(ReaderColorMode.Light, light.mode)
        assertEquals("white", light.deleteCustom(first.id, false).resolve(false).id)
    }

    @Test
    fun `损坏标识引用和重复主题在模型边界拒绝`() {
        val theme = ReaderColorTheme("custom:a", "甲", 0xFFFFFFFFu, 0xFF333333u)
        assertFailsWith<IllegalArgumentException> { theme.copy(id = "bad id") }
        assertFailsWith<IllegalArgumentException> { theme.copy(name = "\n") }
        assertFailsWith<IllegalArgumentException> { ReaderAppearance(themeId = "missing") }
        assertFailsWith<IllegalArgumentException> { ReaderAppearance(dayThemeId = "black") }
        assertFailsWith<IllegalArgumentException> { ReaderAppearance(customThemes = listOf(theme, theme)) }
        assertFailsWith<IllegalArgumentException> { ReaderAppearance(customThemes = listOf(theme.copy(id = "white"))) }
        assertEquals(0xFFAABBCCu, parseReaderRgb("#aabbcc"))
        assertEquals(null, parseReaderRgb("#abc"))
    }

    @Test
    fun `排版默认恢复保留外观系统变化不改变CSS与纸面几何`() {
        val appearance = ReaderAppearance().select("warm", false)
        val preferences = ReaderPreferences(fontSizePx = 24f, paragraphSpacingPx = 20f, appearance = appearance)
        assertEquals(ReaderPreferences(appearance = appearance), preferences.resetTypography())
        val system = preferences.copy(appearance = ReaderAppearance(mode = ReaderColorMode.System))
        assertEquals(preferences.readerStyle(), system.readerStyle())
        assertEquals(preferences.margins, system.margins)
        val day = system.appearance.resolve(false).materialColors()
        val night = system.appearance.resolve(true).materialColors()
        assertFalse(day.surface == night.surface)
        assertEquals(ReaderColorThemes.day.first().palette.background, day.surface)
        assertEquals(ReaderColorThemes.night.first().palette.background, night.surface)
    }

    @Test
    fun `墨水屏派生黑白绘制调色板但关闭后恢复独立保存的自定义主题`() {
        val custom = ReaderAppearance().saveCustom(
            ReaderColorTheme("custom:paper", "自定义纸色", 0xFFFDF2E3u, 0xFF223344u), false,
        )
        val ink = ReaderPreferences(appearance = custom, inkMode = true)
        assertEquals(custom, ink.appearance)
        assertEquals(Color.White, ink.readerPalette(false).background)
        assertEquals(Color.Black, ink.readerPalette(false).text)
        assertTrue(ink.readerPalette(false).inkMode)

        val restored = ink.copy(inkMode = false)
        assertEquals(custom, restored.appearance)
        assertEquals(custom.resolve(false).palette, restored.readerPalette(false))
        assertFalse(restored.readerPalette(false).inkMode)
        assertEquals(ink.readerStyle(), restored.readerStyle())
    }

    @Test
    fun `墨水屏冻结外观变更且关闭后恢复主题编辑`() {
        val first = ReaderAppearance().select("sepia", false)
        val second = first.select("pink", false)
        val ink = ReaderPreferences(appearance = first, inkMode = true)
        assertEquals(ink, ink.withReaderAppearance(second))
        assertEquals(second, ink.copy(inkMode = false).withReaderAppearance(second).appearance)
        assertEquals(first, ink.appearance)

        assertEquals(Color.White, ReaderInkColorScheme.surface)
        assertEquals(Color.Black, ReaderInkColorScheme.onSurface)
        assertEquals(Color.Black, ReaderInkColorScheme.primary)
        assertEquals(Color.White, ReaderInkColorScheme.onPrimary)
        assertEquals(Color.Black, ReaderInkColorScheme.outlineVariant)
        assertEquals(Color.White, ReaderInkColorScheme.surfaceContainerLowest)
        assertEquals(Color.White, ReaderInkColorScheme.surfaceContainerLow)
        assertEquals(Color.White, ReaderInkColorScheme.surfaceContainer)
        assertEquals(Color.White, ReaderInkColorScheme.surfaceContainerHigh)
        assertEquals(Color.White, ReaderInkColorScheme.surfaceContainerHighest)
    }
}
