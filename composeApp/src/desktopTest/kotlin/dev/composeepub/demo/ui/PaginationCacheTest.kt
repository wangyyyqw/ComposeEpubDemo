package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubArchiveFile
import dev.composeepub.demo.position.ReaderPosition
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubFont
import dev.composeepub.engine.EpubImageOptions
import dev.composeepub.engine.EpubPaginationCacheOptions
import dev.composeepub.engine.desktopEpubEngine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PaginationCacheTest {
    @Test
    fun 默认关闭且没有稳定内容版本时不写磁盘() = fixture { file, directory ->
        val base = desktopEpubEngine(directory / "images")
        val options = EpubPaginationCacheOptions(directory)
        val cached = base.withPaginationCache(options)
        assertFailsWith<IllegalArgumentException> { EpubPaginationCacheOptions(directory, -1) }
        base.complete(file)
        cached.complete(file, " ")
        cached.complete(file, null)
        cached.withPaginationCache(EpubPaginationCacheOptions(directory, 0)).complete(file)
        assertTrue(records(directory).isEmpty())
    }

    @Test
    fun 冷开回放真实页界并按页首定位且不存正文和原文路径() = fixture { file, directory ->
        val options = EpubPaginationCacheOptions(directory)
        val saved = engine(options).complete(file)
        val path = records(directory).single()
        val cached = assertNotNull(ChapterPaginationStore(options).read(path.name.substringBefore('.').decodeHex()))
        assertEquals(saved.count, cached.count)
        assertEquals(2, cached.target(saved.position.cfi, null, null))
        assertEquals(0, cached.target(null, null, 0.0))
        assertEquals(saved.count - 1, cached.target(null, null, 1.0))
        val raw = FileSystem.SYSTEM.read(path) { readByteString() }
        assertEquals(-1, raw.indexOf("正文不得外泄".encodeUtf8()))
        assertEquals(-1, raw.indexOf(saved.position.cfi.encodeUtf8()))
        assertEquals(saved, engine(options).complete(file, resume = saved.position, replay = true))
        assertEquals(listOf(path), records(directory))
    }

    @Test
    fun 截断损坏及错配记录回退正常分页并在关书前修复() = fixture { file, directory ->
        val options = EpubPaginationCacheOptions(directory)
        val engine = engine(options)
        val saved = engine.complete(file)
        val path = records(directory).single()
        val key = path.name.substringBefore('.').decodeHex()
        val store = ChapterPaginationStore(options)
        engine.complete(file, "另一个版本")
        val other = records(directory).single { it != path }
        val mismatched = FileSystem.SYSTEM.read(other) { readByteArray() }
        val bytes = FileSystem.SYSTEM.read(path) { readByteArray() }
        bytes[0] = (bytes[0].toInt() xor 1).toByte()
        for (broken in listOf(mismatched, bytes, bytes.copyOf(4))) {
            FileSystem.SYSTEM.write(path) { write(broken) }
            assertNull(store.read(key))
            assertEquals(saved, engine.complete(file, resume = saved.position, replay = false))
            assertNotNull(store.read(key))
        }
        assertFalse(FileSystem.SYSTEM.list(assertNotNull(path.parent)).any { it.name.endsWith(".part") })
    }

    @Test
    fun 内容版本与窗口尺寸隔离且按预算淘汰旧记录() = fixture { file, directory ->
        val engine = engine(EpubPaginationCacheOptions(directory))
        engine.complete(file)
        val first = records(directory).single()
        engine.complete(file, "另一个版本")
        engine.complete(file, width = 230)
        assertEquals(3, records(directory).size)
        val bytes = assertNotNull(FileSystem.SYSTEM.metadata(first).size)
        engine(EpubPaginationCacheOptions(directory, bytes)).complete(file)
        assertEquals(listOf(first), records(directory))
    }

    @Test
    fun 同名字体由可用变为缺失后丢弃旧索引() = fixture(css = "p { font-family: CacheTest }") { file, directory ->
        val options = EpubPaginationCacheOptions(directory)
        val supplied = engine(options).withFonts(listOf(EpubFont("CacheTest") { syntheticTrueTypeFont() }))
        val first = supplied.complete(file)
        assertEquals(first, supplied.complete(file, replay = true))
        val key = records(directory).single().name.substringBefore('.').decodeHex()
        val store = ChapterPaginationStore(options)
        val before = assertNotNull(store.read(key)).layout
        val missing = engine(options).withFonts(listOf(EpubFont("CacheTest") { null }))
        val fallback = missing.complete(file, replay = false)
        assertFalse(before == assertNotNull(store.read(key)).layout)
        assertEquals(fallback, missing.complete(file, replay = true))
        assertEquals(1, records(directory).size)
    }

    @Test
    fun 暗色媒体与浅色使用独立索引() = fixture { file, directory ->
        val engine = engine(EpubPaginationCacheOptions(directory))
        engine.complete(file)
        engine.withBook(file, contentRevision = "原书") { reader ->
            val measurer = TextMeasurer(reader.fontResolver, Density(1f), LayoutDirection.Ltr)
            reader.setEpubContentSize(IntSize(180, 160), measurer, null, 1f, null, dark = true)
            reader.pagePublications.first { !reader.currentChapterPending }
            assertEquals(0, reader.replayedPageCount)
        }
        assertEquals(2, records(directory).size)
    }

    @Test
    fun 硬换行来源回退通用定位仍能恢复相同位置() = fixture(prefix = "<p>首行<br/>第二行</p>") { file, directory ->
        val engine = engine(EpubPaginationCacheOptions(directory))
        val saved = engine.complete(file)
        assertEquals(saved, engine.complete(file, resume = saved.position, replay = false))
    }

    private fun records(directory: Path) =
        FileSystem.SYSTEM.listOrNull(directory / "chapter-pagination-v1").orEmpty().filter { it.name.endsWith(".pagination") }

    private fun engine(options: EpubPaginationCacheOptions) =
        desktopEpubEngine(options.directory / "images").withPaginationCache(options)
            .withFonts(emptyList()).withImages(EpubImageOptions())

    private data class Saved(val count: Int, val position: ReaderPosition)

    private suspend fun EpubEngine.complete(
        file: Path, revision: String? = "原书", width: Int = 180, resume: ReaderPosition? = null,
        replay: Boolean? = null,
    ) = withBook(file, initialPosition = resume, contentRevision = revision) { reader ->
        reader.layout(width, 160)
        reader.pagePublications.first { !reader.currentChapterPending }
        val count = assertNotNull(reader.currentChapterPageCount)
        assertTrue(count > 3)
        if (replay != null) assertEquals(if (replay) count else 0, reader.replayedPageCount)
        if (resume == null) reader.commit(PageTarget(0, 2))
        assertEquals(2, reader.currentPageIndex)
        Saved(count, assertNotNull(reader.currentPosition))
    }

    private fun fixture(css: String = "", prefix: String = "", test: suspend (Path, Path) -> Unit) {
        val body = (1..18).joinToString("") { "<p>正文不得外泄。第 ${it} 段的内容用于检查跨页恢复。</p>" }
        withEpubArchiveFile(progressBookEntries(listOf(prefix + body), css)) { file ->
            val directory = displayBoxCacheDirectory()
            try {
                runBlocking { withTimeout(15_000) { test(file, directory) } }
            } finally {
                removeDisplayBoxCache(directory)
            }
        }
    }
}
