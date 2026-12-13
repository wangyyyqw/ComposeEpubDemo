package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 以页面像素为输入的圆柱卷页几何；翻页方向镜像由调用方处理。
 * 通过 [resolve] 构造；无有效卷曲时返回完整平面四顶点，索引为 0,1,2 与 1,3,2。
 */
internal class PageTurnCurl3dGeometry private constructor(
    val size: Size,
    val grab: Offset,
    val touch: Offset,
    val creaseCenter: Offset,
    val radius: Float,
    val curlDirection: Offset,
    val active: Boolean,
    /**
     * 行优先采样网格：每行从 sourceX=0 覆盖到 width，首末行 sourceY 为 0/height。
     * 静态平页使用 TL、TR、BL、BR 四顶点。
     */
    val vertices: List<PageTurnCurl3dVertex>,
    /** 每项标记三角形面的类型；顶点索引可通过 [indices] 直接用于 Canvas 顶点绘制。 */
    val triangles: List<PageTurnCurl3dTriangle>,
    private val state: CurlState,
) {
    /** 按三角形顺序展开的索引，可直接映射到 `Canvas.drawVertices`。 */
    val indices: List<Int> = triangles.flatMap { listOf(it.a, it.b, it.c) }

    /** 任意页面像素的正交投影。纸背纹理坐标在返回顶点中水平镜像。 */
    fun project(source: Offset): PageTurnCurl3dVertex? {
        if (!source.x.isFinite() || !source.y.isFinite()) return null
        return projectPoint(source.x.toDouble(), source.y.toDouble(), state)
    }

    companion object {
        private const val X_SEGMENTS = 40
        private const val MIN_Y_SEGMENTS = 20
        private const val MAX_Y_SEGMENTS = 120

        /** 无效尺寸、抓点或无法表示的投影返回 null。 */
        fun resolve(size: Size, grab: Offset, touch: Offset): PageTurnCurl3dGeometry? {
            if (!size.width.isFinite() || !size.height.isFinite() ||
                size.width <= 0f || size.height <= 0f ||
                !grab.x.isFinite() || !grab.y.isFinite() ||
                !touch.x.isFinite() || !touch.y.isFinite() ||
                (grab.x != size.width && grab.x != -size.width)
            ) return null

            val width = size.width.toDouble()
            val height = size.height.toDouble()
            val state = solve(width, height, grab, touch)
            if (!state.center.isRepresentable() || !state.radius.isRepresentable()) return null
            val center = state.center.toOffset() ?: return null
            val direction = state.direction.toOffset() ?: return null
            val xSegments = if (state.active) X_SEGMENTS else 1
            val ySegments = if (!state.active) 1 else ceil(
                X_SEGMENTS.toDouble() * height / width,
            ).coerceIn(MIN_Y_SEGMENTS.toDouble(), MAX_Y_SEGMENTS.toDouble()).toInt()
            val meshState = state.copy(pageWidth = width, pageHeight = height, ySegments = ySegments)

            val vertices = buildVertices(width, height, xSegments, ySegments, meshState) ?: return null
            val triangles = buildTriangles(xSegments, ySegments, meshState)
            return PageTurnCurl3dGeometry(
                size = size,
                grab = grab,
                touch = touch,
                creaseCenter = center,
                radius = state.radius.toFloat(),
                curlDirection = direction,
                active = state.active,
                vertices = vertices,
                triangles = triangles,
                state = meshState,
            )
        }

        private fun solve(width: Double, height: Double, grab: Offset, touch: Offset): CurlState {
            val maximumRadius = width / 6.0
            val touchPoint = DPoint(touch.x.toDouble(), touch.y.toDouble())
            val anchor = if (grab.x >= 0f) {
                DPoint(grab.x.toDouble(), grab.y.toDouble())
            } else {
                val span = touch.x.toDouble() - grab.x.toDouble()
                val anchorY = if (span == 0.0) grab.y.toDouble() else {
                    touch.y.toDouble() + (width - touch.x.toDouble()) *
                        (touch.y.toDouble() - grab.y.toDouble()) / span
                }
                DPoint(width, anchorY)
            }
            val direction = touchPoint - anchor
            val distance = direction.length()
            val arcLength = PI * maximumRadius
            val shift = if (distance >= arcLength) {
                -(distance - arcLength) / 2.0
            } else {
                sqrt(arcLength * distance) - distance
            }
            var center = touchPoint + if (distance == 0.0) DPoint.ZERO else direction * (shift / distance)
            var radius = maximumRadius
            if (center.x >= width || distance == 0.0) {
                return CurlState(center, radius, DPoint.ZERO, false)
            }
            if (center.x < 0.0) {
                radius = max(maximumRadius + center.x * 1.05 * 2.0 / PI, 0.0)
                center = DPoint(0.0, center.y)
            }

            val constrained = constrainDirection(center, direction, height)
            val length = constrained.length()
            return CurlState(
                center,
                radius,
                if (length == 0.0) DPoint.ZERO else constrained * (1.0 / length),
                length != 0.0,
            )
        }

        private fun constrainDirection(center: DPoint, direction: DPoint, height: Double): DPoint {
            if (direction.y == 0.0) return direction
            val hitY = center.y + center.x * direction.x / direction.y
            return when {
                direction.y > 0.0 && hitY > 0.0 -> DPoint(-center.y, center.x)
                direction.y < 0.0 && hitY < height -> DPoint(center.y - height, -center.x)
                else -> direction
            }
        }

        private fun buildVertices(
            width: Double,
            height: Double,
            xSegments: Int,
            ySegments: Int,
            state: CurlState,
        ): List<PageTurnCurl3dVertex>? {
            val vertices = mutableListOf<PageTurnCurl3dVertex>()
            for (row in 0..ySegments) {
                val sourceY = if (row == ySegments) height else height * row / ySegments
                for (column in 0..xSegments) {
                    val sourceX = if (column == xSegments) width else width * column / xSegments
                    val vertex = projectPoint(sourceX, sourceY, state) ?: return null
                    vertices += vertex
                }
            }
            return vertices
        }

        private fun buildTriangles(
            xSegments: Int,
            ySegments: Int,
            state: CurlState,
        ): List<PageTurnCurl3dTriangle> {
            if (!state.active) {
                return listOf(
                    PageTurnCurl3dTriangle(0, 1, 2, PageTurnCurl3dFace.FRONT),
                    PageTurnCurl3dTriangle(1, 3, 2, PageTurnCurl3dFace.FRONT),
                )
            }
            val rowWidth = xSegments + 1
            val triangles = mutableListOf<PageTurnCurl3dTriangle>()
            for (row in 0 until ySegments) {
                for (column in 0 until xSegments) {
                    val topLeft = row * rowWidth + column
                    val topRight = topLeft + 1
                    val bottomLeft = topLeft + rowWidth
                    val bottomRight = bottomLeft + 1
                    triangles += triangle(topLeft, topRight, bottomLeft, xSegments, rowWidth, state)
                    triangles += triangle(topRight, bottomRight, bottomLeft, xSegments, rowWidth, state)
                }
            }
            return triangles
        }

        private fun triangle(
            a: Int,
            b: Int,
            c: Int,
            xSegments: Int,
            rowWidth: Int,
            state: CurlState,
        ): PageTurnCurl3dTriangle {
            val centerX = ((a % rowWidth) + (b % rowWidth) + (c % rowWidth)).toDouble() / 3.0 *
                (state.pageWidth / xSegments)
            val centerY = ((a / rowWidth) + (b / rowWidth) + (c / rowWidth)).toDouble() / 3.0 *
                (state.pageHeight / state.ySegments)
            return PageTurnCurl3dTriangle(a, b, c, faceAtSource(centerX, centerY, state))
        }

        private fun projectPoint(sourceX: Double, sourceY: Double, state: CurlState): PageTurnCurl3dVertex? {
            val source = DPoint(sourceX, sourceY)
            if (!state.active) {
                val point = source.toOffset() ?: return null
                return PageTurnCurl3dVertex(
                    sourcePosition = point,
                    projectedPosition = point,
                    height = 0f,
                    normalXY = Offset.Zero,
                    normalZ = 1f,
                    textureSourcePosition = point,
                    face = PageTurnCurl3dFace.FRONT,
                )
            }
            val u = state.direction
            val e = DPoint(u.y, -u.x)
            val delta = source - state.center
            val localX = delta.dot(u)
            val localY = delta.dot(e)
            val face = faceAtLocal(localX, state)
            val projected: DPoint
            val height: Double
            val normalXY: DPoint
            val normalZ: Double
            when (face) {
                PageTurnCurl3dFace.FRONT -> {
                    projected = source
                    height = 0.0
                    normalXY = DPoint.ZERO
                    normalZ = 1.0
                }
                PageTurnCurl3dFace.BACK -> {
                    projected = state.center - u * (localX + PI * state.radius) + e * localY
                    height = 2.0 * state.radius
                    normalXY = DPoint.ZERO
                    normalZ = -1.0
                }
                PageTurnCurl3dFace.CYLINDER -> {
                    val angle = localX / state.radius
                    val sine = sin(angle)
                    val cosine = cos(angle)
                    projected = state.center + u * (state.radius * sine) + e * localY
                    height = state.radius * (1.0 - cosine)
                    normalXY = u * sine
                    normalZ = cosine
                }
            }
            val sourceOffset = source.toOffset() ?: return null
            val projectedOffset = projected.toOffset() ?: return null
            val textureX = if (face == PageTurnCurl3dFace.BACK) state.pageWidth - sourceX else sourceX
            val textureOffset = DPoint(textureX, sourceY).toOffset() ?: return null
            val normalOffset = normalXY.toOffset() ?: return null
            if (!height.isRepresentable() || !normalZ.isFinite()) return null
            return PageTurnCurl3dVertex(
                sourcePosition = sourceOffset,
                projectedPosition = projectedOffset,
                height = height.toFloat(),
                normalXY = normalOffset,
                normalZ = normalZ.toFloat(),
                textureSourcePosition = textureOffset,
                face = face,
            )
        }

        private fun faceAtLocal(localX: Double, state: CurlState): PageTurnCurl3dFace {
            if (localX >= 0.0) return PageTurnCurl3dFace.FRONT
            if (state.radius == 0.0 || localX <= -PI * state.radius) return PageTurnCurl3dFace.BACK
            return PageTurnCurl3dFace.CYLINDER
        }

        private fun faceAtSource(sourceX: Double, sourceY: Double, state: CurlState): PageTurnCurl3dFace {
            val u = state.direction
            val e = DPoint(u.y, -u.x)
            val delta = DPoint(sourceX, sourceY) - state.center
            return faceAtLocal(delta.dot(u), state)
        }

        private fun DPoint.toOffset(): Offset? {
            if (!isRepresentable()) return null
            return Offset(x.toFloat(), y.toFloat())
        }
    }

}

internal data class PageTurnCurl3dVertex(
    /** 原始页面像素位置，不受折叠投影影响。 */
    val sourcePosition: Offset,
    /** 投影后的 Canvas 页面像素位置。 */
    val projectedPosition: Offset,
    /** 离开页面平面的高度（页面像素）。 */
    val height: Float,
    /** 法线在页面平面内的分量。 */
    val normalXY: Offset,
    /** 法线的 Z 分量；平页为 +1，纸背为 -1。 */
    val normalZ: Float,
    /** 已处理纸背水平镜像的 snapshot 像素坐标。 */
    val textureSourcePosition: Offset,
    val face: PageTurnCurl3dFace,
) {
    /** Canvas 页面像素坐标。 */
    val position: Offset get() = projectedPosition

    /** snapshot 像素坐标；纸背已水平镜像，以保持文字正向。 */
    val texture: Offset get() = textureSourcePosition

    val isBackFace: Boolean get() = face == PageTurnCurl3dFace.BACK
}

internal data class PageTurnCurl3dTriangle(
    val a: Int,
    val b: Int,
    val c: Int,
    val face: PageTurnCurl3dFace,
)

internal enum class PageTurnCurl3dFace { FRONT, CYLINDER, BACK }

private data class CurlState(
    val center: DPoint,
    val radius: Double,
    val direction: DPoint,
    val active: Boolean,
    val pageWidth: Double = 1.0,
    val pageHeight: Double = 1.0,
    val ySegments: Int = 1,
)

private data class DPoint(val x: Double, val y: Double) {
    operator fun plus(other: DPoint) = DPoint(x + other.x, y + other.y)
    operator fun minus(other: DPoint) = DPoint(x - other.x, y - other.y)
    operator fun times(scale: Double) = DPoint(x * scale, y * scale)
    fun dot(other: DPoint) = x * other.x + y * other.y
    fun length() = sqrt(x * x + y * y)
    fun isRepresentable() = x.isFinite() && y.isFinite() &&
        abs(x) <= Float.MAX_VALUE.toDouble() && abs(y) <= Float.MAX_VALUE.toDouble()

    companion object {
        val ZERO = DPoint(0.0, 0.0)
    }
}

private fun Double.isRepresentable() = isFinite() && abs(this) <= Float.MAX_VALUE.toDouble()
