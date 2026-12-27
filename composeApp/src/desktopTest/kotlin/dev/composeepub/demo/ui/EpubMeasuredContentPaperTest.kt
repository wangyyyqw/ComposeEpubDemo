@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package dev.composeepub.demo.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import dev.composeepub.compose.EpubReader
import dev.composeepub.demo.layout.ReaderPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Surface
import kotlin.coroutines.coroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 实际Compose纸面调用新入口；保持原正文测量、密度与绘制原点。 */
class EpubMeasuredContentPaperTest {
    @Test
    fun `分页纸面实测正文进入正式下限且不重复扣边距`() = checkPaper(ReadingLayoutMode.Paged)

    @Test
    fun `连续滚动纸面实测正文进入正式下限且不重复扣边距`() = checkPaper(ReadingLayoutMode.ContinuousScroll)

    @Test
    fun `正式入口旋转视口只在几何变化时重排并保留阅读锚点`() =
        withDisplayBoxBook(DisplayBoxBookSpec("<p>${"旋转正文 ".repeat(240)}</p>")) { book ->
            val directory = displayBoxCacheDirectory()
            val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal)
            try {
                withDisplayBoxSession(book, resources) { reader, _ -> checkRotatedViewport(reader) }
            } finally { resources.close(); removeDisplayBoxCache(directory) }
        }

    @Test
    fun `固定版面满版图切换模式复用同几何分页且纸面原点变化重排`() =
        withDisplayBoxBook(DisplayBoxBookSpec(
            "<img src='picture.png'/>", layout = "fixed-page", flags = "duokan-page-fullscreen",
        )) { book ->
            val directory = displayBoxCacheDirectory()
            val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal)
            try {
                withDisplayBoxSession(book, resources) { reader, _ -> checkFullscreenPaper(reader) }
            } finally { resources.close(); removeDisplayBoxCache(directory) }
        }

    @Test
    fun `分页首帧取得实测尺寸后启动分页且真实零宽仍暂停`() =
        withDisplayBoxBook(DisplayBoxBookSpec("<p>首帧实测正文</p>")) { book ->
            val directory = displayBoxCacheDirectory()
            val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal)
            try {
                withDisplayBoxSession(book, resources) { reader, _ ->
                    val size = IntSize(220, 160)
                    val preferences = measuredPreferences()
                    withMeasuredScene(reader, size) { scene, turn, frame ->
                        scene.setContent { EpubReader(reader, Modifier.fillMaxSize(), preferences, turn) }
                        frame()
                        withTimeout(5_000) {
                            while (reader.currentPage == null) delay(1)
                        }
                        assertEquals(size, assertNotNull(reader.currentPage).measuredViewport())
                        scene.size = IntSize(0, size.height)
                        frame()
                        withTimeout(5_000) {
                            while (reader.currentPage != null) delay(1)
                        }
                    }
                }
            } finally { resources.close(); removeDisplayBoxCache(directory) }
        }

    @Test
    fun `正式阅读组件同尺寸模式往返复用原分页`() = withDisplayBoxBook(DisplayBoxBookSpec("<p>${"模式切换正文 ".repeat(120)}</p>")) { book ->
        val directory = displayBoxCacheDirectory()
        val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal)
        try {
            withDisplayBoxSession(book, resources) { reader, _ ->
                val preferences = mutableStateOf(ReaderPreferences(
                    readingLayoutMode = ReadingLayoutMode.Paged,
                    margins = ReaderContentMargins(0f, 0f, 0f, 0f),
                    showDeviceStatus = false,
                    cornerInfo = ReaderCornerInfo(ReaderCornerContent.Hidden, ReaderCornerContent.Hidden,
                        ReaderCornerContent.Hidden, ReaderCornerContent.Hidden),
                ))
                val size = IntSize(220, 160)
                val scene = CanvasLayersComposeScene(size = size, density = Density(1f), coroutineContext = coroutineContext)
                val surface = Surface.makeRasterN32Premul(size.width, size.height)
                val turn = PageTurn(reader, CoroutineScope(coroutineContext))
                try {
                    scene.setContent {
                        EpubReader(reader, WindowInsets(0, 0, 0, 0), Modifier.fillMaxSize(), preferences.value, turn, true, {})
                    }
                    withTimeout(5_000) {
                        while (reader.currentPage == null || reader.currentChapterPending) {
                            scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
                            delay(1)
                        }
                    }
                    val page = assertNotNull(reader.currentPage)
                    val version = reader.navigationVersion
                    preferences.value = preferences.value.copy(readingLayoutMode = ReadingLayoutMode.ContinuousScroll)
                    withTimeout(5_000) {
                        while (reader.navigationVersion == version || reader.currentPage == null || reader.currentChapterPending) {
                            scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
                            delay(1)
                        }
                    }
                    val scrollVersion = reader.navigationVersion
                    assertEquals(version + 1, scrollVersion)
                    assertSame(page, reader.currentPage)
                    preferences.value = preferences.value.copy(readingLayoutMode = ReadingLayoutMode.Paged)
                    withTimeout(5_000) {
                        while (reader.navigationVersion == scrollVersion || reader.currentPage == null || reader.currentChapterPending) {
                            scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
                            delay(1)
                        }
                    }
                    val returnedPage = assertNotNull(reader.currentPage)
                    assertEquals(scrollVersion + 1, reader.navigationVersion)
                    assertSame(page, returnedPage)
                    assertEquals(ReadingLayoutMode.Paged, reader.readingLayoutMode)
                } finally { scene.close(); surface.close() }
            }
        } finally { resources.close(); removeDisplayBoxCache(directory) }
    }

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

private fun measuredPreferences(margins: ReaderContentMargins = ReaderContentMargins(0f, 0f, 0f, 0f)) =
    ReaderPreferences(
        readingLayoutMode = ReadingLayoutMode.Paged,
        margins = margins, showDeviceStatus = false,
        cornerInfo = ReaderCornerInfo(ReaderCornerContent.Hidden, ReaderCornerContent.Hidden,
            ReaderCornerContent.Hidden, ReaderCornerContent.Hidden),
    )

private suspend fun withMeasuredScene(
    reader: ReaderSession, size: IntSize,
    test: suspend (ComposeScene, PageTurn, () -> Unit) -> Unit,
) {
    val scene = CanvasLayersComposeScene(size = size, density = Density(1f), coroutineContext = coroutineContext)
    val edge = maxOf(size.width, size.height)
    val surface = Surface.makeRasterN32Premul(edge, edge)
    val turn = PageTurn(reader, CoroutineScope(coroutineContext))
    try {
        test(scene, turn) { scene.render(surface.canvas.asComposeCanvas(), System.nanoTime()) }
    } finally { scene.close(); surface.close() }
}

private suspend fun awaitMeasuredPage(
    reader: ReaderSession, frame: () -> Unit, ready: (ReaderPage) -> Boolean,
): ReaderPage = withTimeout(5_000) {
    var page: ReaderPage?
    do {
        frame()
        delay(1)
        page = reader.currentPage
    } while (page == null || reader.currentChapterPending || !ready(page))
    page
}

private fun ReaderPage.measuredViewport() = IntSize(viewportWidth, viewportHeight)

private suspend fun checkRotatedViewport(reader: ReaderSession) {
    val portrait = IntSize(220, 320)
    val landscape = IntSize(portrait.height, portrait.width)
    val preferences = measuredPreferences()
    val enabled = mutableStateOf(true)
    withMeasuredScene(reader, portrait) { scene, turn, frame ->
        scene.setContent { EpubReader(reader, Modifier.fillMaxSize(), preferences, turn, enabled.value) }
        awaitMeasuredPage(reader, frame) { it.measuredViewport() == portrait }
        reader.commit(PageTarget(0, 1))
        assertEquals(1, reader.currentPageIndex)
        val page = assertNotNull(reader.currentPage)
        val anchor = assertNotNull(reader.readingCfi)
        val version = reader.navigationVersion
        enabled.value = false
        assertSame(page, awaitMeasuredPage(reader, frame) { it.measuredViewport() == portrait })
        assertEquals(version, reader.navigationVersion)

        scene.size = landscape
        val rotated = awaitMeasuredPage(reader, frame) { it.measuredViewport() == landscape }
        assertEquals(version + 1, reader.navigationVersion)
        assertNotSame(page, rotated)
        assertEquals(anchor, reader.readingCfi)
        assertTrue(reader.isCfiOnCurrentPage(anchor))
    }
}

private suspend fun checkFullscreenPaper(reader: ReaderSession) {
    val preferences = mutableStateOf(measuredPreferences(ReaderContentMargins(0f, 0f, 20f, 0f)))
    val viewport = IntSize(220, 180)
    withMeasuredScene(reader, IntSize(240, 180)) { scene, turn, frame ->
        scene.setContent { EpubReader(reader, Modifier.fillMaxSize(), preferences.value, turn) }
        val page = awaitMeasuredPage(reader, frame) { it.measuredViewport() == viewport }
        val image = page.images.single()
        val anchor = assertNotNull(image.cfi)
        assertNotNull(image.bitmap)
        assertFalse(assertNotNull(image.fullPagePaint).contain)
        val version = reader.navigationVersion

        preferences.value = preferences.value.copy(readingLayoutMode = ReadingLayoutMode.ContinuousScroll)
        val scroll = awaitMeasuredPage(reader, frame) { reader.navigationVersion > version }
        assertSame(page, scroll)
        val scrollVersion = reader.navigationVersion
        assertEquals(version + 1, scrollVersion)

        // 正文宽高保持不变，左右边距交换只移动出血纸面相对正文的原点。
        preferences.value = preferences.value.copy(margins = ReaderContentMargins(20f, 0f, 0f, 0f))
        val shifted = awaitMeasuredPage(reader, frame) { reader.navigationVersion > scrollVersion }
        assertEquals(scrollVersion + 1, reader.navigationVersion)
        assertNotSame(page, shifted)
        assertEquals(viewport, shifted.measuredViewport())
        assertEquals(image.rect, shifted.images.single().rect)
        assertEquals(anchor, shifted.images.single().cfi)
        assertFalse(assertNotNull(shifted.images.single().fullPagePaint).contain)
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
