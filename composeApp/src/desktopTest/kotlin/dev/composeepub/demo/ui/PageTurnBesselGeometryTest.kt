package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PageTurnBesselGeometryTest {
    @Test
    fun `冻结输入恢复完整角点与折痕`() {
        val geometry = requireNotNull(PageTurnBesselGeometry.resolve(Size(1000f, 1500f), Offset(600f, 1000f)))

        assertOffset(Offset(600f, 1000f), geometry.a)
        assertOffset(Offset(1000f, 1500f), geometry.f)
        assertOffset(Offset(487.5f, 1500f), geometry.e)
        assertOffset(Offset(1000f, 1090f), geometry.h)
        assertOffset(Offset(231.25f, 1500f), geometry.c)
        assertOffset(Offset(1000f, 885f), geometry.j)
        assertOffset(Offset(543.75f, 1250f), geometry.b)
        assertOffset(Offset(800f, 1045f), geometry.k)
        assertOffset(Offset(437.5f, 1437.5f), geometry.d)
        assertOffset(Offset(950f, 1027.5f), geometry.i)
    }

    @Test
    fun `纸背反射映射抓取点到页角并固定两条边界曲线端点`() {
        val geometry = requireNotNull(PageTurnBesselGeometry.resolve(Size(1000f, 1500f), Offset(600f, 1000f)))
        val matrix = geometry.reflectionMatrix()

        assertOffset(geometry.f, transform(matrix.values, geometry.a))
        assertOffset(geometry.e, transform(matrix.values, geometry.e))
        assertOffset(geometry.h, transform(matrix.values, geometry.h))
    }

    @Test
    fun `空尺寸与非有限输入返回空结果`() {
        assertNull(PageTurnBesselGeometry.resolve(Size.Zero, Offset.Zero))
        assertNull(PageTurnBesselGeometry.resolve(Size(320f, 700f), Offset(Float.NaN, 1f)))
        assertNull(PageTurnBesselGeometry.resolve(Size(Float.POSITIVE_INFINITY, 700f), Offset.Zero))
    }

    @Test
    fun `高屏上下角越界触摸的点位路径和反射保持有限`() {
        val size = Size(320f, 700f)
        for (top in listOf(false, true)) {
            for (touchX in listOf(320f, 90f, 0f, -160f, -320f)) {
                val touch = Offset(touchX, if (top) 650f else 50f)
                val geometry = requireNotNull(PageTurnBesselGeometry.resolve(size, touch, top = top))
                val front = geometry.frontPath()
                val back = geometry.backPath(front)

                assertTrue(matrixValuesFinite(geometry.reflectionMatrix().values))
                assertTrue(pathBoundsFinite(front))
                assertTrue(pathBoundsFinite(back))
                assertOffset(geometry.a, transform(geometry.reflectionMatrix().values, geometry.f))
                assertTrue(geometry.c.x >= -160.001f)
                assertTrue(geometry.e.x >= -0.001f)
            }

            val farVerticalTouch = Offset(90f, if (top) 500f else 200f)
            val constrained = requireNotNull(PageTurnBesselGeometry.resolve(size, farVerticalTouch, top = top))
            assertTrue(abs(constrained.a.y - constrained.f.y) < size.width)
            assertTrue(top == (constrained.a.y < size.height / 2f))
        }
    }

    @Test
    fun `水平边缘翻折路径贯穿全高且纸背边界落在折痕`() {
        val size = Size(320f, 480f)
        val touch = Offset(220f, 240f)
        val geometry = requireNotNull(PageTurnBesselGeometry.resolve(size, touch, horizontal = true))
        val front = geometry.frontPath()
        val back = geometry.backPath(front)
        val bounds = back.getBounds()
        val radius = minOf(
            size.width * 0.16f,
            minOf(size.width - touch.x, size.width + touch.x) * 0.8f / PI.toFloat(),
        )
        val expectedCreaseX = (size.width + touch.x) / 2f - PI.toFloat() * radius / 2f + radius

        assertOffset(touch, geometry.a)
        assertOffset(Offset(size.width, touch.y), geometry.f)
        assertEquals(touch.x, bounds.left, 0.001f)
        assertEquals(0f, bounds.top, 0.001f)
        assertEquals(size.height, bounds.bottom, 0.001f)
        assertEquals(geometry.d.x, bounds.right, 0.001f)
        assertEquals(expectedCreaseX, geometry.d.x, 0.001f)
        assertOffset(touch, transform(geometry.reflectionMatrix().values, geometry.f))
    }

    private fun assertOffset(expected: Offset, actual: Offset) {
        assertEquals(expected.x, actual.x, 0.001f)
        assertEquals(expected.y, actual.y, 0.001f)
    }

    private fun transform(matrix: FloatArray, point: Offset) = Offset(
        matrix[0] * point.x + matrix[4] * point.y + matrix[12],
        matrix[1] * point.x + matrix[5] * point.y + matrix[13],
    )

    private fun pathBoundsFinite(path: Path): Boolean {
        val bounds = path.getBounds()
        return bounds.left.isFinite() && bounds.top.isFinite() &&
            bounds.right.isFinite() && bounds.bottom.isFinite()
    }

    private fun matrixValuesFinite(values: FloatArray): Boolean = values.all { it.isFinite() }
}
