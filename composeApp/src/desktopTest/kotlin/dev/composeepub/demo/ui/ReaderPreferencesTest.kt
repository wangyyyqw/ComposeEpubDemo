package dev.composeepub.demo.ui

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM

class ReaderPreferencesTest {
    @Test
    fun `未保存时使用冻结默认值且不创建文件`() = withDirectory { directory ->
        val snapshot = ReaderPreferencesStore(directory / "new").load()
        assertEquals(ReaderPreferences(17f, 1.6f, ReaderContentMargins(20f, 16f, 20f, 16f)), snapshot.preferences)
        assertNull(snapshot.error)
        assertFalse(FileSystem.SYSTEM.exists(directory / "new"))
    }

    @Test
    fun `分数字号行高和四侧独立边距完整往返并在重建后保留`() = withDirectory { directory ->
        val preferences = ReaderPreferences(17.5f, 1.75f, ReaderContentMargins(3.25f, 7.5f, 21.75f, 59.5f), 13.5f)
        val store = ReaderPreferencesStore(directory)
        assertEquals(preferences, store.save(preferences))
        assertEquals(ReaderPreferencesSnapshot(preferences), store.load())
        assertEquals(ReaderPreferencesSnapshot(preferences), ReaderPreferencesStore(directory).load())
        assertFalse(FileSystem.SYSTEM.exists(directory / "reader-preferences.xml.tmp"))
    }

    @Test
    fun `设置模型在输入边界拒绝非有限和越界值`() {
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 11.9f, 32.1f)) {
            assertFailsWith<IllegalArgumentException> { ReaderPreferences(fontSizePx = value) }
        }
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -.1f, 40.1f)) {
            assertFailsWith<IllegalArgumentException> { ReaderPreferences(paragraphSpacingPx = value) }
        }
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, 1.19f, 3.01f)) {
            assertFailsWith<IllegalArgumentException> { ReaderPreferences(lineHeightMultiplier = value) }
        }
        for (value in listOf(Float.NaN, Float.NEGATIVE_INFINITY, -0.1f, 48.1f)) {
            assertFailsWith<IllegalArgumentException> { ReaderContentMargins(left = value) }
            assertFailsWith<IllegalArgumentException> { ReaderContentMargins(right = value) }
        }
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, -0.1f, 60.1f)) {
            assertFailsWith<IllegalArgumentException> { ReaderContentMargins(top = value) }
            assertFailsWith<IllegalArgumentException> { ReaderContentMargins(bottom = value) }
        }
    }

    @Test
    fun `四侧零值和所有范围端点都是合法偏好`() = withDirectory { directory ->
        val store = ReaderPreferencesStore(directory)
        val minimum = ReaderPreferences(12f, 1.2f, ReaderContentMargins(0f, 0f, 0f, 0f), 0f)
        val maximum = ReaderPreferences(32f, 3f, ReaderContentMargins(48f, 60f, 48f, 60f), 40f)
        for (preferences in listOf(minimum, maximum)) {
            store.save(preferences)
            assertEquals(ReaderPreferencesSnapshot(preferences), ReaderPreferencesStore(directory).load())
        }
    }

    @Test
    fun `截断错误根未知版本和非法数值显式恢复默认且保留原文件`() = withDirectory { directory ->
        val valid = preferencesXml()
        val broken = listOf(
            valid.removeSuffix("/>"),
            valid.replace("reader-preferences", "wrong-root"),
            valid.replace("version=\"1\"", "version=\"2\""),
            valid.replace("font-size=\"17\"", "font-size=\"NaN\""),
            valid.replace("line-height=\"1.6\"", "line-height=\"Infinity\""),
            valid.replace("left=\"20\"", "left=\"-1\""),
            valid.replace("top=\"16\"", "top=\"61\""),
            valid.replace(" right=\"20\"", ""),
            valid.replace("/>", "><unexpected/></reader-preferences>"),
        )
        for (xml in broken) {
            FileSystem.SYSTEM.write(directory / "reader-preferences.xml") { writeUtf8(xml) }
            val snapshot = ReaderPreferencesStore(directory).load()
            assertEquals(ReaderPreferences(), snapshot.preferences)
            assertNotNull(snapshot.error)
            assertEquals(xml, FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() })
        }
    }

    @Test
    fun `读取失败显式报错并且随后用户恢复默认可以替换损坏文件`() = withDirectory { directory ->
        FileSystem.SYSTEM.write(directory / "reader-preferences.xml") { writeUtf8("<broken>") }
        val store = ReaderPreferencesStore(directory)
        assertNotNull(store.load().error)
        store.save(ReaderPreferences())
        assertNull(store.load().error)
        assertEquals(ReaderPreferencesSnapshot(), ReaderPreferencesStore(directory).load())
    }

    @Test
    fun `原子替换失败不发布新缓存或磁盘偏好并清理临时文件`() = withDirectory { directory ->
        var failPublish = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failPublish) throw IOException("模拟存储已满")
                super.atomicMove(source, target)
            }
        }
        val store = ReaderPreferencesStore(directory, files)
        val previous = ReaderPreferences(19f, 1.8f, ReaderContentMargins(4f, 6f, 8f, 10f), 7f)
        store.save(previous)
        val originalXml = FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() }
        failPublish = true
        assertFailsWith<IOException> { store.save(ReaderPreferences()) }
        assertEquals(ReaderPreferencesSnapshot(previous), store.load())
        assertEquals(ReaderPreferencesSnapshot(previous), ReaderPreferencesStore(directory).load())
        assertEquals(originalXml, FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() })
        assertFalse(FileSystem.SYSTEM.exists(directory / "reader-preferences.xml.tmp"))
    }

    @Test
    fun `并发完整保存串行提交且缓存与重建后的磁盘状态一致`() = withDirectory { directory ->
        val store = ReaderPreferencesStore(directory)
        val choices = (12..32).map { size ->
            ReaderPreferences(size.toFloat(), 1.6f, ReaderContentMargins(size.toFloat(), 16f, 44f - size, 16f))
        }
        choices.map { preferences -> async(Dispatchers.IO) { store.save(preferences) } }.awaitAll()
        val snapshot = store.load()
        assertTrue(snapshot.preferences in choices)
        assertEquals(snapshot, ReaderPreferencesStore(directory).load())
        assertFalse(FileSystem.SYSTEM.exists(directory / "reader-preferences.xml.tmp"))
    }

    @Test
    fun `遗留临时文件不影响已提交读取且下次保存清理临时文件`() = withDirectory { directory ->
        val store = ReaderPreferencesStore(directory)
        store.save(ReaderPreferences())
        FileSystem.SYSTEM.write(directory / "reader-preferences.xml.tmp") { writeUtf8("<partial>") }
        assertEquals(ReaderPreferencesSnapshot(), ReaderPreferencesStore(directory).load())
        store.save(ReaderPreferences(fontSizePx = 22f))
        assertFalse(FileSystem.SYSTEM.exists(directory / "reader-preferences.xml.tmp"))
        assertEquals(22f, ReaderPreferencesStore(directory).load().preferences.fontSizePx)
    }

    @Test
    fun `旧v1缺少段距读取默认十且不静默改写原文件`() = withDirectory { directory ->
        val xml = preferencesXml()
        FileSystem.SYSTEM.write(directory / "reader-preferences.xml") { writeUtf8(xml) }
        val snapshot = ReaderPreferencesStore(directory).load()
        assertNull(snapshot.error)
        assertEquals(10f, snapshot.preferences.paragraphSpacingPx)
        assertEquals(xml, FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() })
    }

    @Test
    fun `新段距属性损坏或越界显式恢复并保留原字节`() = withDirectory { directory ->
        for (value in listOf("", "bad", "NaN", "Infinity", "-1", "40.1")) {
            val xml = preferencesXml().replace("/>", " paragraph-spacing=\"$value\"/>")
            FileSystem.SYSTEM.write(directory / "reader-preferences.xml") { writeUtf8(xml) }
            val snapshot = ReaderPreferencesStore(directory).load()
            assertEquals(ReaderPreferences(), snapshot.preferences)
            assertNotNull(snapshot.error)
            assertEquals(xml, FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() })
        }
    }

    private fun withDirectory(test: suspend kotlinx.coroutines.CoroutineScope.(Path) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("reader-preferences-test-").toString().toPath()
        try { test(directory) } finally { FileSystem.SYSTEM.deleteRecursively(directory) }
    }
}

private fun preferencesXml(): String = """<reader-preferences version="1" font-size="17" line-height="1.6" left="20" top="16" right="20" bottom="16"/>"""
