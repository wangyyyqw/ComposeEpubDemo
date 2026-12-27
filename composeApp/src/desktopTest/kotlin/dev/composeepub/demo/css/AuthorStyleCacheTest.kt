package dev.composeepub.demo.css

import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.epub.EpubStyleSheet
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class AuthorStyleCacheTest {
    private val file = "book.epub".toPath()
    private val portrait = CssViewport(IntSize(240, 320))
    private val sheets = listOf(EpubStyleSheet("OPS/base.css", "@import 'styles/note.css';"))
    private var reads = 0

    private fun parse(
        cache: AuthorRules, view: CssViewport = portrait, path: String = "OPS", missing: Boolean = false,
    ): CssAuthorStyles {
        val input = listOf(sheets.single().copy(path = "$path/base.css"))
        return cache.read(input, view) {
            CssStyleSheets(viewport = view) { href ->
                assertEquals("$path/styles/note.css", href)
                reads++
                if (missing) null else "p { color:blue }".encodeToByteArray()
            }.readAuthor(input)
        }
    }

    @Test
    fun 只共享相同内容版本和样式基址且视口及主题独立() {
        val cache = AuthorStyleCache()
        val first = parse(cache.forBook(file, "A"))
        val reopened = cache.forBook(file, "A")
        assertSame(first, parse(reopened))
        assertNotSame(first, parse(reopened, CssViewport(portrait.size, dark = true)))
        assertNotSame(first, parse(reopened, CssViewport(IntSize(320, 240))))
        assertNotSame(first, parse(reopened, path = "OTHER"))
        assertNotSame(first, parse(cache.forBook(file, "B")))
        assertNotSame(first, parse(cache.forBook("other.epub".toPath(), "B")))
        assertNotSame(parse(cache.forBook(file, null)), parse(cache.forBook(file, null)))
        assertEquals(8, reads)
    }

    @Test
    fun 导入文件缺失时不缓存不完整结果() {
        val rules = AuthorRules()
        assertEquals(0, parse(rules, missing = true).rules.size)
        assertEquals(1, parse(rules).rules.size)
        assertEquals(2, reads)
    }

    @Test
    fun 样式表内容或媒体条件变化时不复用旧解析结果() {
        val rules = AuthorRules()
        fun read(sheet: EpubStyleSheet): CssAuthorStyles = rules.read(listOf(sheet), portrait) {
            reads++
            CssStyleSheets(viewport = portrait) { null }.readAuthor(listOf(sheet))
        }

        val original = EpubStyleSheet("OPS/base.css", "p { color: blue }")
        val first = read(original)
        assertNotSame(first, read(original.copy(text = "p { color: red }")))
        assertNotSame(first, read(original.copy(media = "print")))
        assertSame(first, read(original))
        assertEquals(3, reads)
    }
}
