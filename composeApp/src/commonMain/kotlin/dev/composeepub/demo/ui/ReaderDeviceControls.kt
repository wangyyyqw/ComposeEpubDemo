package dev.composeepub.demo.ui

import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.WindowInsets
import kotlin.math.roundToInt

/** 未知电量和充电状态保留 null；桌面只提供真实系统时间。 */
internal data class ReaderDeviceStatus(val time: String, val batteryPercent: Int? = null, val charging: Boolean? = null)

internal fun readerBatteryPercent(level: Int, scale: Int): Int? =
    if (scale > 0 && level in 0..scale) (level.toDouble() / scale * 100).roundToInt() else null

@Composable
internal expect fun rememberReaderDeviceStatus(): ReaderDeviceStatus

/** 使用不随菜单显隐变化的安全区，防止系统栏触发正文重新分页。 */
@Composable
internal expect fun readerStableInsets(): WindowInsets

/** 只在阅读组合的生命周期内控制系统栏，离开后恢复先前状态。 */
@Composable
internal expect fun ReaderSystemBars(menuVisible: Boolean, darkIcons: Boolean)

/** 跨平台保留同一偏好模型；设备能力只由对应平台实现公开。 */
internal expect val supportsReaderDeviceControls: Boolean

@Composable
internal expect fun ReaderDeviceControls(
    keepScreenOn: Boolean,
    volumeKeyPaging: Boolean,
    onVolumePage: (direction: Int) -> Unit,
)
