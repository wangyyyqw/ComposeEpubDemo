package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos

/** 已按纸面材质边界和投影深度分支裁切的可绘制网格批次。 */
internal data class PageTurnCurl3dMeshBatch(
    val vertices: List<PageTurnCurl3dVertex>,
    val indices: List<Int>,
    val isBackMaterial: Boolean,
)

/** 将 solver 的三角形沿局部卷曲 X 边界裁切，避免单个三角形跨材质或投影分支。 */
internal object PageTurnCurl3dMesh {
    private const val MAX_BATCH_VERTICES = 65_535
    private const val MIN_POLYGON_AREA = 1e-10

    /**
     * 批次绘制顺序为平面正面、正法线圆柱、背法线圆柱的未折返段、折返段、完整纸背。
     * 纸背 UV 一律保留原始 sourcePosition；翻页方向镜像由调用侧统一处理。
     */
    fun resolve(geometry: PageTurnCurl3dGeometry): List<PageTurnCurl3dMeshBatch> {
        if (!geometry.active) {
            return listOf(
                PageTurnCurl3dMeshBatch(geometry.vertices, geometry.indices, isBackMaterial = false),
            )
        }

        val direction = geometry.curlDirection
        val center = geometry.creaseCenter
        fun localX(point: SourcePoint): Double =
            (point.x - center.x) * direction.x + (point.y - center.y) * direction.y

        val radius = geometry.radius.toDouble()
        val materialBoundary = -acos(0.1) * radius
        val foldBoundary = -PI * radius / 2.0
        val backBoundary = -PI * radius
        val bands = if (radius == 0.0) {
            // 零半径时投影直接从正面跳到背面，仍在 X=0 处分开。
            listOf(
                Band(0.0, Double.POSITIVE_INFINITY, isBackMaterial = false),
                Band(Double.NEGATIVE_INFINITY, 0.0, isBackMaterial = true),
            )
        } else {
            listOf(
                Band(0.0, Double.POSITIVE_INFINITY, isBackMaterial = false),
                Band(materialBoundary, 0.0, isBackMaterial = false),
                Band(foldBoundary, materialBoundary, isBackMaterial = true),
                Band(backBoundary, foldBoundary, isBackMaterial = true),
                Band(Double.NEGATIVE_INFINITY, backBoundary, isBackMaterial = true),
            )
        }

        val result = mutableListOf<PageTurnCurl3dMeshBatch>()
        for (band in bands) {
            var builder = BatchBuilder(band.isBackMaterial)
            for (triangle in geometry.triangles) {
                val sourceTriangle = listOf(
                    geometry.vertices[triangle.a].sourcePosition.toSourcePoint(),
                    geometry.vertices[triangle.b].sourcePosition.toSourcePoint(),
                    geometry.vertices[triangle.c].sourcePosition.toSourcePoint(),
                )
                val clipped = clip(sourceTriangle, band.minimum, keepGreater = true, ::localX)
                    .let { clip(it, band.maximum, keepGreater = false, ::localX) }
                    .withoutRepeatedPoints()
                if (clipped.size < 3 || abs(signedArea(clipped)) <= MIN_POLYGON_AREA) continue

                val projected = clipped.map { point ->
                    val source = point.toOffset()
                    require(source.x.isFinite() && source.y.isFinite())
                    requireNotNull(geometry.project(source)) { "有限源坐标必须可投影" }
                        .copy(textureSourcePosition = source)
                }
                if (builder.vertexCount + projected.size > MAX_BATCH_VERTICES) {
                    builder.build()?.let(result::add)
                    builder = BatchBuilder(band.isBackMaterial)
                }
                builder.addPolygon(projected)
            }
            builder.build()?.let(result::add)
        }
        return result
    }

    private fun clip(
        polygon: List<SourcePoint>,
        boundary: Double,
        keepGreater: Boolean,
        localX: (SourcePoint) -> Double,
    ): List<SourcePoint> {
        if (polygon.isEmpty() || boundary.isInfinite()) return polygon
        val result = mutableListOf<SourcePoint>()
        var previous = polygon.last()
        var previousX = localX(previous)
        var previousInside = if (keepGreater) previousX >= boundary else previousX <= boundary
        for (current in polygon) {
            val currentX = localX(current)
            val currentInside = if (keepGreater) currentX >= boundary else currentX <= boundary
            if (currentInside != previousInside) {
                val fraction = (boundary - previousX) / (currentX - previousX)
                result += SourcePoint(
                    previous.x + (current.x - previous.x) * fraction,
                    previous.y + (current.y - previous.y) * fraction,
                )
            }
            if (currentInside) result += current
            previous = current
            previousX = currentX
            previousInside = currentInside
        }
        return result.withoutRepeatedPoints()
    }

    private fun List<SourcePoint>.withoutRepeatedPoints(): List<SourcePoint> {
        if (size < 2) return this
        val result = mutableListOf<SourcePoint>()
        for (point in this) {
            if (result.lastOrNull() != point) result += point
        }
        if (result.size > 1 && result.first() == result.last()) result.removeAt(result.lastIndex)
        return result
    }

    private fun signedArea(polygon: List<SourcePoint>): Double {
        var twiceArea = 0.0
        for (index in polygon.indices) {
            val current = polygon[index]
            val next = polygon[(index + 1) % polygon.size]
            twiceArea += current.x * next.y - next.x * current.y
        }
        return twiceArea / 2.0
    }

    private fun Offset.toSourcePoint() = SourcePoint(x.toDouble(), y.toDouble())

    private data class SourcePoint(val x: Double, val y: Double) {
        fun toOffset() = Offset(x.toFloat(), y.toFloat())
    }

    private data class Band(
        val minimum: Double,
        val maximum: Double,
        val isBackMaterial: Boolean,
    )

    private class BatchBuilder(private val isBackMaterial: Boolean) {
        private val vertices = mutableListOf<PageTurnCurl3dVertex>()
        private val indices = mutableListOf<Int>()
        val vertexCount get() = vertices.size

        fun addPolygon(polygon: List<PageTurnCurl3dVertex>) {
            if (polygon.size < 3) return
            val firstIndex = vertices.size
            vertices += polygon
            for (index in 1 until polygon.lastIndex) {
                val a = polygon[0].sourcePosition
                val b = polygon[index].sourcePosition
                val c = polygon[index + 1].sourcePosition
                val area = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)
                if (area == 0f || !area.isFinite()) continue
                indices += firstIndex
                indices += firstIndex + index
                indices += firstIndex + index + 1
            }
            if (indices.isEmpty()) vertices.clear()
        }

        fun build(): PageTurnCurl3dMeshBatch? = if (indices.isEmpty()) null else {
            PageTurnCurl3dMeshBatch(vertices.toList(), indices.toList(), isBackMaterial)
        }
    }
}
