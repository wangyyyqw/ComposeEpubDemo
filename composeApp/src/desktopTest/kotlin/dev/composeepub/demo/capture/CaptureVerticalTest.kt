package dev.composeepub.demo.capture

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderVerticalGlyph
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CaptureVerticalTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `采集真实列向合并装饰变换与逐scalar位置且保持水平字段兼容`() {
        for (mode in listOf("vertical-rl", "vertical-lr")) {
            val body = "<p>横</p><p class='v'>甲AB<span class='combine'>1234</span>😀乙</p>"
            val css = "html,body,p {margin:0;padding:0} p {font-size:20px;line-height:30px} " +
                ".v {writing-mode:$mode;text-decoration:underline line-through} .v::before {content:'引'} " +
                ".combine {text-combine-upright:digits}"
            withEpubBook(progressBookEntries(listOf(body), css)) { book ->
                val chapter = book.loadChapter(0)
                val pages = paginateChapter(chapter, styleChapter(chapter), 200, 240, measurer, trimTextEdges = false)
                val capture = captureChapter(chapter, pages) { _, _ -> }
                assertEquals("横甲AB1234😀乙", capture["sourceText"])
                assertTrue(capture.records("pages").none { it.containsKey("verticalRubyDiagnostics") })
                val records = capture.records("pages").flatMap { it.records("lines") }
                for ((line, record) in pages.flatMap { it.lines }.zip(records)) {
                    if (line.writingMode == CssWritingMode.HorizontalTb) {
                        assertEquals("horizontalTb", record["writingMode"])
                        assertEquals(line.baseline, record["baseline"])
                        assertFalse(record.containsKey("glyphs"))
                        assertFalse(record.containsKey("columnRect"))
                    } else {
                        assertEquals(if (mode == "vertical-rl") "verticalRl" else "verticalLr", record["writingMode"])
                        assertNull(record["baseline"])
                        assertEquals(line.rect.values(), record["columnRect"])
                        line.verticalGlyphs.zip(record.records("glyphs")).forEach { (glyph, value) -> assertGlyph(glyph, value) }
                    }
                }
                val glyphs = records.flatMap { it.records("glyphs") }
                val combined = glyphs.single { it["text"] == "1234" }
                assertEquals(true, combined["combined"])
                assertEquals(listOf("underline", "line-through"), combined["decoration"])
                val cell = combined["rect"] as List<*>
                val start = (combined["layoutRange"] as List<*>)[0] as Int
                for ((ordinal, position) in combined.records("positionCells").withIndex()) {
                    assertEquals(listOf(start + ordinal, start + ordinal + 1), position["layoutRange"])
                    assertEquals(listOf(cell[0], (cell[1] as Float) + (cell[3] as Float) * ordinal / 4,
                        cell[2], (cell[3] as Float) / 4), position["rect"])
                }
                val emoji = glyphs.single { it["text"] == "😀" }
                val emojiRange = emoji["layoutRange"] as List<*>
                assertEquals(2, (emojiRange[1] as Int) - (emojiRange[0] as Int))
                assertEquals(1, emoji.records("positionCells").size)
                assertEquals(emoji["rect"], emoji.records("positionCells").single()["rect"])
                assertTrue(glyphs.any { it["rotationDegrees"] == 90f })
            }
        }
    }

    @Test
    fun `竖排注音按冻结字段导出并独立保留显示几何与跨rb基文CFI`() {
        val body = "<p>前<ruby><rb id='one'>山</rb><rb id='two'>川</rb><rt>note</rt></ruby>后</p>"
        val css = "html,body,p {margin:0;padding:0} p {font-size:20px;line-height:30px;writing-mode:vertical-rl} rt {font-size:10px}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter), 180, 240, measurer, trimTextEdges = false)
            val capture = captureChapter(chapter, pages) { _, _ -> }
            val page = capture.records("pages").single()
            val record = page.records("objects").single()
            val details = page.records("verticalRubyDiagnostics").single()
            assertEquals(setOf("kind", "cfi", "baseLineRect", "text", "position", "style"), record.keys)
            assertEquals(setOf("objectIndex", "endCfi", "lineIndex", "baseLayoutRange", "writingMode",
                "rect", "drawBounds", "glyphs"), details.keys)
            assertEquals("ruby", record["kind"])
            assertEquals(0, details["objectIndex"])
            assertEquals(0, details["lineIndex"])
            assertEquals(page.records("lines").single()["rect"], record["baseLineRect"])
            val cfi = ChapterCfiIndex(chapter)
            val start = cfi.pointAt(chapter.resolveFragment("one") + 0, 0)
            val end = cfi.pointAt(chapter.resolveFragment("two") + 0, 1)
            assertEquals("前山川后", capture["sourceText"])
            assertEquals("note", record["text"])
            assertEquals("over", record["position"])
            assertEquals(10f, (record["style"] as Map<*, *>)["usedFontSize"])
            assertEquals(start, record["cfi"])
            assertEquals(end, details["endCfi"])
            assertEquals(cfi.resolve(start!!), cfi.resolve(record["cfi"] as String))
            assertEquals(cfi.resolve(end!!, preferPrevious = true), cfi.resolve(details["endCfi"] as String, preferPrevious = true))
            assertEquals("verticalRl", details["writingMode"])
            assertEquals(listOf(1, 3), details["baseLayoutRange"])
            assertTrue(details.records("glyphs").isNotEmpty())
            for (glyph in details.records("glyphs")) {
                assertEquals(emptyList<Any?>(), glyph["positionCells"])
                assertFalse(glyph.containsKey("sourceRange"))
                assertFalse(glyph.containsKey("cfi"))
            }
        }
    }

    @Test
    fun `相同注音按排序后的对象索引关联且不占用图片位置`() {
        val body = "<p><img src='missing.png'/><ruby>山<rt>a</rt></ruby><ruby>川<rt>a</rt></ruby></p>"
        val css = "html,body,p{margin:0;padding:0} p{writing-mode:vertical-lr} img{width:12px;height:12px}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter), 180, 240, measurer, trimTextEdges = false)
            val page = captureChapter(chapter, pages) { _, _ -> }.records("pages").single()
            val objects = page.records("objects")
            val diagnostics = page.records("verticalRubyDiagnostics")
            assertEquals(listOf("image", "ruby", "ruby"), objects.map { it["kind"] })
            assertEquals(listOf(1, 2), diagnostics.map { it["objectIndex"] })
            assertEquals(listOf(listOf(1, 2), listOf(2, 3)), diagnostics.map { it["baseLayoutRange"] })
            for (detail in diagnostics) {
                val record = objects[detail["objectIndex"] as Int]
                assertEquals("a", record["text"])
                assertEquals("verticalLr", detail["writingMode"])
                assertEquals(record["text"], detail.records("glyphs").joinToString("") { it["text"] as String })
            }
        }
    }

    @Test
    fun `纯图竖排列仍采集列框和真实方向不冒造正文glyph`() {
        val css = "html,body,p {margin:0;padding:0} p {writing-mode:vertical-lr} img {width:18px;height:12px}"
        withEpubBook(progressBookEntries(listOf("<p><img src='missing.png'/></p>"), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter), 120, 180, measurer, trimTextEdges = false)
            val capture = captureChapter(chapter, pages) { _, _ -> }
            val warnings = capture.records("pages").flatMap { it["warnings"] as List<*> }
            assertEquals(listOf("W_CAPTURE_IMAGE_UNAVAILABLE: missing.png"), warnings.distinct())
            assertEquals(emptyList<String>(), capture["warnings"])
            val lines = capture.records("pages").flatMap { it.records("lines") }
            assertTrue(lines.isNotEmpty())
            for (line in lines) {
                assertEquals("verticalLr", line["writingMode"])
                assertEquals(line["rect"], line["columnRect"])
                assertEquals(emptyList<Any?>(), line["glyphs"])
                assertNull(line["baseline"])
            }
        }
    }

    private fun assertGlyph(glyph: ReaderVerticalGlyph, record: Map<*, *>) {
        assertEquals(glyph.layout.layoutInput.text.text, record["text"])
        assertEquals(listOf(glyph.layoutStart, glyph.layoutEnd), record["layoutRange"])
        assertEquals(glyph.rect.values(), record["rect"])
        assertEquals(listOf(glyph.origin.x, glyph.origin.y), record["origin"])
        assertEquals(glyph.rotationDegrees, record["rotationDegrees"])
        assertEquals(glyph.scale, record["scale"])
        assertEquals(glyph.combined, record["combined"])
        val points = glyph.layout.layoutInput.text.indices.flatMap { index ->
            val box = glyph.layout.getBoundingBox(index)
            listOf(box.topLeft, box.topRight, box.bottomLeft, box.bottomRight)
        }.map { point ->
            val scaled = point * glyph.scale
            glyph.origin + if (glyph.rotationDegrees == 90f) Offset(-scaled.y, scaled.x) else scaled
        }
        assertEquals(Rect(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y }).values(), record["drawBounds"])
    }

    private fun Map<*, *>.records(key: String): List<Map<*, *>> = (this[key] as? List<*>)?.map { it as Map<*, *> }.orEmpty()

    private fun Rect.values(): List<Float> = listOf(left, top, width, height)
}
