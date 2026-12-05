package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** 阅读菜单的细线图标；使用原生矢量路径，不依赖字体字形或额外图标包。 */
internal object ReaderMenuIcons {
    val Back = lineIcon("返回") {
        moveTo(20f, 12f); lineTo(4f, 12f); moveTo(11f, 5f); lineTo(4f, 12f); lineTo(11f, 19f)
    }
    val Moon = lineIcon("夜间") {
        moveTo(20.7f, 14.2f)
        curveTo(15f, 16.1f, 8f, 10f, 10.1f, 3.2f)
        curveTo(3.8f, 4.3f, 1.7f, 11f, 4.8f, 16.5f)
        curveTo(8.6f, 22.9f, 17.5f, 22.3f, 20.7f, 14.2f); close()
    }
    val Sun = lineIcon("日间") {
        moveTo(16f, 12f); arcTo(4f, 4f, 0f, true, true, 8f, 12f); arcTo(4f, 4f, 0f, true, true, 16f, 12f)
        moveTo(12f, 2f); lineTo(12f, 4f); moveTo(12f, 20f); lineTo(12f, 22f)
        moveTo(2f, 12f); lineTo(4f, 12f); moveTo(20f, 12f); lineTo(22f, 12f)
        moveTo(5f, 5f); lineTo(6.5f, 6.5f); moveTo(17.5f, 17.5f); lineTo(19f, 19f)
        moveTo(5f, 19f); lineTo(6.5f, 17.5f); moveTo(17.5f, 6.5f); lineTo(19f, 5f)
    }
    val Bookmark = lineIcon("书签") {
        moveTo(6f, 3f); lineTo(18f, 3f); lineTo(18f, 21f); lineTo(12f, 17f); lineTo(6f, 21f); close()
        moveTo(9f, 9f); lineTo(15f, 9f); moveTo(12f, 6f); lineTo(12f, 12f)
    }
    val BookmarkAdded = lineIcon("已加书签") {
        moveTo(6f, 3f); lineTo(18f, 3f); lineTo(18f, 21f); lineTo(12f, 17f); lineTo(6f, 21f); close()
        moveTo(9f, 9f); lineTo(11f, 11f); lineTo(15f, 7f)
    }
    val Search = lineIcon("搜索") {
        moveTo(17f, 10f); arcTo(7f, 7f, 0f, true, true, 3f, 10f); arcTo(7f, 7f, 0f, true, true, 17f, 10f)
        moveTo(15f, 15f); lineTo(21f, 21f)
    }
    val PreviousChapter = lineIcon("上一章") {
        moveTo(5f, 5f); lineTo(5f, 19f); moveTo(19f, 5f); lineTo(8f, 12f); lineTo(19f, 19f); close()
    }
    val NextChapter = lineIcon("下一章") {
        moveTo(19f, 5f); lineTo(19f, 19f); moveTo(5f, 5f); lineTo(16f, 12f); lineTo(5f, 19f); close()
    }
    val Contents = lineIcon("目录") {
        for (y in listOf(6f, 12f, 18f)) {
            moveTo(3f, y); lineTo(3.1f, y); moveTo(7f, y); lineTo(21f, y)
        }
    }
    val Theme = lineIcon("主题") {
        moveTo(21f, 12f)
        curveTo(21f, 5f, 15f, 2f, 10f, 3f); curveTo(3f, 4f, 1f, 11f, 4f, 17f)
        curveTo(6f, 21f, 13f, 23f, 14f, 19f); curveTo(15f, 16f, 12f, 16f, 15f, 14f)
        curveTo(17f, 13f, 21f, 17f, 21f, 12f); close()
        moveTo(7f, 9f); lineTo(7.1f, 9f); moveTo(11f, 6f); lineTo(11.1f, 6f)
        moveTo(16f, 8f); lineTo(16.1f, 8f); moveTo(6f, 14f); lineTo(6.1f, 14f)
    }
    val Typography = lineIcon("排版") {
        moveTo(4f, 5f); lineTo(20f, 5f); moveTo(12f, 5f); lineTo(12f, 20f)
        moveTo(8f, 20f); lineTo(16f, 20f)
    }
    val Settings = lineIcon("设置") {
        moveTo(9f, 3f); lineTo(15f, 3f); lineTo(15.8f, 5.5f); lineTo(18.4f, 5f)
        lineTo(21.4f, 10f); lineTo(19.5f, 12f); lineTo(21.4f, 14f); lineTo(18.4f, 19f)
        lineTo(15.8f, 18.5f); lineTo(15f, 21f); lineTo(9f, 21f); lineTo(8.2f, 18.5f)
        lineTo(5.6f, 19f); lineTo(2.6f, 14f); lineTo(4.5f, 12f); lineTo(2.6f, 10f)
        lineTo(5.6f, 5f); lineTo(8.2f, 5.5f); close()
        moveTo(15.5f, 12f); arcTo(3.5f, 3.5f, 0f, true, true, 8.5f, 12f)
        arcTo(3.5f, 3.5f, 0f, true, true, 15.5f, 12f)
    }
    val Charging = lineIcon("充电") {
        moveTo(13f, 2f); lineTo(5f, 13f); lineTo(11f, 13f); lineTo(10f, 22f)
        lineTo(19f, 10f); lineTo(13f, 10f); close()
    }
}

private fun lineIcon(name: String, draw: PathBuilder.() -> Unit): ImageVector = ImageVector.Builder(
    name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    path(fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round, pathBuilder = draw)
}.build()
