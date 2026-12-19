import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubPageData
import dev.composeepub.engine.EpubPalette
import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.read
import okio.Path

suspend fun readPages(engine: EpubEngine, path: Path, onFrame: ((String, ImageBitmap) -> Unit)? = null) {
    engine.read(EpubReadingRequest(path)) { book ->
        val first = book.layout(360, 480, fontSize = 18f)
        println("《${book.title}》  ${book.chapterTitle}")
        println(first.sourceText)
        val turned = if (onFrame == null) book.turnPage(forward = true)
        else drawTurn(book, first.data, onFrame)
        if (turned) {
            println("—— 下一页 ——")
            println(book.currentPage?.sourceText)
        }
        println("原文位置 ${book.currentCfi}")
    }
}

private fun EpubPageData.openingMarks() = boundsForRange(firstOffset, minOf(firstOffset + 6, endOffset))

private fun EpubPageData.prepareFrame(palette: EpubPalette) =
    preparePaint(palette).withImageRenderer { image, bounds ->
        val replace = image.bitmap == null && image.drawMissingPlaceholder
        if (replace) drawRect(palette.text.copy(alpha = .16f), bounds.topLeft, bounds.size)
        replace
    }

private suspend fun drawTurn(
    book: EpubReadingSession,
    page: EpubPageData,
    onFrame: (String, ImageBitmap) -> Unit,
): Boolean {
    val current = page.prepareFrame(EpubPalette(Color.White, Color.Black))
    val marks = page.openingMarks()
    val size = Size(page.width.toFloat(), page.height.toFloat())
    val scope = CanvasDrawScope()
    fun frame(name: String, draw: DrawScope.() -> Unit) {
        val image = ImageBitmap(page.width, page.height)
        scope.draw(Density(1f), LayoutDirection.Ltr, Canvas(image), size, draw)
        onFrame(name, image)
    }
    frame("01-current") { current.draw(this, Offset.Zero, marks, Color(0x66FFD54F)) }
    return book.turnPageWithPreview(forward = true) { target ->
        val next = target.prepareFrame(EpubPalette(Color(0xFF1A2333), Color.White))
        val incoming = target.openingMarks()
        frame("02-half") {
            current.draw(this, Offset.Zero, marks, Color(0x66FFD54F))
            val edge = size.width / 2f
            clipRect(left = edge) {
                translate(edge) { next.draw(this, Offset.Zero, incoming, Color(0x6650C5FF)) }
            }
        }
        frame("03-next") { next.draw(this, Offset.Zero, incoming, Color(0x6650C5FF)) }
        true
    }
}
