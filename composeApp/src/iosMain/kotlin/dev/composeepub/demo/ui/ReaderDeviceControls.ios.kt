@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.composeepub.demo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import kotlinx.coroutines.delay
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.UIKit.UIDevice
import platform.UIKit.UIDeviceBatteryState.UIDeviceBatteryStateCharging
import platform.UIKit.UIDeviceBatteryState.UIDeviceBatteryStateFull
import platform.UIKit.UIDeviceBatteryState.UIDeviceBatteryStateUnplugged
import kotlin.math.roundToInt

internal actual val supportsReaderDeviceControls: Boolean = false

@Composable
internal actual fun rememberReaderDeviceStatus(): ReaderDeviceStatus {
    val device = UIDevice.currentDevice
    val formatter = remember { NSDateFormatter().apply { dateFormat = "HH:mm" } }
    DisposableEffect(device) {
        val previous = device.batteryMonitoringEnabled
        device.batteryMonitoringEnabled = true
        onDispose { device.batteryMonitoringEnabled = previous }
    }
    val status by produceState(ReaderDeviceStatus(formatter.stringFromDate(NSDate())), device, formatter) {
        while (true) {
            val level = device.batteryLevel.takeIf { it.isFinite() && it in 0f..1f }
            value = ReaderDeviceStatus(formatter.stringFromDate(NSDate()), level?.let { (it * 100).roundToInt() },
                when (device.batteryState) {
                    UIDeviceBatteryStateCharging, UIDeviceBatteryStateFull -> true
                    UIDeviceBatteryStateUnplugged -> false
                    else -> null
                })
            delay(1_000)
        }
    }
    return status
}

@Composable
internal actual fun readerStableInsets(): WindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)

/** iOS 栏由宿主 UIViewController 管理，保留原状态，不调用过时的全局隐藏接口。 */
@Composable
@Suppress("UNUSED_PARAMETER")
internal actual fun ReaderSystemBars(menuVisible: Boolean, darkIcons: Boolean) = Unit

@Composable
@Suppress("UNUSED_PARAMETER")
internal actual fun ReaderDeviceControls(
    keepScreenOn: Boolean,
    volumeKeyPaging: Boolean,
    onVolumePage: (direction: Int) -> Unit,
) = Unit
