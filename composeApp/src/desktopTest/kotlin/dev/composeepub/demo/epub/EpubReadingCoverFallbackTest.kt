package dev.composeepub.demo.epub

import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.openZip
import okio.Source

class EpubReadingCoverFallbackTest {
    @Test
    fun 阅读打开不扫后章公开打开仍发现书脊封面() = withEpubArchiveFile(
        progressBookEntries(listOf("<p>正文</p>", "<img src='cover.png'/>")).toMutableMap().apply {
            put("OPS/cover.png", byteArrayOf(1, 2, 3))
        },
    ) { file ->
        val reads = mutableListOf<String>()
        val zip = FileSystem.SYSTEM.openZip(file)
        val observed = object : ForwardingFileSystem(zip) {
            override fun source(file: Path): Source {
                val path = file.toString().trimStart('/')
                if (path.startsWith("OPS/chapter")) reads += path
                return super.source(file)
            }
        }
        val archive = CheckedArchive(observed)
        try {
            val readingPackage = readEpubPackage(
                archive, readEpubArchiveEntryNames(file), includeSpineCoverFallback = false,
            )
            assertNull(readingPackage.coverPath, "阅读包元数据不应预查书脊封面")
            assertEquals(emptyList(), reads, "阅读包解析不应解压任何后续章节")
        } finally { archive.close() }

        val readingBook = EpubBook.openForReading(file)
        try { assertNull(readingBook.coverPath, "阅读模式不需要兜底封面") }
        finally { readingBook.close() }

        val publicBook = EpubBook.open(file)
        try { assertEquals("OPS/cover.png", publicBook.coverPath, "公开打开仍应从书脊章节发现封面") }
        finally { publicBook.close() }
    }
}
