package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SkiaGraphicsContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderPagePaint
import dev.composeepub.demo.layout.ReaderPaintPalette
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(InternalComposeUiApi::class)
class ReaderPageSnapshotCacheTest {
    @Test
    fun `共享图层捕获复用图像并在清理与异常时释放平台图层`() = runBlocking {
        val context = SkiaGraphicsContext()
        val cache = ReaderPageSnapshotCache()
        val key = key()
        cache.retain(setOf(key))
        try {
            val captured = assertNotNull(cache.capture(key, context) { drawRect(Color.Red) })
            assertEquals(20, captured.width)
            assertEquals(10, captured.height)
            assertSame(captured, cache.capture(key, context) { error("缓存命中时不得重绘") })
            assertEquals(0, context.activeGraphicsLayersCount)
            assertEquals(1, cache.usage.entries)
            assertEquals(800L, cache.usage.estimatedBytes)

            cache.clear()
            assertEquals(0, cache.usage.entries)
            assertEquals(0L, cache.usage.estimatedBytes)
            val mutableHighlights = mutableListOf(Rect.Zero)
            val frozenKey = key().let { key ->
                ReaderPageSnapshotKey(key.page, key.paint, key.pixelSize, key.density, key.layoutDirection,
                    key.contentOrigin, mutableHighlights)
            }
            mutableHighlights += Rect(1f, 1f, 2f, 2f)
            assertEquals(1, frozenKey.highlights.size)
            assertFailsWith<IllegalStateException> {
                cache.retain(setOf(key))
                runBlocking { cache.capture(key, context) { error("绘制失败") } }
            }
            assertEquals(0, context.activeGraphicsLayersCount)
        } finally {
            cache.clear()
            context.dispose()
        }
    }

    @Test
    fun `两页窗口遵守预算并在页面外观变化或换页时丢弃旧快照`() = runBlocking {
        val context = SkiaGraphicsContext()
        val cache = ReaderPageSnapshotCache(maxEntries = 2, maxEstimatedBytes = 2_400)
        val first = key()
        val second = key(page = page())
        val third = key(page = page())
        try {
            cache.retain(setOf(first, second))
            assertNotNull(cache.capture(first, context) { drawRect(Color.Red) })
            assertNotNull(cache.capture(second, context) { drawRect(Color.Blue) })
            assertEquals(2, cache.usage.entries)
            assertEquals(1_600L, cache.usage.estimatedBytes)
            assertNull(cache.capture(third, context) { drawRect(Color.Green) })

            cache.retain(setOf(second, third))
            assertNull(cache.get(first))
            assertNotNull(cache.capture(third, context) { drawRect(Color.Green) })
            assertEquals(2, cache.usage.entries)
            assertEquals(1_600L, cache.usage.estimatedBytes)
            assertTrue(cache.usage.estimatedBytes <= cache.usage.budgetBytes)

            val changedAppearance = withOrigin(second, Offset(1f, 0f))
            cache.retain(setOf(changedAppearance))
            assertEquals(0, cache.usage.entries)
            assertNull(cache.get(second))
        } finally {
            cache.clear()
            context.dispose()
        }
    }

    @Test
    fun `捕获峰值超预算时不创建图层且保留窗口不能超出条目上限`() = runBlocking {
        val context = SkiaGraphicsContext()
        val key = key()
        val tiny = ReaderPageSnapshotCache(maxEntries = 1, maxEstimatedBytes = 799)
        try {
            tiny.retain(setOf(key))
            assertNull(tiny.capture(key, context) { drawRect(Color.Red) })
            assertEquals(0, context.activeGraphicsLayersCount)
            assertFailsWith<IllegalArgumentException> { tiny.retain(setOf(key, withOrigin(key, Offset(2f, 0f)))) }
            Unit
        } finally {
            tiny.clear()
            context.dispose()
        }
    }

    private fun key(page: ReaderPage = page()): ReaderPageSnapshotKey = ReaderPageSnapshotKey(
        page = page,
        paint = ReaderPagePaint(ReaderPaintPalette(Color.White, Color.Black), emptyMap()),
        pixelSize = IntSize(20, 10),
        density = Density(1f),
        layoutDirection = LayoutDirection.Ltr,
        contentOrigin = Offset.Zero,
        highlights = listOf(Rect.Zero),
    )

    private fun withOrigin(key: ReaderPageSnapshotKey, origin: Offset) = ReaderPageSnapshotKey(
        page = key.page,
        paint = key.paint,
        pixelSize = key.pixelSize,
        density = key.density,
        layoutDirection = key.layoutDirection,
        contentOrigin = origin,
        highlights = key.highlights,
    )

    private fun page() = ReaderPage(
        spineIndex = 0,
        chapterPath = "OPS/chapter.xhtml",
        viewportWidth = 20,
        viewportHeight = 10,
        firstOffset = 0,
        endOffset = 0,
        sourceText = "",
        firstCfi = null,
        endCfi = null,
        lines = emptyList(),
        images = emptyList(),
        backgrounds = emptyList(),
        textSlices = emptyList(),
    )
}
