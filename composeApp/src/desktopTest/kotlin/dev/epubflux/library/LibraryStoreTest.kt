package dev.epubflux.library

import dev.epubflux.epub.EpubBook
import dev.epubflux.epub.EpubElement
import dev.epubflux.epub.EpubText
import dev.epubflux.position.ChapterCfiIndex
import dev.epubflux.position.DocumentPoint
import dev.epubflux.position.ReaderPageHint
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Buffer
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.ForwardingSource
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Source
import okio.SYSTEM

class LibraryStoreTest {
    @Test
    fun `新书库与原目录隔离且重启后可读`() = withDirectory { root ->
        val previous = root / "library"
        val original = LibraryStore(previous).importBook(writeBook(root / "old.epub", "原书", "作者"))
        val directory = epubFluxLibraryDirectory(root)
        assertEquals(root / "EpubFlux" / "library", directory)
        val store = LibraryStore(directory)
        assertTrue(store.books().isEmpty())
        val added = store.importBook(writeBook(root / "new.epub", "新书", "作者"))
        assertEquals(listOf(added), LibraryStore(directory).books())
        assertEquals(listOf(original), LibraryStore(previous).books())
    }

    @Test
    fun `旧书确实没有封面时只复核一次并在重启后保留结果`() = withDirectory { root ->
        val source = root / "plain.epub"
        ZipOutputStream(source.toFile().outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("chapter.xhtml"))
            zip.write("<html><body>正文</body></html>".encodeToByteArray())
        }
        val directory = root / "library"
        val entry = LibraryStore(directory).importBook(source)
        assertFalse(entry.hasCover)
        assertFalse(entry.needsCoverCheck)
        val index = directory / "index.xml"
        val xml = FileSystem.SYSTEM.read(index) { readUtf8() }
        FileSystem.SYSTEM.write(index) { writeUtf8(xml.replace("coverChecked=\"2\"", "coverChecked=\"true\"")) }
        val store = LibraryStore(directory)
        val old = store.books().single()
        assertTrue(old.needsCoverCheck)
        assertNull(store.cover(old))
        assertTrue(FileSystem.SYSTEM.read(index) { "coverChecked=\"2\"" in readUtf8() })
        assertEquals(entry, LibraryStore(directory).books().single())
    }

    @Test
    fun `旧索引误记无封面时书架补回原书封面并保留自定义信息和进度`() = withDirectory { root ->
        val directory = root / "library"
        val store = LibraryStore(directory)
        val entry = store.importBook(writeBook(root / "input.epub", "初始书名", "原作者"))
        store.updateBookMetadata(entry.id, "自定义书名", "自定义作者")
        store.saveProgress(entry.id, "epubcfi(/6/2!/4/2/1:2)")
        val expected = store.books().single()
        val index = directory / "index.xml"
        val xml = FileSystem.SYSTEM.read(index) { readUtf8() }
        FileSystem.SYSTEM.write(index) { writeUtf8(xml.replace("cover=\"true\"", "cover=\"false\"")) }
        FileSystem.SYSTEM.delete(directory / entry.id / "cover")
        val restarted = LibraryStore(directory)
        val old = restarted.books().single()
        assertFalse(old.hasCover)
        assertContentEquals(cover, restarted.cover(old))
        assertEquals(expected, LibraryStore(directory).books().single())
        assertContentEquals(cover, restarted.cover(old))
    }

    @Test
    fun `页号提示作为既有CFI可选属性保存且旧保存清除提示`() = withDirectory { root ->
        val directory = root / "library"
        val store = LibraryStore(directory)
        val book = store.importBook(writeBook(root / "input.epub", "页号", "作者"))
        val cfi = "epubcfi(/6/2!/4/2/1:7)"
        val hint = ReaderPageHint(3, book.id)
        store.saveProgress(book.id, cfi, pageHint = hint)
        assertEquals(book.copy(cfi = cfi, pageHint = hint), LibraryStore(directory).books().single())
        val xml = FileSystem.SYSTEM.read(directory / "index.xml") { readUtf8() }
        assertTrue(xml.contains("version=\"5\""))
        assertTrue(xml.contains("<cfi pageIndex=\"3\" contentRevision=\"${book.id}\">$cfi</cfi>"))
        store.saveProgress(book.id, cfi)
        assertNull(LibraryStore(directory).books().single().pageHint)
        assertEquals(cfi, LibraryStore(directory).books().single().cfi)
    }

    @Test
    fun `旧版本无提示和损坏提示都保留有效CFI及书库`() = withDirectory { root ->
        val directory = root / "library"
        val store = LibraryStore(directory)
        val book = store.importBook(writeBook(root / "input.epub", "旧位置", "作者"))
        val cfi = "epubcfi(/6/2!/4/2/1:7)"
        store.saveProgress(book.id, cfi)
        val index = directory / "index.xml"
        val xml = FileSystem.SYSTEM.read(index) { readUtf8() }
        for (version in 1..5) {
            val legacy = if (version == 1) xml.substringBefore("<shelf") + "</library>" else xml
            FileSystem.SYSTEM.write(index) { writeUtf8(legacy.replace("version=\"5\"", "version=\"$version\"")) }
            assertEquals(cfi, LibraryStore(directory).books().single().cfi)
            assertNull(LibraryStore(directory).books().single().pageHint)
        }
        for (attributes in listOf("pageIndex='-1' contentRevision='${book.id}'", "pageIndex='坏' contentRevision='${book.id}'",
            "pageIndex='1'", "pageIndex='1' contentRevision='${"0".repeat(64)}'", "contentRevision='${book.id}'")) {
            FileSystem.SYSTEM.write(index) { writeUtf8(xml.replace("<cfi>", "<cfi $attributes>")) }
            val restored = LibraryStore(directory).books().single()
            assertEquals(cfi, restored.cfi)
            assertNull(restored.pageHint, attributes)
        }
    }

    @Test
    fun `两本真实EPUB及封面进度在重建书库后保留且关闭阅读不删原书`() = withDirectory { root ->
        val first = writeBook(root / "first.epub", "甲 &amp; 乙", "作者甲")
        val second = writeBook(root / "second.epub", "第二本", "作者乙")
        val directory = root / "library"
        val store = LibraryStore(directory)
        val a = store.importBook(first)
        val b = store.importBook(second)
        assertEquals(FileSystem.SYSTEM.read(first) { readByteArray() }.toByteString().sha256().hex(), a.id)
        assertEquals("甲 & 乙", a.title)
        assertEquals("作者甲", a.author)
        assertContentEquals(cover, store.cover(a))
        val cfi = "epubcfi(/6/2[chapter^&id]!/4/2/1:7)"
        store.saveProgress(a.id, cfi)

        EpubBook.open(store.bookPath(a)).also { assertEquals("甲 & 乙", it.title) }.close()
        assertTrue(FileSystem.SYSTEM.exists(store.bookPath(a)))
        val restarted = LibraryStore(directory)
        assertEquals(listOf(b, a.copy(cfi = cfi)), restarted.books())
        assertContentEquals(cover, restarted.cover(a))
        assertTrue(FileSystem.SYSTEM.exists(first))
    }

    @Test
    fun `无效rootfile恢复书籍的空元数据原文和阅读位置在重启后保留`() = withDirectory { root ->
        val source = root / "recovered.epub"
        val text = "阶段56回退正文"
        val entries = mapOf(
            "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='../../outside.opf'/></rootfiles></container>",
            "OEBPS/content.opf" to "<package><metadata><title>不能采用的元数据</title></metadata></package>",
            "Text/chapter.xhtml" to "<html><head/><body><p>$text</p></body></html>",
        )
        ZipOutputStream(java.io.File(source.toString()).outputStream()).use { zip ->
            for ((name, value) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.encodeToByteArray())
                zip.closeEntry()
            }
        }
        val directory = root / "library"
        val store = LibraryStore(directory, now = { 100 })
        val entry = store.importBook(source)
        assertEquals("", entry.title)
        assertEquals("", entry.author)
        val cfi = "epubcfi(/6/2!/4/2/1:3)"
        val hint = ReaderPageHint(0, entry.id)
        store.saveProgress(entry.id, cfi, markRead = true, pageHint = hint)

        val restarted = LibraryStore(directory)
        val restored = restarted.books().single()
        assertEquals(entry.copy(cfi = cfi, pageHint = hint, lastReadAt = 100), restored)
        val book = EpubBook.open(restarted.bookPath(restored))
        try {
            assertEquals("", book.title)
            assertEquals("", book.author)
            val chapter = book.loadChapter(checkNotNull(book.chapterIndexForCfi(checkNotNull(restored.cfi))))
            val body = chapter.root.children[1] as EpubElement
            assertEquals(text, ((body.children.single() as EpubElement).children.single() as EpubText).text)
            assertEquals(DocumentPoint(listOf(1, 0, 0), 3), ChapterCfiIndex(chapter).resolve(cfi))
        } finally {
            book.close()
        }
    }

    @Test
    fun `索引保留空白书名原值但缺少元数据节点仍拒绝载入`() = withDirectory { root ->
        val directory = root / "library"
        val entry = LibraryStore(directory).importBook(writeBook(root / "input.epub", "原书名", "作者"))
        val index = directory / "index.xml"
        val xml = FileSystem.SYSTEM.read(index) { readUtf8() }
        FileSystem.SYSTEM.write(index) { writeUtf8(xml.replace("<title>原书名</title>", "<title>  &#x9; </title>")) }
        assertEquals("  \t ", LibraryStore(directory).books().single().title)
        for (missing in listOf("<title>原书名</title>", "<author>作者</author>")) {
            val damaged = xml.replace(missing, "")
            FileSystem.SYSTEM.write(index) { writeUtf8(damaged) }
            assertFailsWith<IOException> { LibraryStore(directory).books() }
            assertEquals(damaged, FileSystem.SYSTEM.read(index) { readUtf8() })
        }
        assertTrue(FileSystem.SYSTEM.exists(LibraryStore(directory).bookPath(entry)))
    }

    @Test
    fun `相同SHA去重并在首次和重复导入后都消费临时输入`() = withDirectory { root ->
        val first = writeBook(root / "input.epub", "同一本", "作者")
        val second = root / "another-name.epub"
        FileSystem.SYSTEM.copy(first, second)
        val store = LibraryStore(root / "library")
        var releases = 0
        val a = store.importBook(first, cleanup = { releases++; FileSystem.SYSTEM.delete(first) })
        val b = store.importBook(second, cleanup = { releases++; FileSystem.SYSTEM.delete(second) })
        assertEquals(a, b)
        assertEquals(2, releases)
        assertEquals(listOf(a), LibraryStore(root / "library").books())
        assertEquals(setOf(a.id, "index.xml"), FileSystem.SYSTEM.list(root / "library").map { it.name }.toSet())
    }

    @Test
    fun `坏书导入没有索引或半条目且消费临时输入`() = withDirectory { root ->
        val input = root / "broken.epub"
        FileSystem.SYSTEM.write(input) { writeUtf8("不是ZIP") }
        val directory = root / "library"
        val store = LibraryStore(directory)
        var released = false
        assertFailsWith<IOException> {
            store.importBook(input, cleanup = { released = true; FileSystem.SYSTEM.delete(input) })
        }
        assertTrue(released)
        assertTrue(store.books().isEmpty())
        assertTrue(FileSystem.SYSTEM.list(directory).isEmpty())
    }

    @Test
    fun `导入取消关闭输入清理暂存且不发布书籍`() = withDirectory { root ->
        val input = writeBook(root / "input.epub", "取消示例", "作者")
        val reading = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        var closed = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun source(file: Path): Source {
                val source = super.source(file)
                if (file != input) return source
                return object : ForwardingSource(source) {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        reading.complete(Unit)
                        check(release.await(5, TimeUnit.SECONDS))
                        return super.read(sink, byteCount)
                    }
                    override fun close() { closed = true; super.close() }
                }
            }
        }
        val store = LibraryStore(root / "library", files)
        var cleaned = false
        val importing = async { store.importBook(input, cleanup = { cleaned = true }) }
        try {
            withTimeout(5_000) { reading.await() }
        } finally {
            importing.cancel()
            release.countDown()
            importing.cancelAndJoin()
        }
        assertTrue(closed)
        assertTrue(cleaned)
        assertTrue(store.books().isEmpty())
        assertTrue(FileSystem.SYSTEM.list(root / "library").isEmpty())
    }

    @Test
    fun `索引原子替换失败保留旧书和进度并移除新书文件`() = withDirectory { root ->
        val directory = root / "library"
        var failPublish = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failPublish && target == directory / "index.xml") throw IOException("模拟存储已满")
                super.atomicMove(source, target)
            }
        }
        val store = LibraryStore(directory, files)
        val original = store.importBook(writeBook(root / "first.epub", "原书", "作者"))
        failPublish = true
        assertFailsWith<IOException> { store.importBook(writeBook(root / "second.epub", "新书", "作者")) }
        assertFailsWith<IOException> { store.saveProgress(original.id, "epubcfi(/4/2!/4/2/1:2)") }
        assertEquals(listOf(original), store.books())
        assertEquals(listOf(original), LibraryStore(directory).books())
        assertEquals(setOf(original.id, "index.xml"), FileSystem.SYSTEM.list(directory).map { it.name }.toSet())
    }

    @Test
    fun `损坏或未来版本索引不被空书库覆盖且失败仍释放临时输入`() = withDirectory { root ->
        val directory = root / "library"
        FileSystem.SYSTEM.createDirectories(directory)
        val input = writeBook(root / "input.epub", "新书", "作者")
        for (xml in listOf("<library version='1'><book>", "<library version='6'></library>", "<library version='2'><shelf grid='错误'/></library>")) {
            FileSystem.SYSTEM.write(directory / "index.xml") { writeUtf8(xml) }
            val store = LibraryStore(directory)
            var cleaned = false
            assertFailsWith<IOException> { store.importBook(input, cleanup = { cleaned = true }) }
            assertTrue(cleaned)
            assertEquals(xml, FileSystem.SYSTEM.read(directory / "index.xml") { readUtf8() })
            assertEquals(listOf("index.xml"), FileSystem.SYSTEM.list(directory).map { it.name })
        }
    }

    @Test
    fun `显示文件名不会覆盖暂存封面且重启清理未发布暂存`() = withDirectory { root ->
        val directory = root / "library"
        val entry = LibraryStore(directory).importBook(writeBook(root / "input.epub", "真实书名", "作者"), "cover")
        FileSystem.SYSTEM.createDirectories(directory / ".import-abandoned")
        FileSystem.SYSTEM.write(directory / ".import-abandoned" / "partial") { writeByte(1) }
        val restarted = LibraryStore(directory)
        assertEquals(listOf(entry), restarted.books())
        assertFalse(FileSystem.SYSTEM.exists(directory / ".import-abandoned"))
        assertContentEquals(cover, restarted.cover(entry))
        EpubBook.open(restarted.bookPath(entry)).close()
    }

    @Test
    fun `v1升级v5保留SHA封面CFI与旧索引次序且不补造时间`() = withDirectory { root ->
        val directory = root / "library"
        val store = LibraryStore(directory, now = { 100 })
        val a = store.importBook(writeBook(root / "a.epub", "旧书甲", "作者甲"))
        val b = store.importBook(writeBook(root / "b.epub", "旧书乙", "作者乙"))
        val cfi = "epubcfi(/6/2!/4/2/1:7)"
        FileSystem.SYSTEM.write(directory / "index.xml") {
            writeUtf8("""<library version="1">
                <book id="${b.id}" cover="true"><title>旧书乙</title><author>作者乙</author></book>
                <book id="${a.id}" cover="true"><title>旧书甲</title><author>作者甲</author><cfi>$cfi</cfi></book>
                </library>""".trimIndent())
        }
        val migrated = LibraryStore(directory, now = { 999 })
        val expected = listOf(b.copy(addedAt = null), a.copy(cfi = cfi, addedAt = null))
        assertEquals(expected, migrated.books())
        assertEquals(ShelfPreferences(), migrated.snapshot().preferences)
        val preferences = migrated.updatePreferences { it.copy(grid = false, pinnedIds = listOf(a.id)) }
        val restarted = LibraryStore(directory)
        assertEquals(LibrarySnapshot(expected, preferences), restarted.snapshot())
        assertTrue(FileSystem.SYSTEM.read(directory / "index.xml") { readUtf8() }.contains("version=\"5\""))
        for (entry in restarted.books()) {
            assertTrue(FileSystem.SYSTEM.exists(restarted.bookPath(entry)))
            assertContentEquals(cover, restarted.cover(entry))
        }
    }

    @Test
    fun `真实导入时间不被去重覆盖且只有显式会话事件更新时间`() = withDirectory { root ->
        var time = 100L
        val directory = root / "library"
        val store = LibraryStore(directory, now = { time })
        val input = writeBook(root / "a.epub", "时间示例", "作者")
        val added = store.importBook(input)
        assertEquals(100L, added.addedAt)
        assertEquals(null, added.lastReadAt)
        time = 200
        assertEquals(added, store.importBook(input))
        val first = "epubcfi(/6/2!/4/2/1:1)"
        store.saveProgress(added.id, first, markRead = true)
        assertEquals(200L, store.books().single().lastReadAt)
        time = 300
        val next = "epubcfi(/6/2!/4/2/1:2)"
        store.saveProgress(added.id, next)
        assertEquals(200L, store.books().single().lastReadAt)
        time = 400
        store.saveProgress(added.id, next, markRead = true)
        assertEquals(added.copy(cfi = next, lastReadAt = 400), LibraryStore(directory).books().single())
    }

    @Test
    fun `元数据编辑保留书籍身份状态并更新搜索排序投影且重复值不重复发布`() = withDirectory { root ->
        val directory = root / "library"
        var publications = 0
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (target == directory / "index.xml") publications++
                super.atomicMove(source, target)
            }
        }
        val store = LibraryStore(directory, files, now = { 100 })
        val first = store.importBook(writeBook(root / "a.epub", "Alpha", "旧作者"))
        val second = store.importBook(writeBook(root / "b.epub", "Beta", "其他作者"))
        val group = store.createGroup("原分组", setOf(first.id, second.id))
        val cfi = "epubcfi(/6/2!/4/2/1:7)"
        store.saveProgress(first.id, cfi, markRead = true)
        store.updatePreferences { it.copy(pinnedIds = listOf(second.id), sort = ShelfSort.Title) }
        val beforeSnapshot = store.snapshot()
        val before = store.books().first { it.id == first.id }
        val epubBytes = FileSystem.SYSTEM.read(store.bookPath(before)) { readByteArray() }
        val coverBytes = store.cover(before)
        val longTitle = "Zulu" + "长书名".repeat(3_000)
        val longAuthor = "作家" + "甲乙".repeat(3_000)
        publications = 0

        val updated = store.updateBookMetadata(first.id, " $longTitle ", " $longAuthor ")
        assertEquals(1, publications)
        assertEquals(longTitle, updated.title)
        assertEquals(longAuthor, updated.author)
        assertEquals(before.copy(title = longTitle, author = longAuthor), updated)
        assertEquals(listOf(second.copy(groupId = group.id), updated), projectShelf(store.books(), store.snapshot().preferences, groupId = group.id))
        assertEquals(listOf(updated), projectShelf(store.books(), store.snapshot().preferences, "长书名", group.id))
        assertTrue(projectShelf(store.books(), store.snapshot().preferences, "旧作者", group.id).isEmpty())
        assertEquals(listOf(updated), projectShelf(store.books(), store.snapshot().preferences, "甲乙", group.id))
        assertEquals(updated, store.updateBookMetadata(first.id, longTitle, longAuthor))
        assertEquals(1, publications)

        val sameTitle = store.updateBookMetadata(second.id, longTitle, "")
        assertEquals(longTitle, sameTitle.title)
        assertEquals(listOf(sameTitle, updated), projectShelf(store.books(), store.snapshot().preferences, "长书名", group.id))
        assertEquals(listOf(sameTitle, updated), projectShelf(store.books(), store.snapshot().preferences.copy(pinnedIds = emptyList()), groupId = group.id))
        assertContentEquals(epubBytes, FileSystem.SYSTEM.read(store.bookPath(updated)) { readByteArray() })
        assertContentEquals(coverBytes, store.cover(updated))
        assertEquals(first.id, updated.id)
        assertEquals(group.id, updated.groupId)
        assertEquals(cfi, updated.cfi)
        assertEquals(before.addedAt, updated.addedAt)
        assertEquals(before.lastReadAt, updated.lastReadAt)
        EpubBook.open(store.bookPath(updated)).also { assertEquals("Alpha", it.title) }.close()
        val expected = beforeSnapshot.copy(books = beforeSnapshot.books.map {
            when (it.id) {
                first.id -> it.copy(title = longTitle, author = longAuthor)
                second.id -> it.copy(title = longTitle, author = "")
                else -> it
            }
        })
        assertEquals(expected, store.snapshot())
        assertEquals(expected, LibraryStore(directory).snapshot())
    }

    @Test
    fun `元数据空书名和索引原子发布失败保留旧值`() = withDirectory { root ->
        val directory = root / "library"
        var failPublish = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failPublish && target == directory / "index.xml") throw IOException("模拟存储已满")
                super.atomicMove(source, target)
            }
        }
        val store = LibraryStore(directory, files)
        val book = store.importBook(writeBook(root / "a.epub", "旧书名", "作者"))
        val previous = store.snapshot()
        assertFailsWith<BookMetadataException> { store.updateBookMetadata(book.id, " \t ", "新作者") }
        assertFailsWith<IOException> { store.updateBookMetadata(book.id, "&".repeat(900_000), "作者") }
        assertEquals(previous, store.snapshot())
        assertEquals(previous, LibraryStore(directory).snapshot())
        failPublish = true
        assertFailsWith<IOException> { store.updateBookMetadata(book.id, "新书名", "新作者") }
        assertEquals(previous, store.snapshot())
        assertEquals(previous, LibraryStore(directory).snapshot())
        assertFalse(FileSystem.SYSTEM.exists(directory / "index.xml.tmp"))
    }

    @Test
    fun `排序展示与有序置顶偏好重启保留且进度导入不覆盖偏好`() = withDirectory { root ->
        val directory = root / "library"
        val store = LibraryStore(directory, now = { 100 })
        val first = store.importBook(writeBook(root / "a.epub", "甲", "作者"))
        val second = store.importBook(writeBook(root / "b.epub", "乙", "作者"))
        val preferences = ShelfPreferences(ShelfSort.Title, newBooksFirst = false, grid = false, showTitles = false,
            pinnedIds = listOf(second.id, first.id))
        assertEquals(preferences, store.updatePreferences { preferences })
        store.saveProgress(first.id, "epubcfi(/6/2!/4/2/1:1)", markRead = true)
        store.importBook(writeBook(root / "c.epub", "丙", "作者"))
        val restarted = LibraryStore(directory)
        assertEquals(preferences, restarted.snapshot().preferences)
        assertEquals(store.books(), restarted.books())
    }

    @Test
    fun `偏好写入失败不发布新内存或磁盘状态并清理临时索引`() = withDirectory { root ->
        val directory = root / "library"
        var failPublish = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failPublish && target == directory / "index.xml") throw IOException("模拟存储已满")
                super.atomicMove(source, target)
            }
        }
        val store = LibraryStore(directory, files, now = { 100 })
        val book = store.importBook(writeBook(root / "a.epub", "原书", "作者"))
        store.updatePreferences { it.togglePinned(book.id) }
        val previous = store.snapshot()
        failPublish = true
        assertFailsWith<IOException> { store.updatePreferences { it.copy(grid = false, showTitles = false) } }
        assertEquals(previous, store.snapshot())
        assertEquals(previous, LibraryStore(directory).snapshot())
        assertFalse(FileSystem.SYSTEM.exists(directory / "index.xml.tmp"))
    }

    @Test
    fun `v2三书迁移保留时间CFI封面偏好且分组后重启保留`() = withDirectory { root ->
        val directory = root / "library"
        val initial = LibraryStore(directory, now = { 100 })
        val a = initial.importBook(writeBook(root / "a.epub", "甲", "作者甲"))
        val b = initial.importBook(writeBook(root / "b.epub", "乙", "作者乙"))
        val c = initial.importBook(writeBook(root / "c.epub", "丙", "作者丙"))
        val cfi = "epubcfi(/6/2!/4/2/1:7)"
        FileSystem.SYSTEM.write(directory / "index.xml") {
            writeUtf8("""<library version="2">
                <book id="${c.id}" cover="true" addedAt="100" lastReadAt="300"><title>丙</title><author>作者丙</author><cfi>$cfi</cfi></book>
                <book id="${b.id}" cover="true"><title>乙</title><author>作者乙</author></book>
                <book id="${a.id}" cover="true" addedAt="100" lastReadAt="200"><title>甲</title><author>作者甲</author><cfi>$cfi</cfi></book>
                <shelf sort="title" newBooksFirst="false" grid="false" showTitles="false"><pin>${b.id}</pin><pin>${a.id}</pin></shelf>
                </library>""".trimIndent())
        }
        val migrated = LibraryStore(directory, now = { 999 })
        val expected = listOf(c.copy(cfi = cfi, lastReadAt = 300), b.copy(addedAt = null), a.copy(cfi = cfi, lastReadAt = 200))
        val preferences = ShelfPreferences(ShelfSort.Title, false, false, false, listOf(b.id, a.id))
        assertEquals(LibrarySnapshot(expected, preferences), migrated.snapshot())
        val group = migrated.createGroup("新分组", b.id)
        val restarted = LibraryStore(directory)
        assertEquals(LibrarySnapshot(expected.map { if (it.id == b.id) it.copy(groupId = group.id) else it }, preferences, listOf(group)), restarted.snapshot())
        assertTrue(FileSystem.SYSTEM.read(directory / "index.xml") { readUtf8() }.contains("version=\"5\""))
        for (book in restarted.books()) {
            assertTrue(FileSystem.SYSTEM.exists(restarted.bookPath(book)))
            assertContentEquals(cover, restarted.cover(book))
        }
    }

    @Test
    fun `分组创建重命名和单书移动保持唯一归属且重启保留`() = withDirectory { root ->
        val directory = root / "library"
        val store = LibraryStore(directory, now = { 100 })
        val a = store.importBook(writeBook(root / "a.epub", "甲", "作者"))
        val b = store.importBook(writeBook(root / "b.epub", "乙", "作者"))
        val first = store.createGroup("  小说  ")
        val second = store.createGroup("散文", b.id)
        assertEquals("小说", first.name)
        assertEquals(second.id, store.books().first { it.id == b.id }.groupId)
        store.moveBook(a.id, first.id)
        store.moveBook(a.id, second.id)
        assertTrue(store.books().all { it.groupId == second.id })
        store.moveBook(a.id, null)
        assertEquals(a, store.books().first { it.id == a.id })
        store.renameGroup(first.id, "  读过 & 待读  ")
        val restarted = LibraryStore(directory)
        assertEquals(listOf(first.copy(name = "读过 & 待读"), second), restarted.snapshot().groups)
        assertEquals(listOf(b.copy(groupId = second.id), a), restarted.books())
        assertEquals(store.snapshot(), restarted.snapshot())
    }

    @Test
    fun `分组边界拒绝空名精确重名及无效目标且不发布半组`() = withDirectory { root ->
        val store = LibraryStore(root / "library")
        val book = store.importBook(writeBook(root / "a.epub", "甲", "作者"))
        val first = store.createGroup("Group")
        val second = store.createGroup("group")
        val previous = store.snapshot()
        assertFailsWith<ShelfGroupException> { store.createGroup(" \t ") }
        assertFailsWith<ShelfGroupException> { store.createGroup(" Group ") }
        assertFailsWith<ShelfGroupException> { store.renameGroup(second.id, " Group ") }
        assertFailsWith<ShelfGroupException> { store.renameGroup(first.id, " ") }
        assertFailsWith<ShelfGroupException> { store.renameGroup("失效", "新名") }
        assertFailsWith<ShelfGroupException> { store.moveBook(book.id, "失效") }
        assertFailsWith<ShelfGroupException> { store.moveBook("失效书", first.id) }
        assertFailsWith<ShelfGroupException> { store.createGroup("不能发布", "失效书") }
        store.renameGroup(first.id, " Group ")
        assertEquals(previous, store.snapshot())
        assertEquals(previous, LibraryStore(root / "library").snapshot())
    }

    @Test
    fun `删除分组只解除归属保留原书封面CFI时间置顶和其他组`() = withDirectory { root ->
        val directory = root / "library"
        val store = LibraryStore(directory, now = { 100 })
        val book = store.importBook(writeBook(root / "a.epub", "保留原书", "作者"))
        val first = store.createGroup("待读", book.id)
        val second = store.createGroup("空组")
        val cfi = "epubcfi(/6/2!/4/2/1:7)"
        store.saveProgress(book.id, cfi, markRead = true)
        store.updatePreferences { it.togglePinned(book.id).copy(grid = false) }
        store.setGroupOrder(listOf(first.id, second.id))
        store.deleteGroup(first.id)
        store.deleteGroup("失效组")
        val restarted = LibraryStore(directory)
        assertEquals(listOf(book.copy(cfi = cfi, lastReadAt = 100)), restarted.books())
        assertEquals(listOf(second), restarted.snapshot().groups)
        assertEquals(ShelfPreferences(grid = false, pinnedIds = listOf(book.id), groupOrder = listOf(second.id)), restarted.snapshot().preferences)
        assertTrue(FileSystem.SYSTEM.exists(restarted.bookPath(book)))
        assertContentEquals(cover, restarted.cover(book))
        EpubBook.open(restarted.bookPath(book)).also { assertEquals(book.title, it.title) }.close()
    }

    @Test
    fun `组序忽略重复失效ID并补齐新组且其他书库操作不覆盖分组`() = withDirectory { root ->
        var time = 100L
        val directory = root / "library"
        val store = LibraryStore(directory, now = { time })
        val input = writeBook(root / "a.epub", "甲", "作者")
        val book = store.importBook(input)
        val first = store.createGroup("第一组", book.id)
        time = 200
        val second = store.createGroup("第二组")
        store.setGroupOrder(listOf("失效组", second.id, second.id))
        assertEquals(listOf(second.id, first.id), store.snapshot().preferences.groupOrder)
        time = 300
        val third = store.createGroup("第三组")
        store.saveProgress(book.id, "epubcfi(/6/2!/4/2/1:3)")
        store.importBook(writeBook(root / "b.epub", "乙", "作者"))
        FileSystem.SYSTEM.delete(store.bookPath(book))
        val repaired = store.importBook(input)
        assertEquals(first.id, repaired.groupId)
        assertEquals(100L, repaired.addedAt)
        assertEquals("epubcfi(/6/2!/4/2/1:3)", repaired.cfi)
        val restarted = LibraryStore(directory)
        assertEquals(store.snapshot(), restarted.snapshot())
        assertEquals(listOf(second, first, third), orderedShelfGroups(restarted.snapshot().groups, restarted.snapshot().preferences.groupOrder))
    }

    @Test
    fun `分组写入失败不改变内存磁盘书籍或分组且清理临时索引`() = withDirectory { root ->
        val directory = root / "library"
        var failPublish = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failPublish && target == directory / "index.xml") throw IOException("模拟存储已满")
                super.atomicMove(source, target)
            }
        }
        val store = LibraryStore(directory, files)
        val book = store.importBook(writeBook(root / "a.epub", "原书", "作者"))
        val first = store.createGroup("保留组", book.id)
        val second = store.createGroup("空组")
        val previous = store.snapshot()
        failPublish = true
        assertFailsWith<IOException> { store.createGroup("新组", book.id) }
        assertFailsWith<IOException> { store.renameGroup(first.id, "新名") }
        assertFailsWith<IOException> { store.deleteGroup(first.id) }
        assertFailsWith<IOException> { store.moveBook(book.id, null) }
        assertFailsWith<IOException> { store.setGroupOrder(listOf(second.id, first.id)) }
        assertEquals(previous, store.snapshot())
        assertEquals(previous, LibraryStore(directory).snapshot())
        assertFalse(FileSystem.SYSTEM.exists(directory / "index.xml.tmp"))
        assertTrue(FileSystem.SYSTEM.exists(store.bookPath(book)))
        assertContentEquals(cover, store.cover(book))
    }

    @Test
    fun `v3三书迁移v5保全组序时间CFI封面及置顶`() = withDirectory { root ->
        val directory = root / "library"
        val initial = LibraryStore(directory, now = { 100 })
        val a = initial.importBook(writeBook(root / "a.epub", "甲", "作者甲"))
        val b = initial.importBook(writeBook(root / "b.epub", "乙", "作者乙"))
        initial.importBook(writeBook(root / "c.epub", "丙", "作者丙"))
        val first = initial.createGroup("第一组", a.id)
        val second = initial.createGroup("空组")
        initial.saveProgress(a.id, "epubcfi(/6/2!/4/2/1:7)", markRead = true)
        initial.updatePreferences { it.copy(grid = false, showTitles = false, pinnedIds = listOf(b.id, a.id)) }
        initial.setGroupOrder(listOf(second.id, first.id))
        val previous = initial.snapshot()
        val xml = FileSystem.SYSTEM.read(directory / "index.xml") { readUtf8() }
        FileSystem.SYSTEM.write(directory / "index.xml") { writeUtf8(xml.replace("version=\"5\"", "version=\"3\"")) }

        val migrated = LibraryStore(directory, now = { 500 })
        assertEquals(previous, migrated.snapshot())
        migrated.removeBooks(setOf(b.id))
        val expected = previous.copy(books = previous.books.map { if (it.id == b.id) it.copy(removedAt = 500) else it })
        assertEquals(expected, LibraryStore(directory).snapshot())
        assertTrue(FileSystem.SYSTEM.read(directory / "index.xml") { readUtf8() }.contains("version=\"5\""))
        for (book in expected.books) assertContentEquals(cover, migrated.cover(book))
        assertTrue(FileSystem.SYSTEM.exists(migrated.bookPath(a)))
    }

    @Test
    fun `批量软移除仅清原书且历史字段封面偏好重启保留`() = withDirectory { root ->
        var time = 100L
        val directory = root / "library"
        val store = LibraryStore(directory, now = { time })
        val a = store.importBook(writeBook(root / "a.epub", "甲", "作者甲"))
        val b = store.importBook(writeBook(root / "b.epub", "乙", "作者乙"))
        val c = store.importBook(writeBook(root / "c.epub", "丙", "作者丙"))
        val group = store.createGroup("保留组", setOf(a.id, b.id))
        store.saveProgress(a.id, "epubcfi(/6/2!/4/2/1:7)", markRead = true)
        store.updatePreferences { it.copy(pinnedIds = listOf(a.id, b.id)) }
        store.setGroupOrder(listOf(group.id))
        val previous = store.snapshot()
        time = 200
        assertEquals(BookRemovalResult(setOf(a.id, b.id), emptySet()), store.removeBooks(setOf(a.id, b.id, "失效")))
        val expected = previous.copy(books = previous.books.map { if (it.id != c.id) it.copy(removedAt = 200) else it })
        assertEquals(expected, store.snapshot())
        assertEquals(listOf(c), store.books())
        assertEquals(expected.books.filter { it.id != c.id }, store.retainedBooks())
        assertEquals(expected, LibraryStore(directory).snapshot())
        for (book in listOf(a, b)) {
            assertFalse(FileSystem.SYSTEM.exists(store.bookPath(book)))
            assertContentEquals(cover, store.cover(book))
        }
        time = 300
        assertEquals(BookRemovalResult(emptySet(), emptySet()), store.removeBooks(setOf(a.id, "失效")))
        assertEquals(expected, store.snapshot())
        assertTrue(FileSystem.SYSTEM.exists(store.bookPath(c)))
    }

    @Test
    fun `同SHA重导入恢复原序字段和旧封面且不同SHA不合并`() = withDirectory { root ->
        var time = 100L
        val directory = root / "library"
        val store = LibraryStore(directory, now = { time })
        val input = writeBook(root / "a.epub", "同名书", "同作者")
        val a = store.importBook(input)
        val b = store.importBook(writeBook(root / "b.epub", "第二本", "作者"))
        store.createGroup("原分组", a.id)
        store.saveProgress(a.id, "epubcfi(/6/2!/4/2/1:7)", markRead = true)
        store.updatePreferences { it.copy(pinnedIds = listOf(a.id), grid = false) }
        val previous = store.snapshot()
        store.removeBooks(setOf(a.id))
        val retainedCover = byteArrayOf(1, 3, 5, 7)
        FileSystem.SYSTEM.write(directory / a.id / "cover") { write(retainedCover) }
        time = 500
        var released = false
        val restored = store.importBook(input, cleanup = { released = true })
        assertTrue(released)
        assertEquals(previous.books.single { it.id == a.id }, restored)
        assertEquals(previous, LibraryStore(directory).snapshot())
        assertContentEquals(retainedCover, store.cover(restored))
        assertTrue(FileSystem.SYSTEM.exists(store.bookPath(restored)))
        assertTrue(store.retainedBooks().isEmpty())

        val changed = writeBook(root / "changed.epub", "同名书", "同作者", "修订正文")
        val revision = store.importBook(changed)
        assertTrue(revision.id != a.id)
        assertEquals(listOf(revision.id, b.id, a.id), store.books().map { it.id })
        assertEquals(null, revision.cfi)
        assertEquals(null, revision.groupId)
    }

    @Test
    fun `软移除索引失败前不删除原书也不发布半状态`() = withDirectory { root ->
        val directory = root / "library"
        var failPublish = false
        var originalDeletes = 0
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failPublish && target == directory / "index.xml") throw IOException("模拟索引发布失败")
                super.atomicMove(source, target)
            }
            override fun delete(path: Path, mustExist: Boolean) {
                if (path.name == "source.epub") originalDeletes++
                super.delete(path, mustExist)
            }
        }
        val store = LibraryStore(directory, files)
        val a = store.importBook(writeBook(root / "a.epub", "甲", "作者"))
        val b = store.importBook(writeBook(root / "b.epub", "乙", "作者"))
        val previous = store.snapshot()
        failPublish = true
        assertFailsWith<IOException> { store.removeBooks(setOf(a.id, b.id)) }
        assertEquals(0, originalDeletes)
        assertEquals(previous, store.snapshot())
        assertEquals(previous, LibraryStore(directory).snapshot())
        assertTrue(store.pendingRemovalIds.isEmpty())
        for (book in listOf(a, b)) assertTrue(FileSystem.SYSTEM.exists(store.bookPath(book)))
        assertFalse(FileSystem.SYSTEM.exists(directory / "index.xml.tmp"))
    }

    @Test
    fun `清理失败可诊断且重启重试只删原书`() = withDirectory { root ->
        val directory = root / "library"
        var failCleanup = true
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun delete(path: Path, mustExist: Boolean) {
                if (failCleanup && path.name == "source.epub") throw IOException("模拟原书被占用")
                super.delete(path, mustExist)
            }
        }
        val store = LibraryStore(directory, files, now = { 100 })
        val a = store.importBook(writeBook(root / "a.epub", "甲", "作者"))
        assertEquals(BookRemovalResult(setOf(a.id), setOf(a.id)), store.removeBooks(setOf(a.id)))
        assertEquals(setOf(a.id), store.pendingRemovalIds)
        assertTrue(store.books().isEmpty())
        assertTrue(FileSystem.SYSTEM.exists(store.bookPath(a)))
        val blockedRestart = LibraryStore(directory, files)
        assertEquals(listOf(a.copy(removedAt = 100)), blockedRestart.retainedBooks())
        assertEquals(setOf(a.id), blockedRestart.pendingRemovalIds)
        failCleanup = false
        val restarted = LibraryStore(directory, files)
        assertEquals(store.snapshot(), restarted.snapshot())
        assertTrue(restarted.pendingRemovalIds.isEmpty())
        assertFalse(FileSystem.SYSTEM.exists(restarted.bookPath(a)))
        assertContentEquals(cover, restarted.cover(a))
    }

    @Test
    fun `恢复发布失败保留墓碑旧封面且不留下新原书`() = withDirectory { root ->
        val directory = root / "library"
        var failPublish = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failPublish && target == directory / "index.xml") throw IOException("模拟索引发布失败")
                super.atomicMove(source, target)
            }
        }
        val store = LibraryStore(directory, files, now = { 100 })
        val input = writeBook(root / "a.epub", "甲", "作者")
        val a = store.importBook(input)
        store.removeBooks(setOf(a.id))
        val previous = store.snapshot()
        failPublish = true
        assertFailsWith<IOException> { store.importBook(input) }
        assertEquals(previous, store.snapshot())
        assertEquals(previous, LibraryStore(directory).snapshot())
        assertFalse(FileSystem.SYSTEM.exists(store.bookPath(a)))
        assertContentEquals(cover, store.cover(a))
        assertEquals(setOf(a.id, "index.xml"), FileSystem.SYSTEM.list(directory).map { it.name }.toSet())
        failPublish = false
        assertEquals(a, store.importBook(input))
    }

    @Test
    fun `清理失败后的同SHA恢复原书在索引失败时仍保留`() = withDirectory { root ->
        val directory = root / "library"
        var failPublish = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failPublish && target == directory / "index.xml") throw IOException("模拟索引发布失败")
                super.atomicMove(source, target)
            }
            override fun delete(path: Path, mustExist: Boolean) {
                if (path.name == "source.epub") throw IOException("模拟原书被占用")
                super.delete(path, mustExist)
            }
        }
        val store = LibraryStore(directory, files, now = { 100 })
        val input = writeBook(root / "a.epub", "甲", "作者")
        val a = store.importBook(input)
        store.removeBooks(setOf(a.id))
        val previous = store.snapshot()
        failPublish = true
        assertFailsWith<IOException> { store.importBook(input) }
        assertEquals(previous, store.snapshot())
        assertTrue(FileSystem.SYSTEM.exists(store.bookPath(a)))
        assertContentEquals(cover, store.cover(a))
        assertEquals(setOf(a.id), store.pendingRemovalIds)
        failPublish = false
        assertEquals(a, store.importBook(input))
        assertTrue(store.pendingRemovalIds.isEmpty())
    }

    @Test
    fun `批量移组和新建并移组同次发布且拒绝失效或已移除书籍`() = withDirectory { root ->
        val directory = root / "library"
        var publications = 0
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (target == directory / "index.xml") publications++
                super.atomicMove(source, target)
            }
        }
        val store = LibraryStore(directory, files)
        val a = store.importBook(writeBook(root / "a.epub", "甲", "作者"))
        val b = store.importBook(writeBook(root / "b.epub", "乙", "作者"))
        val c = store.importBook(writeBook(root / "c.epub", "丙", "作者"))
        publications = 0
        val group = store.createGroup("批量新组", setOf(a.id, b.id))
        assertEquals(1, publications)
        assertTrue(store.books().filter { it.id != c.id }.all { it.groupId == group.id })
        store.moveBooks(setOf(a.id, b.id), null)
        assertEquals(2, publications)
        assertTrue(store.books().all { it.groupId == null })
        store.removeBooks(setOf(c.id))
        val previous = store.snapshot()
        for (invalid in listOf("失效", c.id)) {
            assertFailsWith<ShelfGroupException> { store.moveBooks(setOf(a.id, invalid), group.id) }
            assertFailsWith<ShelfGroupException> { store.createGroup("不能发布", setOf(b.id, invalid)) }
        }
        assertEquals(previous, store.snapshot())
        assertEquals(previous, LibraryStore(directory).snapshot())
    }

    @Test
    fun `批量分组原子发布失败保留全部书籍归属且不留下新组`() = withDirectory { root ->
        val directory = root / "library"
        var failPublish = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failPublish && target == directory / "index.xml") throw IOException("模拟索引发布失败")
                super.atomicMove(source, target)
            }
        }
        val store = LibraryStore(directory, files)
        val a = store.importBook(writeBook(root / "a.epub", "甲", "作者"))
        val b = store.importBook(writeBook(root / "b.epub", "乙", "作者"))
        val group = store.createGroup("原组", a.id)
        val previous = store.snapshot()
        failPublish = true
        assertFailsWith<IOException> { store.moveBooks(setOf(a.id, b.id), group.id) }
        assertFailsWith<IOException> { store.createGroup("不能发布", setOf(a.id, b.id)) }
        assertEquals(previous, store.snapshot())
        assertEquals(previous, LibraryStore(directory).snapshot())
        assertFalse(FileSystem.SYSTEM.exists(directory / "index.xml.tmp"))
    }

    private fun withDirectory(test: suspend kotlinx.coroutines.CoroutineScope.(Path) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("reader-library-test-").toString().toPath()
        try { test(root) } finally { FileSystem.SYSTEM.deleteRecursively(root) }
    }

    private fun writeBook(path: Path, title: String, author: String, text: String = "真正的正文"): Path {
        val entries = mapOf(
            "OPS/book.opf" to """
                <package xmlns:dc="http://purl.org/dc/elements/1.1/">
                  <metadata><dc:title>$title</dc:title><dc:creator>$author</dc:creator></metadata>
                  <manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>
                    <item id="cover" href="cover.png" media-type="image/png" properties="cover-image"/></manifest>
                  <spine><itemref idref="chapter"/></spine>
                </package>
            """.trimIndent().encodeToByteArray(),
            "OPS/chapter.xhtml" to "<html><body><p>$text</p></body></html>".encodeToByteArray(),
            "OPS/cover.png" to cover,
        )
        ZipOutputStream(java.io.File(path.toString()).outputStream()).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return path
    }
}

private val cover = java.util.Base64.getDecoder().decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a5x8AAAAASUVORK5CYII=",
)
