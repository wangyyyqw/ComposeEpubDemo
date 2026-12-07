package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.VertexMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas

/** Android 29 以下不支持硬件 Canvas 网格绘制，需沿用安全回退。 */
internal expect fun pageTurnMeshAvailable(): Boolean

/** 把页面快照按投影网格的原像素 UV 绘制；未提供纹理时绘制顶点色纸背。 */
internal fun DrawScope.drawCurl3dMesh(
    positions: List<Offset>,
    textureCoordinates: List<Offset>,
    colors: List<Color>,
    indices: List<Int>,
    texture: ImageBitmap? = null,
) {
    if (indices.isEmpty()) return
    require(indices.size % 3 == 0)
    require(positions.size == colors.size)
    require(textureCoordinates.size == positions.size)

    val vertices = Vertices(
        vertexMode = VertexMode.Triangles,
        positions = positions,
        textureCoordinates = textureCoordinates,
        colors = colors,
        indices = indices,
    )
    drawIntoCanvas { canvas ->
        val paint = Paint().apply {
            color = Color.White
            filterQuality = FilterQuality.Medium
            shader = texture?.let { ImageShader(it, TileMode.Clamp, TileMode.Clamp) }
        }
        canvas.drawVertices(vertices, BlendMode.SrcOver, paint)
        paint.shader = null
    }
}
