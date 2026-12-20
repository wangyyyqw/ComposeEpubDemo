import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubPageData
import dev.composeepub.engine.EpubPalette
import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.read
import okio.Path

/** 当前页还会用于合成中间帧，回调只读取位图。 */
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
    val size = Size(page.width.toFloat(), page.height.toFloat())
    val scope = CanvasDrawScope()
    fun frame(draw: DrawScope.() -> Unit): ImageBitmap {
        val image = ImageBitmap(page.width, page.height)
        scope.draw(Density(1f), LayoutDirection.Ltr, Canvas(image), size, draw)
        return image
    }
    val current = frame {
        page.prepareFrame(EpubPalette(Color.White, Color.Black))
            .draw(this, Offset.Zero, page.openingMarks(), Color(0x66FFD54F))
    }
    onFrame("01-current", current)
    return book.turnPageWithPreview(forward = true) { target ->
        val next = frame {
            target.prepareFrame(EpubPalette(Color(0xFF1A2333), Color.White))
                .draw(this, Offset.Zero, target.openingMarks(), Color(0x6650C5FF))
        }
        // 动画只移动和裁剪两张快照，避免在不同画布原点重新绘制字形和渐变。
        val half = frame {
            val edge = (page.width / 2).toFloat()
            clipRect(right = edge) { drawImage(current) }
            drawImage(next, topLeft = Offset(edge, 0f))
        }
        onFrame("02-half", half)
        onFrame("03-next", next)
        true
    }
}
