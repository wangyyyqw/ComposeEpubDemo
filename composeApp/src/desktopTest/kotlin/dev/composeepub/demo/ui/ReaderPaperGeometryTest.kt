package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals

class ReaderPaperGeometryTest {
    @Test
    fun `四侧正文边距独立扣除且绘制原点只取左上`() {
        val geometry = readerPaperGeometry(IntSize(300, 500), 1f, ReaderContentMargins(3f, 7f, 29f, 53f))
        assertEquals(IntSize(268, 440), geometry.viewport)
        assertEquals(Offset(3f, 7f), geometry.contentOrigin)
    }

    @Test
    fun `非整数屏幕密度只转换一次且不包含纸外框或安全区`() {
        val margins = ReaderContentMargins(3f, 7f, 29f, 53f)
        val logical = readerPaperGeometry(IntSize(300, 500), 1f, margins)
        val physical = readerPaperGeometry(IntSize(750, 1250), 2.5f, margins)
        assertEquals(logical.viewport, physical.viewport)
        assertEquals(Offset(7.5f, 17.5f), physical.contentOrigin)
    }

    @Test
    fun `宽纸沿用同一默认四侧值且零边距使用完整纸面`() {
        val defaults = readerPaperGeometry(IntSize(744, 900), 1f, ReaderContentMargins())
        assertEquals(IntSize(704, 868), defaults.viewport)
        assertEquals(Offset(20f, 16f), defaults.contentOrigin)
        val zero = readerPaperGeometry(IntSize(744, 900), 1f, ReaderContentMargins(0f, 0f, 0f, 0f))
        assertEquals(IntSize(744, 900), zero.viewport)
        assertEquals(Offset.Zero, zero.contentOrigin)
    }

    @Test
    fun `小纸面不足正文边距时视口为零而非负值`() {
        val geometry = readerPaperGeometry(IntSize(10, 20), 2f, ReaderContentMargins())
        assertEquals(IntSize.Zero, geometry.viewport)
        assertEquals(Offset(40f, 32f), geometry.contentOrigin)
    }
}
