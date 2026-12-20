package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertTrue

class TextStyleCacheTest {
    @Test
    fun 前台变色绘制与后台测量不同段落可同时完成() = runBlocking {
        val resolver = createFontFamilyResolver()
        val measure = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
        val title = withTextStyleCache { measure.measure("明月照江面", TextStyle(fontSize = 18.sp)) }
        val busy = MutableStateFlow(false)
        fun <T> access(action: () -> T): T = withTextStyleCache {
            assertTrue(busy.compareAndSet(false, true), "排版与绘制同时进入文字缓存")
            try { action() } finally { busy.value = false }
        }
        val ready = CompletableDeferred<Unit>()
        val worker = launch(Dispatchers.Default) {
            val other = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
            ready.complete(Unit)
            repeat(120) { index ->
                val style = TextStyle(fontSize = 16.sp, letterSpacing = (index / 100f).sp)
                val line = access { other.measure("第${index}段正文", style, skipCache = true) }
                assertTrue(line.size.width > 0)
            }
        }
        val bitmap = ImageBitmap(160, 48)
        ready.await()
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, Canvas(bitmap), Size(160f, 48f)) {
            repeat(120) { index ->
                access { drawText(title, color = Color(0, 0, index)) }
            }
        }
        worker.join()
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.readPixels(pixels)
        assertTrue(pixels.any { it != 0 })
    }
}
