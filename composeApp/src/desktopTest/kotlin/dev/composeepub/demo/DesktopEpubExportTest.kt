package dev.composeepub.demo

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopEpubExportTest {
    @Test
    fun 补后缀后按最终文件确认且取消不写入() = withFiles { source, target ->
        val selected = File(target.parentFile, "书")
        assertFalse(exportDesktopEpub(source, selected) { assertEquals(target, it); false })
        assertEquals("原有内容", target.readText())
        assertTrue(exportDesktopEpub(source, selected) { true })
        assertEquals(source.readText(), target.readText())
        assertFalse(selected.exists())
    }

    @Test
    fun 拒绝覆盖原书且复制失败保留已有文件并清理临时文件() = withFiles { source, target ->
        assertFailsWith<IOException> { exportDesktopEpub(source, source) { true } }
        assertEquals("书库内容", source.readText())
        val missing = File(target.parentFile, "不存在.epub")
        assertFailsWith<IOException> { exportDesktopEpub(missing, target) { true } }
        assertEquals("原有内容", target.readText())
        assertEquals(setOf(source, target), target.parentFile.listFiles()!!.toSet())
    }

    private fun withFiles(test: suspend (File, File) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("desktop-export-").toFile()
        try {
            val source = File(dir, "source.epub").apply { writeText("书库内容") }
            val target = File(dir, "书.epub").apply { writeText("原有内容") }
            test(source, target)
        } finally {
            dir.deleteRecursively()
        }
    }
}
