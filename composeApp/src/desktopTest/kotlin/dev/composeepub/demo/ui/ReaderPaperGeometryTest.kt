package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals

class ReaderPaperGeometryTest {
    @Test
    fun `四侧正文边距独立扣除且绘制原点只取左上`() {
        val geometry = readerPaperGeometry(IntSize(300, 500), 1f, ReaderContentMargins(3f, 7f, 29f, 53f), noCorners)
        assertEquals(IntSize(268, 440), geometry.viewport)
        assertEquals(Offset(3f, 7f), geometry.contentOrigin)
    }

    @Test
    fun `非整数屏幕密度只转换一次且不包含纸外框或安全区`() {
        val margins = ReaderContentMargins(3f, 7f, 29f, 53f)
        val logical = readerPaperGeometry(IntSize(300, 500), 1f, margins, noCorners)
        val physical = readerPaperGeometry(IntSize(750, 1250), 2.5f, margins, noCorners)
        assertEquals(logical.viewport, physical.viewport)
        assertEquals(Offset(7.5f, 17.5f), physical.contentOrigin)
    }

    @Test
    fun `宽纸沿用同一默认四侧值且零边距使用完整纸面`() {
        val defaults = readerPaperGeometry(IntSize(744, 900), 1f, ReaderContentMargins(), noCorners)
        assertEquals(IntSize(704, 868), defaults.viewport)
        assertEquals(Offset(20f, 16f), defaults.contentOrigin)
        val zero = readerPaperGeometry(IntSize(744, 900), 1f, ReaderContentMargins(0f, 0f, 0f, 0f), noCorners)
        assertEquals(IntSize(744, 900), zero.viewport)
        assertEquals(Offset.Zero, zero.contentOrigin)
    }

    @Test
    fun `纸面段距进入阅读样式而不重复扣正文视口`() {
        val preferences = ReaderPreferences(paragraphSpacingPx = 23f)
        val changed = preferences.copy(paragraphSpacingPx = 0f)
        assertEquals(23f, preferences.readerStyle().paragraphSpacing)
        assertEquals(0f, changed.readerStyle().paragraphSpacing)
        assertEquals(preferences.fontSizePx, preferences.readerStyle().fontSize)
        assertEquals(readerPaperGeometry(IntSize(300, 500), 1f, preferences.margins, preferences.cornerInfo),
            readerPaperGeometry(IntSize(300, 500), 1f, changed.margins, changed.cornerInfo))
    }

    @Test
    fun `小纸面不足正文边距时视口为零而非负值`() {
        val geometry = readerPaperGeometry(IntSize(10, 20), 2f, ReaderContentMargins(), noCorners)
        assertEquals(IntSize.Zero, geometry.viewport)
        assertEquals(Offset(40f, 32f), geometry.contentOrigin)
    }

    @Test
    fun `四角信息按启用页眉页脚预留正文高度且不改变横宽`() {
        val size = IntSize(300, 500)
        val margins = ReaderContentMargins(3f, 7f, 29f, 53f)
        val none = readerPaperGeometry(size, 1f, margins, noCorners)
        val both = readerPaperGeometry(size, 1f, margins, ReaderCornerInfo())
        val headerOnly = ReaderCornerInfo(
            topLeft = ReaderCornerContent.ChapterTitle,
            topRight = ReaderCornerContent.Hidden,
            bottomLeft = ReaderCornerContent.Hidden,
            bottomRight = ReaderCornerContent.Hidden,
        )
        val footerOnly = ReaderCornerInfo(
            topLeft = ReaderCornerContent.Hidden,
            topRight = ReaderCornerContent.Hidden,
            bottomLeft = ReaderCornerContent.Hidden,
            bottomRight = ReaderCornerContent.Progress,
        )
        val header = readerPaperGeometry(size, 1f, margins, headerOnly)
        val footer = readerPaperGeometry(size, 1f, margins, footerOnly)

        assertEquals(IntSize(268, 440), none.viewport)
        assertEquals(Offset(3f, 7f), none.contentOrigin)
        assertEquals(IntSize(268, 370), both.viewport)
        assertEquals(Offset(3f, 43f), both.contentOrigin)
        assertEquals(IntSize(268, 404), header.viewport)
        assertEquals(Offset(3f, 43f), header.contentOrigin)
        assertEquals(IntSize(268, 406), footer.viewport)
        assertEquals(Offset(3f, 7f), footer.contentOrigin)

        val physical = readerPaperGeometry(IntSize(750, 1250), 2.5f, margins, ReaderCornerInfo())
        assertEquals(both.viewport, physical.viewport)
        assertEquals(Offset(7.5f, 107.5f), physical.contentOrigin)
    }
}

private val noCorners = ReaderCornerInfo(
    topLeft = ReaderCornerContent.Hidden,
    topRight = ReaderCornerContent.Hidden,
    bottomLeft = ReaderCornerContent.Hidden,
    bottomRight = ReaderCornerContent.Hidden,
)
