package dev.composeepub.demo.ui

import androidx.compose.ui.text.font.Font
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import java.io.ByteArrayInputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidApplicationFontFilesTest {
    @Test
    fun `打包字体按EOF读全并接受不准确的容量提示和短读`() {
        val bytes = ByteArray(17000) { it.toByte() }
        for (hint in listOf(0, bytes.size - 1, bytes.size, bytes.size + 1)) {
            val input = object : ByteArrayInputStream(bytes) {
                override fun available() = hint
                override fun read(destination: ByteArray, offset: Int, length: Int): Int =
                    super.read(destination, offset, minOf(length, 113))
            }
            assertContentEquals(bytes, input.use { it.readBundledFontBytes() }, "容量提示 $hint")
        }
    }

    @Test
    fun `应用工作副本保留到最后lease且只删除工作副本`() {
        val directory = Files.createTempDirectory("application-font-files").toFile()
        val bytes = applicationSfnt(1)
        val input = directory.resolve("input.ttf").apply { writeBytes(bytes) }
        val supply = ApplicationFontSupply(listOf(applicationAsset(bytes))) {
            input.inputStream().use { it.readBundledFontBytes() }
        }
        val fonts = BookFonts(supply) { request -> cacheBookFont(directory, request.bytes) { Font(1, request.weight, request.style) } }
        try {
            val chapter = StyledChapter(StyledElement("body", emptyMap(), CssStyle(), emptyList()), listOf(
                CssFontFace("书内宋声明", listOf(CssFontSource.Local("宋体"), CssFontSource.Resource("不能读.ttf"))),
            ))
            val leases = List(2) { fonts.chapterLease(chapter) { error("不能读EPUB") } }
            leases.forEach { assertNotNull(it.resolve(listOf("书内宋声明"))) }
            assertEquals("书内宋声明", leases.first().resolutions.single().locals.single().family)
            assertEquals(FontSourceDomain.Application, leases.first().sourceBytes.keys.single().domain)
            val files = directory.listFiles().orEmpty().filter { it.name.startsWith("reader-font-") }
            assertEquals(1, files.size)
            assertContentEquals(bytes, files.single().readBytes())
            leases.first().close()
            assertTrue(files.single().exists())
            leases.last().close()
            assertTrue(!files.single().exists())
            assertContentEquals(bytes, input.readBytes())
        } finally { fonts.close(); directory.deleteRecursively() }
    }

    @Test
    fun `坏资源不写工作副本且平台创建失败立即清理`() {
        val directory = Files.createTempDirectory("application-font-files-failed").toFile()
        val bytes = applicationSfnt(1)
        val chapter = StyledChapter(StyledElement("body", emptyMap(), CssStyle(), emptyList()), emptyList())
        for (badInput in listOf(true, false)) {
            val supply = ApplicationFontSupply(listOf(applicationAsset(bytes))) {
                ByteArrayInputStream(if (badInput) applicationSfnt(2) else bytes).use { it.readBundledFontBytes() }
            }
            val fonts = BookFonts(supply) { request ->
                try { cacheBookFont(directory, request.bytes) { error("平台不支持") } } catch (_: IllegalStateException) { null }
            }
            try {
                val lease = fonts.chapterLease(chapter) { null }
                assertNull(lease.resolve(emptyList()))
                assertTrue(lease.sourceBytes.isEmpty())
                assertTrue(directory.listFiles().orEmpty().isEmpty())
                lease.close()
            } finally { fonts.close() }
        }
        directory.deleteRecursively()
    }
}
