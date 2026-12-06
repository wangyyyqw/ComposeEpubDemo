package dev.composeepub.demo.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PageTurnPaintGeometryTest {
    @Test
    fun `堆叠覆盖前进时邻页底层缓入且灰罩随进度加深`() {
        val geometry = pageTurnPaintGeometry(PageTurnMode.CoverStack, offset = -0.4f, width = 100f)

        assertShift(-40f, geometry.currentShift)
        assertShift(4.8f, geometry.adjacentShift)
        assertFalse(geometry.adjacentOnTop)
        assertShift(60f, requireNotNull(geometry.edgeShadowX))
        assertShift(0.088f, geometry.stackMaskAlpha)
    }

    @Test
    fun `堆叠覆盖后退时当前页慢跟随且邻页盖入`() {
        val geometry = pageTurnPaintGeometry(PageTurnMode.CoverStack, offset = 0.4f, width = 100f)

        assertShift(3.2f, geometry.currentShift)
        assertShift(-60f, geometry.adjacentShift)
        assertTrue(geometry.adjacentOnTop)
        assertShift(40f, requireNotNull(geometry.edgeShadowX))
        assertShift(0.132f, geometry.stackMaskAlpha)
    }

    @Test
    fun `堆叠覆盖零进度不显示纸边阴影或灰罩`() {
        val geometry = pageTurnPaintGeometry(PageTurnMode.CoverStack, offset = 0f, width = 100f)

        assertShift(0f, geometry.currentShift)
        assertNull(geometry.edgeShadowX)
        assertShift(0f, geometry.stackMaskAlpha)
    }

    @Test
    fun `冻结模式前进时底页固定且当前页向外滑出`() {
        val geometry = pageTurnPaintGeometry(PageTurnMode.Cover, offset = -0.4f, width = 100f)

        assertShift(-40f, geometry.currentShift)
        assertShift(0f, geometry.adjacentShift)
        assertFalse(geometry.adjacentOnTop)
        assertShift(60f, requireNotNull(geometry.edgeShadowX))
        assertShift(0f, geometry.stackMaskAlpha)
    }

    @Test
    fun `冻结模式后退时当前页固定且目标页由外侧盖入`() {
        val geometry = pageTurnPaintGeometry(PageTurnMode.Cover, offset = 0.4f, width = 100f)

        assertShift(0f, geometry.currentShift)
        assertShift(-60f, geometry.adjacentShift)
        assertTrue(geometry.adjacentOnTop)
        assertShift(40f, requireNotNull(geometry.edgeShadowX))
        assertShift(0f, geometry.stackMaskAlpha)
    }

    @Test
    fun `水平滑动与无动画沿用原双页相对位移和目标层级`() {
        for (mode in listOf(PageTurnMode.SlideHorizontal, PageTurnMode.None)) {
            val forward = pageTurnPaintGeometry(mode, offset = -0.4f, width = 100f)
            assertShift(-40f, forward.currentShift)
            assertShift(60f, forward.adjacentShift)
            assertTrue(forward.adjacentOnTop)
            assertNull(forward.edgeShadowX)
            assertShift(0f, forward.stackMaskAlpha)

            val backward = pageTurnPaintGeometry(mode, offset = 0.4f, width = 100f)
            assertShift(40f, backward.currentShift)
            assertShift(-60f, backward.adjacentShift)
            assertTrue(backward.adjacentOnTop)
            assertNull(backward.edgeShadowX)
            assertShift(0f, backward.stackMaskAlpha)
        }
    }

    private fun assertShift(expected: Float, actual: Float) = assertEquals(expected, actual, 0.001f)
}
