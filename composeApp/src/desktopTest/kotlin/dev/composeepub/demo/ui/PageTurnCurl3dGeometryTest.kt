package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PageTurnCurl3dGeometryTest {
    private val size = Size(400f, 600f)

    @Test
    fun `无有效卷曲时返回四顶点平页`() {
        for (touch in listOf(Offset(400f, 300f), Offset(420f, 300f))) {
            val geometry = geometry(touch = touch)
            assertTrue(!geometry.active)
            assertEquals(4, geometry.vertices.size)
            assertEquals(2, geometry.triangles.size)
            assertEquals(listOf(0, 1, 2, 1, 3, 2), geometry.indices)
            geometry.vertices.forEach { vertex ->
                assertEquals(vertex.sourcePosition, vertex.projectedPosition)
                assertEquals(vertex.sourcePosition, vertex.textureSourcePosition)
                assertEquals(vertex.projectedPosition, vertex.position)
                assertEquals(vertex.sourcePosition, vertex.texture)
                assertEquals(0f, vertex.height)
                assertEquals(1f, vertex.normalZ)
            }
        }
    }

    @Test
    fun `中央起卷半径固定为页面宽度六分之一`() {
        for (x in listOf(380f, 280f, 160f)) {
            val geometry = geometry(touch = Offset(x, 300f))
            assertTrue(geometry.active)
            assertEquals(size.width / 6f, geometry.radius, 0.0001f)
            assertEquals(-1f, geometry.curlDirection.x, 0.0001f)
            assertEquals(0f, geometry.curlDirection.y, 0.0001f)
        }
    }

    @Test
    fun `头部角起卷保留纹理端点并投影页角`() {
        val geometry = geometry(
            grab = Offset(400f, 0f),
            touch = Offset(300f, 120f),
        )
        val upperRight = geometry.vertices[40]
        val lowerRight = geometry.vertices.last()

        assertEquals(Offset(400f, 0f), upperRight.sourcePosition)
        assertOffset(Offset(301.9397f, 117.6724f), upperRight.projectedPosition, 0.01f)
        assertEquals(Offset(400f, 600f), lowerRight.sourcePosition)
        assertEquals(Offset(400f, 600f), lowerRight.textureSourcePosition)
        assertTrue(geometry.vertices.take(41).all { it.sourcePosition.y == 0f })
        assertTrue(geometry.vertices.takeLast(41).all { it.sourcePosition.y == 600f })
        assertTrue(upperRight.height > 0f)
        assertTrue(geometry.vertices.first().sourcePosition == Offset.Zero)
        assertTrue(geometry.vertices[40].face != PageTurnCurl3dFace.FRONT)
    }

    @Test
    fun `固定采样网格投影连续且保留单位法线与正反纹理`() {
        val geometry = geometry(touch = Offset(160f, 300f))
        assertTrue(geometry.vertices.size > 40 * 20)
        assertEquals(40 * 60 * 2, geometry.triangles.size)
        assertEquals(geometry.triangles.size * 3, geometry.indices.size)
        assertTrue(geometry.vertices.any { it.height > 0f })
        assertTrue(geometry.vertices.any { it.projectedPosition != it.sourcePosition })
        assertTrue(geometry.vertices.any { it.isBackFace })
        assertEquals(geometry.vertices.size, geometry(touch = Offset(380f, 300f)).vertices.size)

        for (vertex in geometry.vertices) {
            assertTrue(vertex.projectedPosition.x.isFinite() && vertex.projectedPosition.y.isFinite())
            assertTrue(vertex.height.isFinite())
            assertTrue(vertex.normalXY.x.isFinite() && vertex.normalXY.y.isFinite() && vertex.normalZ.isFinite())
            val normalLength = vertex.normalXY.x * vertex.normalXY.x +
                vertex.normalXY.y * vertex.normalXY.y + vertex.normalZ * vertex.normalZ
            assertEquals(1f, normalLength, 0.0001f)
            if (vertex.face == PageTurnCurl3dFace.BACK) {
                assertEquals(size.width - vertex.sourcePosition.x, vertex.textureSourcePosition.x, 0.001f)
                assertEquals(vertex.sourcePosition.y, vertex.textureSourcePosition.y)
            } else {
                assertEquals(vertex.sourcePosition, vertex.textureSourcePosition)
            }
        }

        val firstRow = geometry.vertices.take(41)
        firstRow.zipWithNext().forEach { (left, right) ->
            val dx = right.projectedPosition.x - left.projectedPosition.x
            val dy = right.projectedPosition.y - left.projectedPosition.y
            assertTrue(kotlin.math.sqrt(dx * dx + dy * dy) < 11f, "网格投影出现不连续跳变")
        }
        geometry.triangles.forEach { triangle ->
            assertTrue(triangle.a in geometry.vertices.indices)
            assertTrue(triangle.b in geometry.vertices.indices)
            assertTrue(triangle.c in geometry.vertices.indices)
            val a = geometry.vertices[triangle.a].sourcePosition
            val b = geometry.vertices[triangle.b].sourcePosition
            val c = geometry.vertices[triangle.c].sourcePosition
            val winding = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)
            assertTrue(winding > 0f, "源网格三角形绕序必须一致")
        }
    }

    @Test
    fun `超出页边的角部拖动约束卷曲方向`() {
        val upper = geometry(
            grab = Offset(400f, 0f),
            touch = Offset(380f, -40f),
        )
        assertOffset(Offset(356.71854f, -86.56293f), upper.creaseCenter, 0.01f)
        assertOffset(Offset(-0.88737f, -0.46105f), upper.curlDirection, 0.0001f)

        val lower = geometry(
            grab = Offset(400f, 600f),
            touch = Offset(380f, 640f),
        )
        assertOffset(Offset(-0.88737f, 0.46105f), lower.curlDirection, 0.0001f)
    }

    @Test
    fun `虚拟左抓点投影到可见右页缘`() {
        val geometry = geometry(
            grab = Offset(-400f, 300f),
            touch = Offset(40f, 360f),
        )
        assertOffset(Offset(116.24051f, 370.39642f), geometry.creaseCenter, 0.01f)
        assertOffset(Offset(-0.99083f, -0.13511f), geometry.curlDirection, 0.0001f)
    }

    @Test
    fun `坏尺寸和非有限输入被拒绝`() {
        assertNull(PageTurnCurl3dGeometry.resolve(Size.Zero, Offset.Zero, Offset.Zero))
        assertNull(PageTurnCurl3dGeometry.resolve(Size(400f, Float.NaN), Offset(400f, 0f), Offset.Zero))
        assertNull(PageTurnCurl3dGeometry.resolve(Size(Float.POSITIVE_INFINITY, 600f), Offset(400f, 0f), Offset.Zero))
        assertNull(PageTurnCurl3dGeometry.resolve(size, Offset(399f, 300f), Offset.Zero))
        assertNull(PageTurnCurl3dGeometry.resolve(size, Offset(400f, 0f), Offset(Float.NaN, 0f)))

    }

    private fun geometry(
        grab: Offset = Offset(400f, 300f),
        touch: Offset = Offset(280f, 300f),
    ) = requireNotNull(PageTurnCurl3dGeometry.resolve(size, grab, touch))

    private fun assertOffset(expected: Offset, actual: Offset, tolerance: Float) {
        assertTrue(abs(expected.x - actual.x) <= tolerance, "预期 $expected，实际 $actual")
        assertTrue(abs(expected.y - actual.y) <= tolerance, "预期 $expected，实际 $actual")
    }
}
