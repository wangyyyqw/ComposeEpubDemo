package dev.composeepub.demo.epub

import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.engine.EpubReadability
import dev.composeepub.engine.inspectEpub
import dev.composeepub.engine.desktopEpubEngine
import dev.composeepub.demo.ui.displayBoxCacheDirectory
import dev.composeepub.demo.ui.removeDisplayBoxCache
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import dev.composeepub.demo.library.LibraryStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.IOException

class EpubInspectionTest {
    private val entries = progressBookEntries(listOf("<p>甲</p>", "<p id='ok'>乙</p>"))

    @Test
    fun `单项校验失败与局部头损坏均保留其余正文和原书脊坐标`() {
        for (local in listOf(false, true)) withEpubArchiveFile(entries) { path ->
            val file = path.toFile()
            val bytes = file.readBytes()
            val directory = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var pos = directory.getInt(bytes.size - 6)
            while (!String(bytes, pos + 46, directory.getShort(pos + 28).toInt()).endsWith("chapter0.xhtml")) {
                pos += 46 + directory.getShort(pos + 28)
            }
            bytes[if (local) directory.getInt(pos + 42) else pos + 16]++
            file.writeBytes(bytes)
            val report = runBlocking { inspectEpub(path, true) }
            assertEquals(EpubReadability.L2, report.level)
            assertTrue(report.issues.any { it.code == if (local) "E_ZIP_LOCAL_HEADER" else "E_ZIP_CRC" })
            val book = EpubBook.open(path)
            try {
                assertFailsWith<IOException> { book.loadChapter(0) }
                assertEquals("epubcfi(/6/4!/4/2[ok])", ChapterCfiIndex(book.loadChapter(1)).cfiForFragment("ok"))
            } finally { book.close() }
            val cache = displayBoxCacheDirectory()
            try {
                runBlocking {
                    withTimeout(5000) {
                        desktopEpubEngine(cache).withBook(path) { reader ->
                            assertEquals(1, reader.layout(300, 480).spineIndex)
                        }
                    }
                }
            } finally { removeDisplayBoxCache(cache) }
        }
    }

    @Test
    fun `压缩流损坏后仍能导入书架且第二章可读`() = withEpubArchiveFile(entries) { path ->
        val file = path.toFile()
        val first = "OPS/chapter0.xhtml"
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, data) in entries.toList().sortedByDescending { it.first == first }) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        // DEFLATE 首块使用保留的块类型 3。
        RandomAccessFile(file, "rw").use { it.seek(30L + first.length); it.write(7) }
        val root = displayBoxCacheDirectory()
        try {
            runBlocking {
                val store = LibraryStore(root)
                val saved = store.importBook(path)
                val report = inspectEpub(store.bookPath(saved), true)
                assertTrue(report.issues.any { it.code == "E_ZIP_ENTRY" && it.path == first })
                assertEquals(EpubReadability.L2, report.level)
            }
        } finally { removeDisplayBoxCache(root) }
    }

    @Test
    fun `异常正文恢复后保留完整文本且定位往返一致`() {
        val cases = mapOf("<p id='a'>甲😀<p id='b'>乙" to "甲😀乙", "<p>甲<b>乙<i>丙</b>丁</i>戊</p>" to "甲乙丙丁戊",
            "<table><tr><td>甲<td>乙</table><p>丙</p>" to "甲乙丙", "<p>甲&amp;乙<!--注-->丙&#x1F600;丁</p>" to "甲&乙丙😀丁")
        for ((markup, expected) in cases) withEpubBook(progressBookEntries(listOf(markup))) { book ->
            val chapter = book.loadChapter(0)
            val index = ChapterCfiIndex(chapter)
            val text = StringBuilder()
            fun visit(node: EpubNode, path: List<Int>) {
                when (node) {
                    is EpubElement -> node.children.forEachIndexed { i, child -> visit(child, path + i) }
                    is EpubText -> {
                        text.append(node.text)
                        for (offset in 0..node.text.length) {
                            val cfi = assertNotNull(index.pointAt(path, offset))
                            val point = assertNotNull(index.resolve(cfi))
                            assertEquals(cfi, index.pointAt(point.sourcePath, point.offset))
                        }
                    }
                }
            }
            visit(chapter.root, emptyList())
            assertEquals(expected, text.toString())
        }
    }

    @Test
    fun `目录图片字体与样式按真实路径恢复且同名不误选`() {
        val opf = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
            "<item id='font' href='Fonts/f%20x.ttf' media-type='font/ttf'/></manifest>")
        val body = "<html><head><link rel='stylesheet' href='wrong/a%20b.css?v=1'/></head><body><img src='IMG/_:x.png'/></body></html>"
        withEpubBook(entries + mapOf("OPS/book.opf" to opf.encodeToByteArray(), "OPS/chapter0.xhtml" to body.encodeToByteArray(),
            "OPS/a b.css" to "p{color:red}".encodeToByteArray(), "other/a b.css" to byteArrayOf(1),
            "OPS/img/_:x.png" to byteArrayOf(2), "OPS/fonts/f x.ttf" to syntheticTrueTypeFont())) { book ->
            val chapter = book.loadChapter(assertNotNull(book.toc.single().target).chapterIndex)
            assertEquals("OPS/a b.css", chapter.styleSheets.single().path)
            assertEquals("OPS/img/_:x.png", book.resolveResourcePath(chapter.path, "IMG/_:x.png"))
            assertEquals("OPS/fonts/f x.ttf", book.fonts.single().path)
            val font = assertNotNull(book.readFont(book.fonts.single().path))
            assertTrue(font.bytes.contentEquals(syntheticTrueTypeFont()))
        }
    }

    @Test
    fun 字体路径大小写有多个候选时只接受完整精确匹配() {
        val fonts = mapOf("OPS/fonts/f.ttf" to syntheticTrueTypeFont(), "OPS/FONTS/f.ttf" to syntheticUpperTrueTypeFont())
        for (directory in listOf("fonts", "FONTS", "Fonts")) {
            val opf = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
                "<item id='font' href='$directory/f.ttf' media-type='font/ttf'/></manifest>")
            withEpubBook(entries + fonts + ("OPS/book.opf" to opf.encodeToByteArray())) { book ->
                val expected = fonts["OPS/$directory/f.ttf"]
                val actual = book.readFont(book.fonts.single().path)
                if (expected == null) assertEquals(null, actual)
                else assertTrue(expected.contentEquals(assertNotNull(actual).bytes))
            }
        }
    }

    @Test
    fun `中央目录超过一GiB偏移仍按需读取正文`() = withEpubArchiveFile(entries) { path ->
        val data = path.toFile().readBytes()
        val directory = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val old = directory.getInt(data.size - 6)
        val offset = (1 shl 30) + 4096
        directory.putInt(data.size - 6, offset)
        RandomAccessFile(path.toFile(), "rw").use {
            it.setLength(old.toLong())
            it.seek(offset.toLong())
            it.write(data, old, data.size - old)
        }
        val report = runBlocking { inspectEpub(path, true) }
        assertEquals(EpubReadability.L0, report.level)
        assertEquals(2, report.checkedChapters)
    }

    @Test
    fun `长章节分块读取保留尾部和实体`() {
        val body = "甲".repeat(3_000_000)
        withEpubBook(progressBookEntries(listOf("<p>$body</p><p>尾&amp;声</p>"))) { book ->
            val chapter = book.loadChapter(0)
            val root = chapter.root.children.last() as EpubElement
            assertEquals(listOf(body, "尾&声"), root.children.map { ((it as EpubElement).children.single() as EpubText).text })
        }
    }

    @Test
    fun `扩展元数据按主标识符读取且默认不逐章校验`() {
        val opf = entries.getValue("OPS/book.opf").decodeToString().replace("<package>", "<package unique-identifier='main'>")
            .replace("</metadata>", "<dc:publisher>出版社</dc:publisher><date>2025</date><description>图&amp;文</description>" +
                "<identifier>其他</identifier><identifier id='main'>主标识</identifier></metadata>")
        withEpubArchiveFile(entries + ("OPS/book.opf" to opf.encodeToByteArray())) { path ->
            val report = runBlocking { inspectEpub(path) }
            assertEquals(0, report.checkedChapters)
            val meta = assertNotNull(report.metadata)
            assertEquals(listOf("出版社", "2025", "图&文", "主标识"),
                listOf(meta.publisher, meta.publicationDate, meta.description, meta.identifier))
        }
    }

    @Test
    fun `受保护正文和损坏声明分开报告`() {
        val encryption = "<encryption><EncryptedData><EncryptionMethod Algorithm='unknown'/>" +
            "<CipherData><CipherReference URI='OPS/chapter0.xhtml'/></CipherData></EncryptedData></encryption>"
        for ((text, code) in listOf(encryption to "E_EPUB_ENCRYPTED", "<encryption>" to "E_ENCRYPTION_XML")) {
            withEpubArchiveFile(entries + ("META-INF/encryption.xml" to text.encodeToByteArray())) { path ->
                val report = runBlocking { inspectEpub(path) }
                assertEquals(code, report.issues.single().code)
                assertEquals(text == encryption, report.level == EpubReadability.L4)
            }
        }
    }
}
