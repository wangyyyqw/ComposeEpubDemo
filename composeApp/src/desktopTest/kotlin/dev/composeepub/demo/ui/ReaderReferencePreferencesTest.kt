package dev.composeepub.demo.ui

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM

class ReaderReferencePreferencesTest {
    @Test
    fun `恢复全部默认通过一次变更持久化且保留自定义主题资源`() = runBlocking {
        val directory = Files.createTempDirectory("reader-reference-reset").toString().toPath()
        val day = ReaderColorTheme("custom:day", "自定义日间", 0xFFFFF6DDu, 0xFF333333u)
        val night = ReaderColorTheme("custom:night", "自定义夜间", 0xFF101010u, 0xFFCCCCCCu)
        val selected = ReaderPreferences(
            fontSizePx = 28f,
            lineHeightMultiplier = 2.2f,
            margins = ReaderContentMargins(2f, 3f, 4f, 5f),
            paragraphSpacingPx = 24f,
            appearance = ReaderAppearance(ReaderColorMode.Dark, night.id, day.id, night.id, listOf(day, night)),
            fullScreenTapNext = true,
            tapZones = ReaderTapZones.FullScreenNext,
            keepScreenOn = true,
            volumeKeyPaging = true,
            cornerInfo = ReaderCornerInfo(
                ReaderCornerContent.Hidden,
                ReaderCornerContent.BookTitle,
                ReaderCornerContent.ChapterPage,
                ReaderCornerContent.Hidden,
            ),
            showDeviceStatus = false,
            readingLayoutMode = ReadingLayoutMode.ContinuousScroll,
            inkMode = true,
        )
        val defaults = ReaderPreferences(appearance = ReaderAppearance(customThemes = listOf(day, night)))
        val store = ReaderPreferencesStore(directory)
        var changes = 0
        var saveJob: Job? = null
        try {
            var committed: ReaderPreferences? = null
            restoreDefaultReaderSettings(selected) { changed ->
                changes++
                committed = changed
                saveJob = launch { store.save(changed) }
            }

            assertEquals(1, changes)
            assertEquals(defaults, committed)
            requireNotNull(saveJob).join()
            assertEquals(ReaderPreferencesSnapshot(defaults), store.load())
            assertEquals(ReaderColorMode.Light, defaults.appearance.mode)
            assertEquals("white", defaults.appearance.themeId)
            assertEquals("white", defaults.appearance.dayThemeId)
            assertEquals("black", defaults.appearance.nightThemeId)
            assertEquals(listOf(day, night), defaults.appearance.customThemes)
            assertFalse(defaults.inkMode)
            assertEquals(ReadingLayoutMode.Paged, defaults.readingLayoutMode)
        } finally { FileSystem.SYSTEM.deleteRecursively(directory) }
    }

    @Test
    fun `旧XML显式排版系统模式及自定义配色不被新默认覆盖`() = runBlocking {
        val directory = Files.createTempDirectory("reader-reference-legacy").toString().toPath()
        val path = directory / "reader-preferences.xml"
        val xml = """<reader-preferences version="1" font-size="17.5" line-height="1.75" left="22" top="16" right="18" bottom="12"><corners top-left="book-title" bottom-right="hidden"/><appearance mode="system" theme="custom:old" day="custom:old" night="black"><theme id="custom:old" name="旧纸色" background="#FFFFF6DD" text="#FF333333"/></appearance></reader-preferences>"""
        try {
            FileSystem.SYSTEM.write(path) { writeUtf8(xml) }
            val snapshot = ReaderPreferencesStore(directory).load()
            assertNull(snapshot.error)
            assertEquals(17.5f, snapshot.preferences.fontSizePx)
            assertEquals(1.75f, snapshot.preferences.lineHeightMultiplier)
            assertEquals(ReaderContentMargins(22f, 16f, 18f, 12f), snapshot.preferences.margins)
            assertEquals(ReaderColorMode.System, snapshot.preferences.appearance.mode)
            assertEquals("custom:old", snapshot.preferences.appearance.resolve(false).id)
            assertEquals("black", snapshot.preferences.appearance.resolve(true).id)
            assertEquals(ReaderCornerContent.BookTitle, snapshot.preferences.cornerInfo.topLeft)
            assertEquals(ReaderCornerContent.Hidden, snapshot.preferences.cornerInfo.bottomRight)
            assertFalse(snapshot.preferences.showDeviceStatus)
            assertEquals(xml, FileSystem.SYSTEM.read(path) { readUtf8() })
        } finally { FileSystem.SYSTEM.deleteRecursively(directory) }
    }

    @Test
    fun `独立设备状态开关完整往返而非法布尔值不覆盖原文件`() = runBlocking {
        val directory = Files.createTempDirectory("reader-reference-status").toString().toPath()
        val path = directory / "reader-preferences.xml"
        try {
            for (visible in listOf(true, false)) {
                val selected = ReaderPreferences(showDeviceStatus = visible)
                ReaderPreferencesStore(directory).save(selected)
                assertEquals(ReaderPreferencesSnapshot(selected), ReaderPreferencesStore(directory).load())
            }
            val xml = FileSystem.SYSTEM.read(path) { readUtf8() }.replace("device-status=\"false\"", "device-status=\"unknown\"")
            FileSystem.SYSTEM.write(path) { writeUtf8(xml) }
            val snapshot = ReaderPreferencesStore(directory).load()
            assertTrue(snapshot.error != null)
            assertEquals(xml, FileSystem.SYSTEM.read(path) { readUtf8() })
        } finally { FileSystem.SYSTEM.deleteRecursively(directory) }
    }
}
