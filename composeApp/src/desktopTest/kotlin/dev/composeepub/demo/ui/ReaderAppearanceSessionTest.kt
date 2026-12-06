package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.prepareReaderPagePaint
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame

class ReaderAppearanceSessionTest {
    @Test
    fun `正式存储到会话日夜系统及自定义绘制复用原分页和CFI且不发布位置`() {
        val entries = progressBookEntries(listOf("<p>${"原文 ABCD ".repeat(80)}</p>"), "body,p { margin:0 }")
        withEpubBook(entries) { book -> runBlocking {
            val directory = Files.createTempDirectory("reader-theme-session-").toString().toPath()
            val job = Job(coroutineContext[Job])
            val fonts = BookFonts { null }
            val resolver = createFontFamilyResolver()
            val positions = mutableListOf<String>()
            val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job),
                onPositionChanged = positions::add)
            try {
                val measurer = TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)
                reader.setViewport(IntSize(180, 100), measurer, ReaderPreferences().readerStyle())
                withTimeout(5_000) { while (reader.pageAt(PageTarget(0, 3)) == null) delay(1) }
                reader.commit(PageTarget(0, 2))
                assertSame(reader.pageAt(PageTarget(0, 2)), reader.currentPage)
                verifyPaintChanges(reader, measurer, positions, ReaderPreferencesStore(directory))
                verifyInkRepaintOnly(reader, positions, ReaderPreferencesStore(directory))
            } finally {
                job.cancelAndJoin()
                fonts.close()
                FileSystem.SYSTEM.deleteRecursively(directory)
            }
        } }
    }

    private suspend fun verifyPaintChanges(reader: ReaderSession, measurer: TextMeasurer, positions: List<String>, store: ReaderPreferencesStore) {
        val page = assertNotNull(reader.currentPage)
        val neighbor = assertNotNull(reader.pageAt(PageTarget(0, 3)))
        val cfi = reader.currentCfi
        val percent = reader.readingPercent
        val version = reader.navigationVersion
        val published = positions.toList()
        val custom = ReaderAppearance().saveCustom(ReaderColorTheme("custom:a", "纸", 0xFFFDF2E3u, 0xFF223344u), false)
        for ((appearance, systemDark) in listOf(ReaderAppearance() to false, ReaderAppearance() to true,
            ReaderAppearance(mode = ReaderColorMode.Dark) to false, custom to false)) {
            store.save(ReaderPreferences(appearance = appearance))
            val preferences = store.load().preferences
            val palette = preferences.appearance.resolve(systemDark).palette
            val paint = prepareReaderPagePaint(page, palette)
            val nextPaint = prepareReaderPagePaint(neighbor, palette)
            assertEquals(paint.palette, nextPaint.palette)
            reader.setViewport(IntSize(180, 100), measurer, preferences.readerStyle())
            assertSame(page, reader.currentPage)
            assertSame(neighbor, reader.pageAt(PageTarget(0, 3)))
            assertEquals(cfi, reader.currentCfi)
            assertEquals(percent, reader.readingPercent)
            assertEquals(version, reader.navigationVersion)
            assertEquals(published, positions)
        }
    }

    private suspend fun verifyInkRepaintOnly(reader: ReaderSession, positions: List<String>, store: ReaderPreferencesStore) {
        val page = assertNotNull(reader.currentPage)
        val neighbor = assertNotNull(reader.pageAt(PageTarget(0, 3)))
        val cfi = reader.currentCfi
        val percent = reader.readingPercent
        val version = reader.navigationVersion
        val published = positions.toList()
        val custom = ReaderAppearance().saveCustom(
            ReaderColorTheme("custom:ink-test", "保留主题", 0xFFFDF2E3u, 0xFF223344u), false,
        )

        for (enabled in listOf(true, false)) {
            val preferences = ReaderPreferences(appearance = custom, inkMode = enabled)
            store.save(preferences)
            val loaded = store.load().preferences
            val palette = loaded.readerPalette(false)
            prepareReaderPagePaint(page, palette)
            assertEquals(custom, loaded.appearance)
            assertEquals(enabled, palette.inkMode)
            assertEquals(if (enabled) androidx.compose.ui.graphics.Color.White else custom.resolve(false).palette.background,
                palette.background)
            assertEquals(if (enabled) androidx.compose.ui.graphics.Color.Black else custom.resolve(false).palette.text,
                palette.text)
            assertSame(page, reader.currentPage)
            assertSame(neighbor, reader.pageAt(PageTarget(0, 3)))
            assertEquals(cfi, reader.currentCfi)
            assertEquals(percent, reader.readingPercent)
            assertEquals(version, reader.navigationVersion)
            assertEquals(published, positions)
        }
    }
}
