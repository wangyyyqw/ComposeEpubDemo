package dev.composeepub.demo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.foundation.layout.WindowInsets
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

internal actual val supportsReaderDeviceControls: Boolean = false

@Composable
internal actual fun rememberReaderDeviceStatus(): ReaderDeviceStatus {
    val status by produceState(ReaderDeviceStatus(desktopReaderTime())) {
        while (true) {
            value = ReaderDeviceStatus(desktopReaderTime())
            delay(1_000)
        }
    }
    return status
}

private fun desktopReaderTime(): String = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))

@Composable
internal actual fun readerStableInsets(): WindowInsets = WindowInsets(0, 0, 0, 0)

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
