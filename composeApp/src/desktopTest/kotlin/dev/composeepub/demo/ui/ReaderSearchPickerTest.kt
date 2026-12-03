package dev.composeepub.demo.ui

import androidx.compose.ui.text.font.createFontFamilyResolver
import dev.composeepub.demo.library.BookEntry
import dev.composeepub.demo.library.LibraryStore
import dev.composeepub.demo.position.progressBookEntries
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReaderSearchPickerTest {
    @Test
    fun `正式Picker按阅读生命周期绑定搜索关书换书后旧控制器不能污染新书`() = runBlocking {
        val root = Files.createTempDirectory("reader-search-picker-").toString().toPath()
        val library = LibraryStore(root / "library")
        val job = Job(coroutineContext[Job])
        val picker = ReaderPicker(CoroutineScope(coroutineContext + job), library, { null }, root / "images", ReaderPreferencesStore(root))
        try {
            val first = importSearchBook(root, library, "first", "firstOnly")
            val second = importSearchBook(root, library, "second", "secondOnly")
            picker.loadLibrary()
            awaitSearch { picker.shelf.ready && picker.shelf.loading == null }
            picker.open(first, searchFontPlatform())
            awaitSearch { picker.session != null }
            val reader = assertNotNull(picker.session)
            val old = assertNotNull(picker.readerSearch)
            old.changeInput("Only")
            old.submit()
            awaitSearch { !old.state.searching }
            assertTrue(old.state.progress.results.single().context.contains("firstOnly"))
            assertSame(reader, picker.session)
            assertNull(reader.currentPage)
            val lateNavigations = mutableListOf<String>()
            old.select(old.state.progress.results.single(), lateNavigations::add)
            picker.leave()
            assertNull(picker.readerSearch)
            assertNull(picker.session)
            awaitSearch { picker.shelf.loading == null }
            picker.open(second, searchFontPlatform())
            awaitSearch { picker.session != null }
            val next = assertNotNull(picker.readerSearch)
            assertTrue(old !== next)
            old.changeInput("secondOnly")
            old.submit()
            next.changeInput("Only")
            next.submit()
            awaitSearch { !next.state.searching }
            assertTrue(next.state.progress.results.single().context.contains("secondOnly"))
            assertEquals("Only", old.state.query)
            assertTrue(old.state.progress.results.single().context.contains("firstOnly"))
            assertTrue(lateNavigations.isEmpty())
            picker.leave()
            awaitSearch { picker.shelf.loading == null }
            assertNull(picker.readerSearch)
        } finally { picker.leave(); job.cancelAndJoin(); FileSystem.SYSTEM.deleteRecursively(root) }
    }
}

private fun searchFontPlatform() = ReaderFontPlatform({ createFontFamilyResolver() }) { error("轻扫不应取得字体") }

private suspend fun importSearchBook(root: Path, library: LibraryStore, name: String, text: String): BookEntry {
    val path = root / "$name.epub"
    ZipOutputStream(Files.newOutputStream(java.nio.file.Path.of(path.toString()))).use { zip ->
        for ((entry, bytes) in progressBookEntries(listOf("<p>$text</p>"))) {
            zip.putNextEntry(ZipEntry(entry))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return library.importBook(path)
}
