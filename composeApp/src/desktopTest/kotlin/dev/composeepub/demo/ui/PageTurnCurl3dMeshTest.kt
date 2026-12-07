package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PageTurnCurl3dMeshTest {
    private val size = Size(400f, 600f)

    @Test
    fun `平页保留完整四角和两个三角形`() {
        val geometry = geometry(Offset(420f, 300f))
        val batches = PageTurnCurl3dMesh.resolve(geometry)

        assertEquals(1, batches.size)
        val batch = batches.single()
        assertEquals(4, batch.vertices.size)
        assertEquals(listOf(0, 1, 2, 1, 3, 2), batch.indices)
        assertTrue(!batch.isBackMaterial)
        assertEquals(size.width.toDouble() * size.height, sourceArea(batch), 0.01)
        batch.vertices.forEach { assertEquals(it.sourcePosition, it.textureSourcePosition) }
    }

    @Test
    fun `角部中心越界和零半径网格均有限且按局部边界裁切`() {
        val inputs = listOf(
            geometry(Offset(300f, 120f), Offset(400f, 0f)),
            geometry(Offset(200f, 300f)),
            geometry(Offset(380f, -40f), Offset(400f, 0f)),
            geometry(Offset(-1000f, 300f)),
        )
        assertEquals(0f, inputs.last().radius)

        for (geometry in inputs) {
            val batches = PageTurnCurl3dMesh.resolve(geometry)
            assertTrue(batches.isNotEmpty())
            assertEquals(size.width.toDouble() * size.height, batches.sumOf(::sourceArea), 1.0)

            val materialBoundary = -acos(0.1) * geometry.radius
            val boundaries = listOf(
                0.0,
                materialBoundary.toDouble(),
                -PI * geometry.radius / 2.0,
                -PI * geometry.radius,
            )
            for (batch in batches) {
                assertTrue(batch.vertices.size < 65_536)
                assertTrue(batch.indices.size % 3 == 0)
                assertTrue(batch.indices.all { it in batch.vertices.indices })
                for (vertex in batch.vertices) {
                    assertFinite(vertex)
                    assertEquals(vertex.sourcePosition, vertex.textureSourcePosition)
                }
                for (offset in batch.indices.indices step 3) {
                    val triangle = listOf(
                        batch.vertices[batch.indices[offset]].sourcePosition,
                        batch.vertices[batch.indices[offset + 1]].sourcePosition,
                        batch.vertices[batch.indices[offset + 2]].sourcePosition,
                    )
                    val localX = triangle.map { localX(it, geometry) }
                    assertTrue(abs(sourceTriangleArea(triangle)) > 0.0, "输出三角形不能退化")
                    for (boundary in boundaries) {
                        assertTrue(
                            !(localX.minOrNull()!! < boundary - 0.02 &&
                                localX.maxOrNull()!! > boundary + 0.02),
                            "三角形跨越局部 X=$boundary: $localX",
                        )
                    }
                    if (batch.isBackMaterial) {
                        assertTrue(localX.maxOrNull()!! <= materialBoundary + 0.02)
                    } else {
                        assertTrue(localX.minOrNull()!! >= materialBoundary - 0.02)
                    }
                }
            }
            assertTrue(batches.sumOf { it.vertices.size } <= geometry.triangles.size * 18)
        }
    }

    private fun geometry(
        touch: Offset,
        grab: Offset = Offset(400f, 300f),
    ) = requireNotNull(PageTurnCurl3dGeometry.resolve(size, grab, touch))

    private fun localX(point: Offset, geometry: PageTurnCurl3dGeometry): Double =
        ((point.x - geometry.creaseCenter.x) * geometry.curlDirection.x +
            (point.y - geometry.creaseCenter.y) * geometry.curlDirection.y).toDouble()

    private fun sourceArea(batch: PageTurnCurl3dMeshBatch): Double =
        batch.indices.indices.step(3).sumOf { offset ->
            abs(
                sourceTriangleArea(
                    listOf(
                        batch.vertices[batch.indices[offset]].sourcePosition,
                        batch.vertices[batch.indices[offset + 1]].sourcePosition,
                        batch.vertices[batch.indices[offset + 2]].sourcePosition,
                    ),
                ),
            )
        }

    private fun sourceTriangleArea(points: List<Offset>): Double =
        ((points[1].x - points[0].x).toDouble() * (points[2].y - points[0].y) -
            (points[1].y - points[0].y).toDouble() * (points[2].x - points[0].x)) / 2.0

    private fun assertFinite(vertex: PageTurnCurl3dVertex) {
        assertTrue(vertex.sourcePosition.x.isFinite() && vertex.sourcePosition.y.isFinite())
        assertTrue(vertex.projectedPosition.x.isFinite() && vertex.projectedPosition.y.isFinite())
        assertTrue(vertex.height.isFinite())
        assertTrue(vertex.normalXY.x.isFinite() && vertex.normalXY.y.isFinite() && vertex.normalZ.isFinite())
    }
}
