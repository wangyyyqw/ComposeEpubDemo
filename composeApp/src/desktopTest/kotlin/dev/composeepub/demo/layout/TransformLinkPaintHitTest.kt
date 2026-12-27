package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface

/** Spectacular #36：冻结变换样例的链接文字实绘、反变换命中与原坐标负对照。 */
class TransformLinkPaintHitTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 四种复合变换的链接像素与命中坐标一致() {
        val cases = listOf(
            Case("t1", Color(0xcc, 0xe5, 0xff)),
            Case("t2", Color(0xff, 0xe0, 0xe0)),
            Case("t3", Color(0xe0, 0xff, 0xe0)),
            Case("t4", Color(0xff, 0xf0, 0xcc)),
        )
        val chapter = chapter(cases)
        val styled = styleChapter(chapter)
        val page = paginateChapter(chapter, styled, 320, 480, measurer, trimTextEdges = false).single()
        val pixels = paint(page)
        val cfi = ChapterCfiIndex(chapter)
        val coordinates = ChapterTextCoordinates(chapter, styled)
        val links = chapter.links.associateBy { it.href }

        for (case in cases) {
            val link = assertNotNull(links["#${case.id}"])
            val (line, run) = page.lines.asSequence().flatMap { line ->
                line.sourceRuns.asSequence().filter { it.domPath.take(link.sourcePath.size) == link.sourcePath }.map { line to it }
            }.first()
            val group = assertNotNull(page.paintGroups.singleOrNull { it.id == line.paintGroupId })
            val raw = line.textLayout.getBoundingBox(run.layoutStart).translate(line.layoutOrigin).intersect(line.rect)
            val moved = transformed(raw.center, group.borderBox, case.id)
            val hit = assertNotNull(page.hitTest(moved, cfi), "${case.id} 变换后字形中心应可命中")
            assertEquals(link.href, coordinates.nearestLink(hit.point.sourcePath)?.href, case.id)
            assertNotEquals(link.href, page.hitTest(raw.center, cfi)?.let { coordinates.nearestLink(it.point.sourcePath)?.href },
                "${case.id} 未变换坐标不得命中同一链接")

            val range = page.boundsForRange(run.firstOffset, run.endOffset)
            val ink = assertNotNull(pixels.firstInk(range), case.id)
            val pixelHit = assertNotNull(page.hitTest(ink, cfi), case.id)
            assertEquals(link.href, coordinates.nearestLink(pixelHit.point.sourcePath)?.href)
            val background = transformed(Offset(group.borderBox.left + 30f, group.borderBox.bottom - 8f), group.borderBox, case.id)
            assertEquals(case.background.toArgb(), pixels.color(background.x.toInt(), background.y.toInt()), case.id)
        }
    }

    private fun Raster.firstInk(bounds: List<Rect>): Offset? {
        for (rect in bounds) {
            for (y in rect.top.toInt().coerceAtLeast(0)..<rect.bottom.toInt().coerceAtMost(colors.size / width)) {
                for (x in rect.left.toInt().coerceAtLeast(0)..<rect.right.toInt().coerceAtMost(width)) {
                    if (color(x, y).isInk()) return Offset(x + .5f, y + .5f)
                }
            }
        }
        return null
    }

    private fun chapter(cases: List<Case>): EpubChapter {
        val body = cases.map { case -> EpubElement("div", mapOf("class" to case.id), listOf(
            EpubElement("a", mapOf("href" to "#${case.id}"), listOf(EpubText("X"))),
        )) }
        // 各组之间额外留白，防止旋转的下一组覆盖前一组的像素采样点。
        val css = buildString {
            append("body{margin:0;padding:0;font-family:builtin_song;font-size:17px}")
            append("div{width:240px;height:48px;margin:40px 0;padding:0 0 0 120px;box-sizing:border-box;font-size:15px;line-height:48px}")
            append("a{color:#000;text-decoration:none;font:20px/24px monospace}")
            append(".t1{transform:translate(20px,10px);background:#cce5ff}")
            append(".t2{transform:scale(.8);transform-origin:left top;background:#ffe0e0}")
            append(".t3{transform:rotate(15deg);padding-left:4px;line-height:24px;background:#e0ffe0}")
            append(".t4{transform:translateX(-10px) scaleX(1.2);padding-left:50px;background:#fff0cc}")
        }
        return EpubChapter(0, "OPS/transform-links.xhtml", EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), body))), listOf(EpubStyleSheet("OPS/transform-links.css", css)))
    }

    private fun transformed(point: Offset, box: Rect, id: String): Offset = when (id) {
        "t1" -> point + Offset(20f, 10f)
        "t2" -> box.topLeft + (point - box.topLeft) * .8f
        "t3" -> {
            val radians = 15f * PI.toFloat() / 180f
            val relative = point - box.center
            box.center + Offset(relative.x * cos(radians) - relative.y * sin(radians),
                relative.x * sin(radians) + relative.y * cos(radians))
        }
        else -> Offset(box.center.x + (point.x - box.center.x) * 1.2f - 10f, point.y)
    }

    private data class Case(val id: String, val background: Color)
    private data class Raster(val width: Int, val colors: IntArray) {
        fun color(x: Int, y: Int): Int = colors[y * width + x]
    }

    private fun paint(page: ReaderPage): Raster = Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
            Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
            drawRect(Color.White)
            drawReaderPage(page)
        }
        Bitmap().use { bitmap ->
            check(bitmap.allocPixels(surface.imageInfo))
            surface.makeImageSnapshot().use { check(it.readPixels(bitmap)) }
            Raster(page.viewportWidth, IntArray(page.viewportWidth * page.viewportHeight) { index ->
                bitmap.getColor(index % page.viewportWidth, index / page.viewportWidth)
            })
        }
    }

    private fun Int.isInk(): Boolean {
        val color = Color(this)
        return color.red < .12f && color.green < .12f && color.blue < .12f
    }
}
