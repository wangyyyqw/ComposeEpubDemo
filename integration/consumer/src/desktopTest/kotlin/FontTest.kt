import dev.composeepub.engine.EpubFont
import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.EpubTextStyle
import dev.composeepub.engine.desktopEpubEngine
import dev.composeepub.engine.read
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class FontTest {
    @Test
    fun 等宽与多看代码字体的不同字母占用相同宽度() = withFixture(
        firstBody = """<p style="font:24px/32px monospace">MiM</p><p style="font:24px/32px DK-CODE">WiW</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(240, 320)
                val widths = listOf("MiM", "WiW").flatMap { sample ->
                    val start = page.sourceText.indexOf(sample)
                    assertTrue(start >= 0)
                    (start until start + sample.length).map { page.boundsForRange(it, it + 1).single().width }
                }
                assertTrue(widths.first() > 0f)
                for (width in widths) assertEquals(widths.first(), width, .01f)
            }
        }
    }

    @Test
    fun 宿主字体按需加载且损坏时保持原文可读() = withFixture(firstBody = "<p>灯塔 Lighthouse</p>") { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                val base = desktopEpubEngine(cache)
                var selected = 0
                var unused = 0
                val engine = base.withFonts(listOf(
                    EpubFont("Host") { selected++; byteArrayOf(1, 2, 3) },
                    EpubFont("Other", weight = 700, italic = true) { unused++; null },
                ))
                val style = EpubTextStyle(defaultFontFamilies = listOf("host", "serif"))
                val request = EpubReadingRequest(file)
                assertEquals(0, selected)
                for (reader in listOf(base, engine.withFonts(emptyList()))) {
                    reader.read(request) { assertTrue(it.layoutWithStyle(320, 360, style).data.lines.isNotEmpty()) }
                }
                assertEquals(0, selected)
                engine.read(request) { book ->
                    val page = book.layoutWithStyle(320, 360, style)
                    assertTrue(page.data.lines.first().text.contains("Lighthouse"))
                    assertTrue(page.boundsForRange(0, 1).isNotEmpty())
                }
                assertTrue(selected > 0)
                assertEquals(0, unused)
            }
        }
    }

    @Test
    fun 拒绝空名称越界字重与大小写冲突的变体() = withFixture { _, cache ->
        assertFailsWith<IllegalArgumentException> { EpubFont("") { null } }
        assertFailsWith<IllegalArgumentException> { EpubFont("字族", weight = 0) { null } }
        val engine = desktopEpubEngine(cache)
        assertFailsWith<IllegalArgumentException> {
            engine.withFonts(listOf(EpubFont("Body") { null }, EpubFont("BODY") { null }))
        }
        val variants = listOf(EpubFont("Body") { null }, EpubFont("Body", italic = true) { null })
        assertNotSame(engine, engine.withFonts(variants))
    }
}
