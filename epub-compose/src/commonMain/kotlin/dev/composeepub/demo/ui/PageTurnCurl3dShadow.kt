package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** 可直接传给 Canvas.drawVertices 的独立三角形阴影网格。最多 192000 个位置；每四点为一条阴影带。 */
internal data class PageTurnCurl3dShadowMesh(
    val positions: List<Offset>,
    val colors: List<Color>,
    val indices: List<Int>,
) {
    companion object {
        val Empty = PageTurnCurl3dShadowMesh(emptyList(), emptyList(), emptyList())
    }
}

/** 两类投影阴影；不修改或重排卷页几何本身的 row-major 网格。 */
internal data class PageTurnCurl3dShadowGeometry(
    val dropShadow: PageTurnCurl3dShadowMesh,
    val selfShadow: PageTurnCurl3dShadowMesh,
) {
    companion object {
        private const val MAX_GRID_TRIANGLES = 40 * 120 * 2

        fun resolve(geometry: PageTurnCurl3dGeometry): PageTurnCurl3dShadowGeometry {
            if (!geometry.active || !geometry.size.width.isFinite() ||
                !geometry.size.height.isFinite() || geometry.size.width <= 0f ||
                geometry.size.height <= 0f || !geometry.radius.isFinite() || geometry.radius <= 0f ||
                !geometry.curlDirection.x.isFinite() || !geometry.curlDirection.y.isFinite() ||
                geometry.curlDirection == Offset.Zero || geometry.vertices.isEmpty() ||
                geometry.triangles.isEmpty() || geometry.triangles.size > MAX_GRID_TRIANGLES
            ) return empty()

            val maximumHeight = geometry.radius.toDouble() * 2.0
            if (geometry.vertices.any { vertex ->
                    !vertex.height.isFinite() || vertex.height < 0f ||
                        vertex.height.toDouble() > maximumHeight + max(1e-5, maximumHeight * 1e-5) ||
                        !vertex.projectedPosition.x.isFinite() || !vertex.projectedPosition.y.isFinite()
                }
            ) return empty()

            return PageTurnCurl3dShadowGeometry(
                dropShadow = buildShadow(geometry, self = false),
                selfShadow = buildShadow(geometry, self = true),
            )
        }

        private fun empty() = PageTurnCurl3dShadowGeometry(
            PageTurnCurl3dShadowMesh.Empty,
            PageTurnCurl3dShadowMesh.Empty,
        )

        private fun buildShadow(
            geometry: PageTurnCurl3dGeometry,
            self: Boolean,
        ): PageTurnCurl3dShadowMesh {
            val radius = geometry.radius.toDouble()
            val low = if (self) radius else 0.0
            val high = if (self) radius * 2.0 else radius
            val edgeMap = LinkedHashMap<ShadowEdgeKey, ShadowSegment>()

            for (triangle in geometry.triangles) {
                val polygon = listOf(triangle.a, triangle.b, triangle.c)
                    .map { index -> geometry.vertices.getOrNull(index) ?: return PageTurnCurl3dShadowMesh.Empty }
                    .map { vertex ->
                        ShadowPoint(vertex.sourcePosition, vertex.projectedPosition, vertex.height.toDouble())
                    }
                    .let { clip(it, low, keepAbove = true) }
                    .let { clip(it, high, keepAbove = false) }
                if (polygon.size < 3 || polygonArea(polygon) == 0.0) continue

                for (index in polygon.indices) {
                    val start = polygon[index]
                    val end = polygon[(index + 1) % polygon.size]
                    if (start.source == end.source) continue
                    val key = edgeKey(start.source, end.source, geometry.size.width, geometry.size.height)
                    if (edgeMap.remove(key) == null) edgeMap[key] = ShadowSegment(start, end)
                }
            }

            val positions = ArrayList<Offset>(edgeMap.size * 4)
            val colors = ArrayList<Color>(edgeMap.size * 4)
            val indices = ArrayList<Int>(edgeMap.size * 6)
            for ((start, end) in edgeMap.values) {
                val startOffset = shadowOffset(start.height, radius, self, geometry.curlDirection)
                val endOffset = shadowOffset(end.height, radius, self, geometry.curlDirection)
                val quad = listOf(
                    start.projected,
                    end.projected,
                    start.projected + startOffset,
                    end.projected + endOffset,
                )
                if (quad.any { !it.x.isFinite() || !it.y.isFinite() }) continue
                if (triangleArea(quad[0], quad[1], quad[2]) == 0.0 ||
                    triangleArea(quad[1], quad[3], quad[2]) == 0.0
                ) continue

                val base = positions.size
                positions.addAll(quad)
                colors += Color.Black.copy(alpha = alpha(start.height, radius, self))
                colors += Color.Black.copy(alpha = alpha(end.height, radius, self))
                colors += Color.Transparent
                colors += Color.Transparent
                indices += listOf(base, base + 1, base + 2, base + 1, base + 3, base + 2)
            }
            return if (indices.isEmpty()) PageTurnCurl3dShadowMesh.Empty else {
                PageTurnCurl3dShadowMesh(positions.toList(), colors.toList(), indices.toList())
            }
        }

        private fun clip(polygon: List<ShadowPoint>, boundary: Double, keepAbove: Boolean): List<ShadowPoint> {
            if (polygon.isEmpty()) return emptyList()
            val result = ArrayList<ShadowPoint>(polygon.size + 1)
            var previous = polygon.last()
            var previousInside = if (keepAbove) previous.height >= boundary else previous.height <= boundary
            for (current in polygon) {
                val currentInside = if (keepAbove) current.height >= boundary else current.height <= boundary
                if (currentInside != previousInside) {
                    val ratio = (boundary - previous.height) / (current.height - previous.height)
                    result += previous.interpolate(current, ratio)
                }
                if (currentInside) result += current
                previous = current
                previousInside = currentInside
            }
            return result
        }

        private fun ShadowPoint.interpolate(other: ShadowPoint, ratio: Double): ShadowPoint {
            fun mix(first: Float, second: Float) = (first + (second - first) * ratio).toFloat()
            return ShadowPoint(
                source = Offset(mix(source.x, other.source.x), mix(source.y, other.source.y)),
                projected = Offset(mix(projected.x, other.projected.x), mix(projected.y, other.projected.y)),
                height = height + (other.height - height) * ratio,
            )
        }

        private fun polygonArea(polygon: List<ShadowPoint>): Double {
            var area = 0.0
            for (index in polygon.indices) {
                val a = polygon[index].source
                val b = polygon[(index + 1) % polygon.size].source
                area += a.x.toDouble() * b.y - a.y.toDouble() * b.x
            }
            return area
        }

        private fun edgeKey(a: Offset, b: Offset, width: Float, height: Float): ShadowEdgeKey {
            fun pointKey(point: Offset) = ShadowPointKey(
                (point.x.toDouble() / width * 1_000_000.0).roundToLong(),
                (point.y.toDouble() / height * 1_000_000.0).roundToLong(),
            )
            val first = pointKey(a)
            val second = pointKey(b)
            return if (first <= second) ShadowEdgeKey(first, second) else ShadowEdgeKey(second, first)
        }

        private fun shadowOffset(height: Double, radius: Double, self: Boolean, direction: Offset): Offset {
            val t = ((height - if (self) radius else 0.0) / radius).coerceIn(0.0, 1.0)
            val smooth = t * t * (3.0 - 2.0 * t)
            val distance = if (self) smooth * radius * 0.4 else -sqrt(smooth) * radius * 0.8
            return Offset((direction.x * distance).toFloat(), (direction.y * distance).toFloat())
        }

        private fun alpha(height: Double, radius: Double, self: Boolean): Float {
            val t = ((height - if (self) radius else 0.0) / radius).coerceIn(0.0, 1.0)
            val smooth = t * t * (3.0 - 2.0 * t)
            // 避免 8 位 alpha 后端把 0.5 四舍五入成 128/255，超过上限。
            return (if (self) (0.3 + smooth * 0.3) * 0.5 else (0.5 + smooth * 0.5) * 0.5)
                .coerceIn(0.0, 127.0 / 255.0).toFloat()
        }

        private fun triangleArea(a: Offset, b: Offset, c: Offset): Double = abs(
            (b.x - a.x).toDouble() * (c.y - a.y) - (b.y - a.y).toDouble() * (c.x - a.x),
        )
    }
}

private data class ShadowPointKey(val x: Long, val y: Long) : Comparable<ShadowPointKey> {
    override fun compareTo(other: ShadowPointKey): Int =
        if (x != other.x) x.compareTo(other.x) else y.compareTo(other.y)
}

private data class ShadowEdgeKey(val first: ShadowPointKey, val second: ShadowPointKey)
private data class ShadowSegment(val start: ShadowPoint, val end: ShadowPoint)
private data class ShadowPoint(val source: Offset, val projected: Offset, val height: Double)
