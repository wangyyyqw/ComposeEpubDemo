import dev.composeepub.engine.desktopEpubEngine
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path
import okio.Path.Companion.toPath

/** 生成独立的两章样书，测试工程不读取阅读器源码、书库或应用字体。 */
internal fun <T> withFixture(
    cover: ByteArray? = null,
    firstBody: String? = null,
    secondBody: String = "<p id='end'>书末的港湾</p>",
    navigation: String? = null,
    resources: Map<String, ByteArray> = emptyMap(),
    firstProperties: String = "",
    block: (Path, Path) -> T,
): T {
    val dir = Files.createTempDirectory("epub-consumer").toFile()
    try {
        val file = dir.resolve("test.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            add("mimetype", "application/epub+zip")
            add("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                <rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            val coverItem = if (cover == null) "" else {
                zip.putNextEntry(ZipEntry("cover.png"))
                zip.write(cover)
                zip.closeEntry()
                """<item id="cover" href="cover.png" media-type="image/png" properties="cover-image"/>"""
            }
            for ((path, bytes) in resources) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
            val navItem = if (navigation == null && cover == null) "" else {
                val items = navigation ?: """<li><a href="a.xhtml">灯塔</a></li><li><a href="b.xhtml#end">港湾</a></li>"""
                add("nav.xhtml", """<html xmlns:epub="http://www.idpf.org/2007/ops"><body>
                    <nav epub:type="toc"><ol>$items</ol></nav></body></html>""")
                """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>"""
            }
            add("book.opf", """<package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>山海行记</dc:title>
                <dc:creator>林海</dc:creator><dc:language>zh-CN</dc:language></metadata>
                <manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>
                <item id="b" href="b.xhtml" media-type="application/xhtml+xml"/>$coverItem$navItem</manifest>
                <spine><itemref idref="a" properties="$firstProperties"/><itemref idref="b"/></spine></package>""")
            val text = firstBody ?: (1..42).joinToString("") { "<p id='p$it'>第 $it 段，山海之间，灯塔照亮归程。</p>" }
            add("a.xhtml", "<html><body>$text</body></html>")
            add("b.xhtml", "<html><body>$secondBody</body></html>")
        }
        return block(file.absolutePath.toPath(), dir.absolutePath.toPath() / "images")
    } finally {
        dir.deleteRecursively()
    }
}

class BookTest {
    @Test
    fun 自建界面分页搜索重排和跨章恢复() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                val engine = desktopEpubEngine(cache)
                val saved = engine.withBook(file) { book ->
                    assertEquals("山海行记", book.title)
                    assertTrue(book.layout(360, 480).lines.isNotEmpty())
                    assertFalse(book.turnPage(false))
                    assertTrue(book.turnPage(true))
                    val cfi = assertNotNull(book.readingCfi)
                    book.layout(300, 400)
                    assertEquals(cfi, book.readingCfi)
                    assertTrue(book.searchChapter(1, "港湾").isNotEmpty())
                    book.jumpToChapter(1)
                    book.awaitPage()
                    assertEquals(1, book.currentChapterIndex)
                    assertFalse(book.turnPage(true))
                    assertNotNull(book.currentPosition)
                }
                engine.withBook(file, saved) { book ->
                    book.layout(360, 480)
                    assertEquals(saved.cfi, book.readingCfi)
                    assertTrue(book.turnPage(false))
                    assertEquals(0, book.currentChapterIndex)
                }
            }
        }
    }
}
