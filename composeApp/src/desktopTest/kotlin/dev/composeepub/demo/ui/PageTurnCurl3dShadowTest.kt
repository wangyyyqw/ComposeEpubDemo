package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PageTurnCurl3dShadowTest {
    @Test
    fun `平页和零半径卷页返回空阴影`() {
        val flat = geometry(Size(400f, 600f), Offset(400f, 300f), Offset(400f, 300f))
        assertEmpty(PageTurnCurl3dShadowGeometry.resolve(flat))

        val zeroRadius = geometry(Size(400f, 600f), Offset(-500f, 300f), Offset(400f, 300f))
        assertTrue(zeroRadius.active)
        assertEquals(0f, zeroRadius.radius)
        assertEmpty(PageTurnCurl3dShadowGeometry.resolve(zeroRadius))
    }

    @Test
    fun `中央与角部起卷产生有限且有效的阴影网格`() {
        val cases = listOf(
            geometry(Size(400f, 600f), Offset(280f, 300f), Offset(400f, 300f)),
            geometry(Size(400f, 600f), Offset(300f, 120f), Offset(400f, 0f)),
            geometry(Size(400f, 600f), Offset(380f, -40f), Offset(400f, 0f)),
        )
        for (page in cases) {
            assertTrue(page.active)
            val shadows = PageTurnCurl3dShadowGeometry.resolve(page)
            assertTrue(shadows.dropShadow.indices.isNotEmpty() || shadows.selfShadow.indices.isNotEmpty())
            assertValidMesh(shadows.dropShadow)
            assertValidMesh(shadows.selfShadow)
        }
    }

    @Test
    fun `透明度有上限且两类阴影沿卷曲方向反向偏移`() {
        val page = geometry(Size(400f, 600f), Offset(280f, 300f), Offset(400f, 300f))
        val shadows = PageTurnCurl3dShadowGeometry.resolve(page)
        assertOffsetDirection(shadows.dropShadow, page.curlDirection, expectedSign = -1f)
        assertOffsetDirection(shadows.selfShadow, page.curlDirection, expectedSign = 1f)
        val alphas = (shadows.dropShadow.colors + shadows.selfShadow.colors).map { it.alpha }
        assertTrue(alphas.all { it <= 0.5f }, "最大透明度=${alphas.maxOrNull()}")
    }

    @Test
    fun `阴影偏移和投影范围随卷曲半径受控`() {
        val small = geometry(Size(400f, 600f), Offset(280f, 300f), Offset(400f, 300f))
        val large = geometry(Size(800f, 1200f), Offset(560f, 600f), Offset(800f, 600f))
        val smallShadows = PageTurnCurl3dShadowGeometry.resolve(small)
        val largeShadows = PageTurnCurl3dShadowGeometry.resolve(large)

        for ((smallMesh, largeMesh, limit) in listOf(
            Triple(smallShadows.dropShadow, largeShadows.dropShadow, 0.8f),
            Triple(smallShadows.selfShadow, largeShadows.selfShadow, 0.4f),
        )) {
            val smallMaximum = maxOffset(smallMesh)
            val largeMaximum = maxOffset(largeMesh)
            assertTrue(smallMaximum > 0f)
            assertTrue(smallMaximum <= small.radius * limit + 0.001f)
            assertTrue(largeMaximum <= large.radius * limit + 0.001f)
            assertEquals(smallMaximum * 2f, largeMaximum, 0.01f)
            assertInsideProjectedBounds(smallMesh, small, limit)
        }
    }

    private fun geometry(size: Size, touch: Offset, grab: Offset) =
        requireNotNull(PageTurnCurl3dGeometry.resolve(size, grab, touch))

    private fun assertEmpty(shadows: PageTurnCurl3dShadowGeometry) {
        for (mesh in listOf(shadows.dropShadow, shadows.selfShadow)) {
            assertTrue(mesh.positions.isEmpty())
            assertTrue(mesh.colors.isEmpty())
            assertTrue(mesh.indices.isEmpty())
        }
    }

    private fun assertValidMesh(mesh: PageTurnCurl3dShadowMesh) {
        if (mesh.indices.isEmpty()) {
            assertTrue(mesh.positions.isEmpty() && mesh.colors.isEmpty())
            return
        }
        assertEquals(mesh.positions.size, mesh.colors.size)
        assertEquals(0, mesh.positions.size % 4)
        assertEquals(mesh.positions.size / 4 * 6, mesh.indices.size)
        assertTrue(mesh.positions.size <= 40 * 120 * 2 * 5 * 4)
        assertTrue(mesh.positions.all { it.x.isFinite() && it.y.isFinite() })
        assertTrue(
            mesh.colors.all { it.alpha.isFinite() && it.alpha in 0f..0.5f },
            "颜色 alpha 范围=${mesh.colors.minOf { it.alpha }}..${mesh.colors.maxOf { it.alpha }}",
        )
        assertTrue(mesh.indices.all { it in mesh.positions.indices })
        for (triangle in mesh.indices.chunked(3)) {
            val a = mesh.positions[triangle[0]]
            val b = mesh.positions[triangle[1]]
            val c = mesh.positions[triangle[2]]
            val area = abs(
                (b.x - a.x).toDouble() * (c.y - a.y) -
                    (b.y - a.y).toDouble() * (c.x - a.x),
            )
            assertTrue(area > 0.0, "阴影网格包含退化三角形")
        }
    }

    private fun assertOffsetDirection(mesh: PageTurnCurl3dShadowMesh, direction: Offset, expectedSign: Float) {
        assertTrue(mesh.indices.isNotEmpty())
        for (base in mesh.positions.indices step 4) {
            val first = mesh.positions[base + 2] - mesh.positions[base]
            val second = mesh.positions[base + 3] - mesh.positions[base + 1]
            assertTrue(first.x * direction.x + first.y * direction.y > 0f == (expectedSign > 0f))
            assertTrue(second.x * direction.x + second.y * direction.y > 0f == (expectedSign > 0f))
        }
    }

    private fun maxOffset(mesh: PageTurnCurl3dShadowMesh): Float =
        mesh.positions.indices.filter { it % 4 < 2 }.maxOfOrNull { index ->
            val shifted = mesh.positions[index + 2]
            val base = mesh.positions[index]
            val x = shifted.x - base.x
            val y = shifted.y - base.y
            sqrt(x * x + y * y)
        } ?: 0f

    private fun assertInsideProjectedBounds(mesh: PageTurnCurl3dShadowMesh, page: PageTurnCurl3dGeometry, limit: Float) {
        val margin = page.radius * limit + 0.001f
        val left = page.vertices.minOf { it.projectedPosition.x } - margin
        val right = page.vertices.maxOf { it.projectedPosition.x } + margin
        val top = page.vertices.minOf { it.projectedPosition.y } - margin
        val bottom = page.vertices.maxOf { it.projectedPosition.y } + margin
        assertTrue(mesh.positions.all { it.x in left..right && it.y in top..bottom })
    }
}
