package dev.composeepub.demo.ui

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM

class ReaderReferencePreferencesTest {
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
