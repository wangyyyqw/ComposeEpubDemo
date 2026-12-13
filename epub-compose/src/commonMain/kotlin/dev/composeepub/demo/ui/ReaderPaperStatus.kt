package dev.composeepub.demo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** 使用整数百分位格式化，跨平台固定两位小数，不受系统小数分隔符影响。 */
fun readerProgressLabel(value: Double?): String? {
    if (!value.isValidReadingPercent()) return null
    val hundredths = (checkNotNull(value) * 10_000).roundToInt()
    return "${hundredths / 100}.${(hundredths % 100).toString().padStart(2, '0')}%"
}

internal fun readerChapterPageLabel(page: Int?, total: Int?): String? =
    page?.takeIf { it > 0 }?.let { "$it/${total?.takeIf { count -> count >= it } ?: "…"}" }

/** 只读会话已完成的真实页数；仍在分页时不把已交付批次冒充总页数。 */
internal fun ReaderSession.paperCornerValue(content: ReaderCornerContent): String? {
    if (currentPage == null) return null
    return when (content) {
        ReaderCornerContent.Progress -> readerProgressLabel(readingPercent)
        ReaderCornerContent.ChapterPage -> readerChapterPageLabel(currentChapterPageNumber, currentChapterPageCount)
        else -> cornerValue(content)
    }
}

@Composable
internal fun ReaderDeviceStatusLine(status: ReaderDeviceStatus, color: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(status.time, color = color, style = MaterialTheme.typography.labelSmall)
        status.batteryPercent?.let { BatteryLevel(it, color) }
        if (status.charging == true) Icon(ReaderMenuIcons.Charging, "正在充电", Modifier.size(10.dp, 13.dp), tint = color)
    }
}

@Composable
private fun BatteryLevel(percent: Int, color: Color) {
    Canvas(Modifier.size(23.dp, 11.dp).semantics { contentDescription = "电量 $percent%" }) {
        val stroke = 1.dp.toPx()
        val bodyWidth = size.width - 2.5.dp.toPx()
        drawRoundRect(color, Offset(stroke / 2, stroke / 2), Size(bodyWidth - stroke, size.height - stroke),
            CornerRadius(1.5.dp.toPx()), style = Stroke(stroke))
        drawRoundRect(color, Offset(bodyWidth + .5.dp.toPx(), size.height * .3f),
            Size(1.5.dp.toPx(), size.height * .4f), CornerRadius(.5.dp.toPx()))
        val inset = 2.5.dp.toPx()
        val fillWidth = (bodyWidth - 2 * inset) * percent.coerceIn(0, 100) / 100f
        if (fillWidth > 0f) drawRect(color, Offset(inset, inset), Size(fillWidth, size.height - 2 * inset))
    }
}

fun Double?.isValidReadingPercent(): Boolean = this != null && isFinite() && this in 0.0..1.0
