@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package dev.composeepub.demo.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import dev.composeepub.compose.EpubReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Surface
import kotlin.coroutines.coroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** 实际Compose纸面调用新入口；保持原正文测量、密度与绘制原点。 */
class EpubMeasuredContentPaperTest {
    @Test
    fun `分页纸面实测正文进入正式下限且不重复扣边距`() = checkPaper(ReadingLayoutMode.Paged)

    @Test
    fun `连续滚动纸面实测正文进入正式下限且不重复扣边距`() = checkPaper(ReadingLayoutMode.ContinuousScroll)

    private fun checkPaper(mode: ReadingLayoutMode) = withDisplayBoxBook(DisplayBoxBookSpec("<p>正式正文</p>")) { book ->
        val directory = displayBoxCacheDirectory()
        val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal)
        try {
            withDisplayBoxSession(book, resources) { reader, _ ->
                reader.setReadingLayoutMode(mode)
                for (density in listOf(1f, 2.5f)) renderMeasuredPaper(reader, mode, density)
            }
        } finally { resources.close(); removeDisplayBoxCache(directory) }
    }
}

private suspend fun renderMeasuredPaper(reader: ReaderSession, mode: ReadingLayoutMode, density: Float) {
    val preferences = ReaderPreferences(
        margins = ReaderContentMargins(3f, 7f, 9f, 13f), showDeviceStatus = false,
        cornerInfo = ReaderCornerInfo(ReaderCornerContent.Hidden, ReaderCornerContent.Hidden,
            ReaderCornerContent.Hidden, ReaderCornerContent.Hidden),
    )
    val size = IntSize((72 * density).toInt(), (120 * density).toInt())
    val geometry = readerPaperGeometry(size, density, preferences.margins, preferences.cornerInfo)
    assertEquals(IntSize(60, 100), geometry.viewport)
    assertEquals(Offset(3 * density, 7 * density), geometry.contentOrigin)
    // 安全区外增加的宽高超过最小视口补偿，漏扣任一方向都会改变最终分页。
    val window = IntSize(size.width + 60, size.height + 90)
    val scene = CanvasLayersComposeScene(size = window, density = Density(density), coroutineContext = coroutineContext)
    val surface = Surface.makeRasterN32Premul(window.width, window.height)
    val turn = PageTurn(reader, CoroutineScope(coroutineContext))
    val version = reader.navigationVersion
    try {
        scene.setContent {
            EpubReader(reader, WindowInsets(20, 60, 40, 30), Modifier.fillMaxSize(),
                preferences.copy(readingLayoutMode = mode), turn, enabled = true, onOpenMenu = {})
        }
        withTimeout(5_000) {
            do {
                scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
                delay(1)
            } while (reader.navigationVersion == version || reader.currentPage == null || reader.currentChapterPending)
        }
        val page = assertNotNull(reader.currentPage)
        assertEquals(IntSize(80, 120), IntSize(page.viewportWidth, page.viewportHeight))
    } finally { scene.close(); surface.close() }
}
