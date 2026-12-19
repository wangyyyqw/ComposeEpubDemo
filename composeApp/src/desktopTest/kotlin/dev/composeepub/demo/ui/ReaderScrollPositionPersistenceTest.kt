package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.library.BookEntry
import dev.composeepub.demo.library.LibraryStore
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.position.ReaderPageHint
import dev.composeepub.demo.position.ReaderPosition
import dev.composeepub.demo.position.progressBookEntries
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 正式 Picker、书库 XML 与会话之间保存真实连续切片偏移，不替换生产存储回调。 */
class ReaderScrollPositionPersistenceTest {
    @Test
    fun `37点25像素与同行新偏移均真实落盘且关书立即保存后原样冷开`() = withScrollLibrary { fixture ->
        val book = fixture.import(scrollPositionEntries())
        val reader = fixture.open(book)
        reader.stageScrollPosition(0, 2, 37.25f, reader.navigationVersion)
        val first = assertNotNull(reader.currentPosition)
        assertEquals(37.25f, first.pageHint?.scrollOffset)
        assertNotNull(first.pageHint?.layoutFingerprint)
        reader.flushScrollPosition()
        fixture.awaitSaved(book.id, first)

        reader.stageScrollPosition(0, 2, 37.75f, reader.navigationVersion)
        val latest = assertNotNull(reader.currentPosition)
        assertEquals(first.cfi, latest.cfi, "小于一像素的位移仍属于同一可见行")
        assertSame(first.pageHint?.layoutFingerprint, latest.pageHint?.layoutFingerprint)
        assertEquals(37.75f, latest.pageHint?.scrollOffset)
        fixture.closeReader()
        assertEquals(latest, reader.currentPosition, "取消后只保存最后确认快照")
        val disk = LibraryStore(fixture.directory).books().single()
        assertEquals(latest.pageHint, disk.pageHint)
        assertTrue(fixture.indexXml().contains("scrollOffset=\"37.75\""))
        val reopened = fixture.open(disk)
        assertEquals(latest.cfi, reopened.readingCfi)
        assertEquals(37.75f, reopened.scrollRestorePosition?.offset)
        assertEquals(latest.pageHint, reopened.currentPosition?.pageHint)
        reopened.stageScrollPosition(0, 2, 37.95f, reopened.navigationVersion)
        val nearby = assertNotNull(reopened.currentPosition)
        assertEquals(latest.cfi, nearby.cfi)
        assertEquals(37.95f, nearby.pageHint?.scrollOffset, "显式用户stage不能因接近恢复目标而丢失精度")
        reopened.flushScrollPosition()
        fixture.awaitSaved(book.id, nearby)
        assertTrue(fixture.indexXml().contains("scrollOffset=\"37.95\""))
    }

    @Test
    fun `短书恢复钳制只改变可见位置而反复关书不降低已保存偏移`() = withScrollLibrary { fixture ->
        val book = fixture.import(scrollPositionEntries(short = true))
        val size = IntSize(200, 300)
        val reader = fixture.open(book, size)
        assertTrue(reader.scrollPages.sumOf { it.segment.extent.toDouble() } < size.height)
        reader.stageScrollPosition(0, 0, 37.25f, reader.navigationVersion)
        val saved = assertNotNull(reader.currentPosition)
        fixture.closeReader()
        repeat(2) {
            val reopened = fixture.open(LibraryStore(fixture.directory).books().single(), size)
            val target = assertNotNull(reopened.scrollRestorePosition)
            assertEquals(37.25f, target.offset)
            assertTrue(reopened.acknowledgeScrollRestore(target.copy(offset = 0f), target))
            assertNotEquals(saved.cfi, reopened.currentCfi)
            assertEquals(saved.cfi, reopened.readingCfi)
            assertEquals(saved, reopened.currentPosition)
            reopened.flushScrollPosition()
            fixture.closeReader()
            assertEquals(saved.pageHint, LibraryStore(fixture.directory).books().single().pageHint)
        }
    }

    @Test
    fun `颜色不改变精确指纹而尺寸实变和换书不会沿用旧像素目标`() = withScrollLibrary { fixture ->
        val book = fixture.import(scrollPositionEntries())
        val reader = fixture.open(book)
        reader.stageScrollPosition(0, 2, 37.25f, reader.navigationVersion)
        val saved = assertNotNull(reader.currentPosition)
        val page = reader.currentPage
        val version = reader.navigationVersion
        fixture.applyPreferences(reader, scrollPositionPreferences.copy(appearance = ReaderAppearance(mode = ReaderColorMode.Dark)))
        assertEquals(version, reader.navigationVersion)
        assertSame(page, reader.currentPage)
        assertEquals(saved, reader.currentPosition)
        fixture.closeReader()

        val resized = fixture.open(LibraryStore(fixture.directory).books().single(), IntSize(130, 120))
        assertEquals(saved.cfi, resized.readingCfi)
        assertNotEquals(37.25f, resized.scrollRestorePosition?.offset)
        assertNotEquals(saved.pageHint?.layoutFingerprint, resized.currentPosition?.pageHint?.layoutFingerprint)
        val previousVersion = resized.navigationVersion
        val previousPage = resized.scrollPages.first()
        assertNotNull(resized.sourcePageForScroll(previousPage))
        fixture.applyPreferences(resized, scrollPositionPreferences.copy(fontSizePx = 20f))
        awaitScrollPosition { resized.currentChapterPageCount != null }
        assertNull(resized.sourcePageForScroll(previousPage), "重排后同一页号不能复用旧切片")
        val resizedPosition = resized.currentPosition
        resized.stageScrollPosition(0, 0, 1f, previousVersion)
        assertEquals(resizedPosition, resized.currentPosition, "旧代次不覆盖新布局")
        fixture.closeReader()

        val other = fixture.import(scrollPositionEntries(short = true), "other.epub")
        val next = fixture.open(other.copy(cfi = saved.cfi, pageHint = saved.pageHint))
        assertNotEquals(book.id, other.id)
        assertNotEquals(37.25f, next.scrollRestorePosition?.offset)
        assertEquals(other.id, next.currentPosition?.pageHint?.contentRevision)
    }

    @Test
    fun `同大小不同真实字体字节使冷开精确指纹失效且读取释放次数保持`() = withScrollLibrary { fixture ->
        val firstFont = syntheticTrueTypeFont()
        val secondFont = scrollPositionNarrowFont(firstFont)
        assertEquals(firstFont.size, secondFont.size)
        assertFalse(firstFont.contentEquals(secondFont))
        val book = fixture.import(scrollPositionEntries(applicationFont = true))
        val first = ScrollPositionFonts(firstFont)
        val reader = fixture.open(book, platform = first.platform)
        reader.stageScrollPosition(0, 2, 37.25f, reader.navigationVersion)
        val saved = assertNotNull(reader.currentPosition)
        fixture.closeReader()
        assertEquals(1, first.reads.get())
        assertEquals(1, first.releases.get())

        val second = ScrollPositionFonts(secondFont)
        val reopened = fixture.open(LibraryStore(fixture.directory).books().single(), platform = second.platform)
        assertEquals(saved.cfi, reopened.readingCfi)
        assertNotEquals(saved.pageHint?.layoutFingerprint, reopened.currentPosition?.pageHint?.layoutFingerprint)
        assertNotEquals(37.25f, reopened.scrollRestorePosition?.offset)
        fixture.closeReader()
        assertEquals(1, second.reads.get(), "身份计算不能重新读取应用字体")
        assertEquals(1, second.releases.get(), "身份计算不延长 lease")
    }

    @Test
    fun `页号必须真实覆盖且坏偏移旧v14指纹与异修订均仅沿CFI恢复`() = withScrollLibrary { fixture ->
        val book = fixture.import(scrollPositionEntries())
        val reader = fixture.open(book)
        reader.stageScrollPosition(0, 2, 37.25f, reader.navigationVersion)
        val saved = assertNotNull(reader.currentPosition)
        val hint = assertNotNull(saved.pageHint)
        // 此夹具在 v14、200×120、默认无书内字体环境下写入的真实布局身份。
        val oldV14 = "33b36611d7b1228f06cb90c541b18fa6f1a99162a76b7669af9c4fc0e093acd6"
        assertNotEquals(oldV14, hint.layoutFingerprint, "字号关键字比例变化必须使旧像素布局身份失效")
        fixture.closeReader()
        val withoutHint = fixture.open(book.copy(cfi = saved.cfi, pageHint = null))
        val fallback = assertNotNull(withoutHint.scrollRestorePosition)
        assertNotEquals(37.25f, fallback.offset)
        fixture.closeReader()

        val unusable = listOf(
            hint.copy(pageIndex = 0),
            hint.copy(pageIndex = Int.MAX_VALUE),
            hint.copy(contentRevision = "其他修订"),
            hint.copy(layoutFingerprint = "旧布局"),
            hint.copy(layoutFingerprint = oldV14),
            hint.copy(layoutFingerprint = null),
            hint.copy(scrollOffset = -1f),
            hint.copy(scrollOffset = Float.NaN),
            hint.copy(scrollOffset = Float.POSITIVE_INFINITY),
            hint.copy(scrollOffset = Float.MAX_VALUE),
        )
        for (invalid in unusable) {
            val reopened = fixture.open(book.copy(cfi = saved.cfi, pageHint = invalid))
            assertEquals(saved.cfi, reopened.readingCfi, "损坏提示不能损伤原文CFI：$invalid")
            val actual = assertNotNull(reopened.scrollRestorePosition)
            assertEquals(fallback.pageIndex, actual.pageIndex)
            assertEquals(fallback.offset, actual.offset, "不满足精确恢复合同应沿CFI：$invalid")
            fixture.closeReader()
        }
    }

    @Test
    fun `精确冷开即使前缀来源已发布也等完整字体依赖并拒绝旧恢复代次`() = withScrollLibrary { fixture ->
        val book = fixture.import(scrollPositionEntries(tailGate = true))
        val gate = ScrollPositionFontGate()
        val fonts = ScrollPositionFonts(syntheticTrueTypeFont(), gate = gate)
        val first = fixture.open(book, platform = fonts.platform)
        first.stageScrollPosition(0, 0, 37.25f, first.navigationVersion)
        val saved = assertNotNull(first.currentPosition)
        fixture.closeReader()
        gate.enabled = true

        val waiting = fixture.open(LibraryStore(fixture.directory).books().single(), platform = fonts.platform, complete = false)
        withTimeout(5_000) { gate.started.await() }
        awaitScrollPosition { waiting.pageAt(PageTarget(0, 0)) != null }
        val prefix = waiting.scrollPages
        assertNull(waiting.currentPage, "已发布页含CFI也不能在字体依赖未冻结时采用像素偏移")
        assertNull(waiting.scrollRestorePosition)
        gate.release.countDown()
        awaitScrollPosition { waiting.currentChapterPageCount != null }
        val complete = waiting.scrollPages
        assertTrue(complete.size > prefix.size)
        for ((i, page) in prefix.withIndex()) {
            if (i == prefix.lastIndex && page.segment.content.tailTextTrim > 0f) {
                assertTrue(complete[i].segment.extent > page.segment.extent)
                assertNull(waiting.sourcePageForScroll(page))
            } else assertSame(page.segment, complete[i].segment)
        }
        assertEquals(saved.cfi, waiting.readingCfi)
        val target = assertNotNull(waiting.scrollRestorePosition)
        assertEquals(37.25f, target.offset)
        waiting.navigate(ReaderNavigationTarget.Cfi("无效CFI"))
        assertFalse(waiting.acknowledgeScrollRestore(target, target))
        assertEquals(37.25f, waiting.currentPosition?.pageHint?.scrollOffset)
    }

    @Test
    fun `旧v1至v5和损坏偏移保留CFI且CFI旧保存仍清提示`() = withScrollLibrary { fixture ->
        val book = fixture.import(scrollPositionEntries())
        val cfi = "epubcfi(/6/2!/4/2/1:7)"
        val hint = ReaderPageHint(2, book.id, "layout", 37.25f)
        fixture.library.saveProgress(book.id, cfi, pageHint = hint)
        val xml = fixture.indexXml()
        for (raw in listOf("37.25", "-1", "NaN", "Infinity", "bad")) {
            FileSystem.SYSTEM.write(fixture.directory / "index.xml") { writeUtf8(xml.replace("37.25", raw)) }
            val disk = LibraryStore(fixture.directory).books().single()
            assertEquals(cfi, disk.cfi)
            assertEquals(2, disk.pageHint?.pageIndex)
            assertEquals(if (raw == "37.25") 37.25f else null, disk.pageHint?.scrollOffset)
        }
        for (version in 1..5) {
            val legacy = xml.replace(" scrollOffset=\"37.25\"", "").replace("version=\"5\"", "version=\"$version\"")
            val compatible = if (version == 1) legacy.substringBefore("<shelf") + "</library>" else legacy
            FileSystem.SYSTEM.write(fixture.directory / "index.xml") { writeUtf8(compatible) }
            assertEquals(cfi, LibraryStore(fixture.directory).books().single().cfi)
            assertNull(LibraryStore(fixture.directory).books().single().pageHint?.scrollOffset)
        }
        fixture.library.saveProgress(book.id, cfi, pageHint = hint.copy(scrollOffset = Float.NaN))
        assertNull(LibraryStore(fixture.directory).books().single().pageHint?.scrollOffset)
        fixture.library.saveProgress(book.id, cfi)
        assertNull(LibraryStore(fixture.directory).books().single().pageHint)
    }

    @Test
    fun `同行偏移仅通知完整快照而String回调不重复且非法导航保留精确目标`() = withEpubBook(scrollPositionEntries()) { book ->
        runBlocking {
            val job = Job(coroutineContext[Job])
            val fonts = BookFonts { null }
            val resolver = createFontFamilyResolver()
            val legacy = mutableListOf<String>()
            val complete = mutableListOf<ReaderPosition>()
            val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job),
                onPositionChanged = legacy::add, contentRevision = "same", onReadingPositionChanged = complete::add)
            try {
                reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
                reader.setViewport(scrollPositionViewport, TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr), scrollPositionPreferences.readerStyle())
                awaitScrollPosition { reader.currentChapterPageCount != null }
                val beforeLegacy = legacy.toList()
                val beforeComplete = complete.size
                reader.stageScrollPosition(0, 0, 10.25f, reader.navigationVersion)
                reader.stageScrollPosition(0, 0, 10.75f, reader.navigationVersion)
                assertEquals(beforeComplete, complete.size)
                reader.flushScrollPosition()
                assertEquals(beforeLegacy, legacy, "同一首可见行不重复通知旧CFI回调")
                assertEquals(beforeComplete + 1, complete.size)
                assertEquals(10.75f, complete.last().pageHint?.scrollOffset)
                reader.navigate(ReaderNavigationTarget.Cfi("无效CFI"))
                assertEquals(10.75f, reader.scrollRestorePosition?.offset)
                assertEquals(complete.last(), reader.currentPosition)
            } finally { job.cancelAndJoin(); fonts.close() }
        }
    }
}

/** 仅使用修复前已有入口，能对旧产品执行相同的真实落盘与冷开合同。 */
class ReaderScrollPixelPublicContractTest {
    @Test
    fun `连续偏移37点25通过正式Picker保存到书库XML`() = withScrollLibrary { fixture ->
        val book = fixture.import(scrollPositionEntries())
        val reader = fixture.open(book)
        reader.stageScrollPosition(0, 2, 37.25f, reader.navigationVersion)
        reader.flushScrollPosition()
        fixture.closeReader()
        assertTrue(fixture.indexXml().contains("scrollOffset=\"37.25\""), "正式书库必须保存真实像素偏移")
    }

    @Test
    fun `关书前未手动flush的连续偏移在重新打开时精确恢复`() = withScrollLibrary { fixture ->
        val book = fixture.import(scrollPositionEntries())
        val reader = fixture.open(book)
        reader.stageScrollPosition(0, 2, 37.25f, reader.navigationVersion)
        fixture.closeReader()
        val reopened = fixture.open(LibraryStore(fixture.directory).books().single())
        assertEquals(37.25f, reopened.scrollRestorePosition?.offset, "关书须合并最后stage并恢复真实像素目标")
    }
}

private val scrollPositionViewport = IntSize(200, 120)
private val scrollPositionPreferences = ReaderPreferences(fontSizePx = 16f, lineHeightMultiplier = 1.5f, paragraphSpacingPx = 0f)

private class ScrollPositionLibrary(val directory: Path, scope: CoroutineScope) {
    val library = LibraryStore(directory)
    val picker = ReaderPicker(scope, library, { null }, directory / "images", ReaderPreferencesStore(directory))
    private var measurer: TextMeasurer? = null
    private var viewport = scrollPositionViewport
    private val defaultPlatform = ReaderFontPlatform({ createFontFamilyResolver() }) { error("没有书内字体") }

    suspend fun import(entries: Map<String, ByteArray>, name: String = "input.epub"): BookEntry {
        val path = directory.parent!! / name
        ZipOutputStream(Files.newOutputStream(java.nio.file.Path.of(path.toString()))).use { zip ->
            for ((entry, bytes) in entries) { zip.putNextEntry(ZipEntry(entry)); zip.write(bytes); zip.closeEntry() }
        }
        return library.importBook(path)
    }

    suspend fun open(
        book: BookEntry, size: IntSize = scrollPositionViewport,
        platform: ReaderFontPlatform = defaultPlatform, complete: Boolean = true,
    ): ReaderSession {
        picker.open(book, platform)
        awaitScrollPosition { picker.session != null }
        val reader = assertNotNull(picker.session)
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        viewport = size
        measurer = TextMeasurer(reader.fontResolver, Density(1f), LayoutDirection.Ltr)
        reader.setViewport(size, assertNotNull(measurer), scrollPositionPreferences.readerStyle())
        if (complete) {
            awaitScrollPosition { reader.currentChapterPageCount != null }
            assertNotNull(reader.currentPage)
        }
        return reader
    }

    fun applyPreferences(reader: ReaderSession, preferences: ReaderPreferences) =
        reader.setViewport(viewport, assertNotNull(measurer), preferences.readerStyle())

    suspend fun closeReader() {
        picker.leave()
        awaitScrollPosition { picker.shelf.loading == null }
        assertNull(picker.session)
    }

    suspend fun awaitSaved(id: String, position: ReaderPosition) = awaitScrollPosition {
        library.books().first { it.id == id }.let { it.cfi == position.cfi && it.pageHint == position.pageHint }
    }

    fun indexXml() = FileSystem.SYSTEM.read(directory / "index.xml") { readUtf8() }
}

private fun withScrollLibrary(test: suspend (ScrollPositionLibrary) -> Unit) = runBlocking {
    val root = Files.createTempDirectory("scroll-position-persistence-").toString().toPath()
    val job = Job(coroutineContext[Job])
    val fixture = ScrollPositionLibrary(root / "library", CoroutineScope(coroutineContext + job))
    try {
        fixture.picker.loadLibrary()
        awaitScrollPosition { fixture.picker.shelf.ready && fixture.picker.shelf.loading == null }
        test(fixture)
    } finally { fixture.picker.close(); job.cancelAndJoin(); FileSystem.SYSTEM.deleteRecursively(root) }
}

private suspend fun awaitScrollPosition(condition: suspend () -> Boolean) = withTimeout(5_000) {
    while (!condition()) delay(1)
}

private fun scrollPositionEntries(short: Boolean = false, applicationFont: Boolean = false, tailGate: Boolean = false): Map<String, ByteArray> {
    val text = if (short) "<p>短行一</p><p>短行二</p><p>短行三</p>" else "<p>${"ABCDEFGHIJ ".repeat(240)}</p>"
    val tail = if (tailGate) "<p style='font-family:Gate;font-style:italic'>后文字体闸门</p>" else ""
    val style = "html,body,p{margin:0;padding:0} p{font-family:${if (applicationFont) "宋体" else "monospace"};font-size:16px;line-height:24px;text-align:left}" +
        if (tailGate) "@font-face{font-family:Gate;src:url(gate.ttf);font-style:italic}" else ""
    return progressBookEntries(listOf(text + tail), style).toMutableMap().apply {
        if (tailGate) {
            this["OPS/gate.ttf"] = syntheticTrueTypeFont()
            this["OPS/book.opf"] = getValue("OPS/book.opf").decodeToString().replace("</manifest>",
                "<item id='gate' href='gate.ttf' media-type='font/ttf'/></manifest>").encodeToByteArray()
        }
    }
}

private class ScrollPositionFontGate {
    @Volatile var enabled = false
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    private val entered = AtomicBoolean()
    fun await() {
        if (!enabled || !entered.compareAndSet(false, true)) return
        started.complete(Unit)
        check(release.await(5, TimeUnit.SECONDS)) { "精确恢复测试未释放后文字体" }
    }
}

private class ScrollPositionFonts(bytes: ByteArray, gate: ScrollPositionFontGate? = null) {
    val reads = AtomicInteger()
    val releases = AtomicInteger()
    private val supply = ApplicationFontSupply(listOf(ApplicationFontAsset("same.ttf", "builtin_song", 400, FontStyle.Normal,
        bytes.size.toLong(), bytes.toByteString().sha256().hex()))) { reads.incrementAndGet(); bytes }
    val platform = ReaderFontPlatform({ createFontFamilyResolver() }, applicationFonts = supply) { request ->
        if (request.style == FontStyle.Italic) gate?.await()
        val font = request.inMemory(::Font)
        LoadedBookFont(font.font) { font.release(); releases.incrementAndGet() }
    }
}

/** 保留原 sfnt 长度，改变真实 advance 并重算校验，验证字节数不能充当字体身份。 */
private fun scrollPositionNarrowFont(original: ByteArray): ByteArray {
    val bytes = original.copyOf()
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
    val tables = (0 until buffer.getShort(4).toInt()).associate { index ->
        val entry = 12 + index * 16
        bytes.copyOfRange(entry, entry + 4).decodeToString() to entry
    }
    val hmtx = tables.getValue("hmtx")
    val start = buffer.getInt(hmtx + 8)
    for (offset in start until start + buffer.getInt(hmtx + 12) step 4)
        buffer.putShort(offset, (buffer.getShort(offset).toInt() / 2).toShort())
    val head = buffer.getInt(tables.getValue("head") + 8)
    buffer.putInt(head + 8, 0)
    for (entry in tables.values) buffer.putInt(entry + 4,
        scrollPositionChecksum(bytes, buffer.getInt(entry + 8), buffer.getInt(entry + 12)).toInt())
    buffer.putInt(head + 8, (0xb1b0afbaL - scrollPositionChecksum(bytes, 0, bytes.size)).toInt())
    return bytes
}

private fun scrollPositionChecksum(bytes: ByteArray, offset: Int, length: Int): Long =
    (0 until length step 4).sumOf { start ->
        (0..3).fold(0L) { sum, index -> (sum shl 8) or (bytes.getOrElse(offset + start + index) { 0 }.toLong() and 255) }
    } and 0xffffffffL
