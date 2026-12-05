package dev.composeepub.demo.ui

import androidx.compose.runtime.Composable

internal actual val supportsReaderDeviceControls: Boolean = false

@Composable
@Suppress("UNUSED_PARAMETER")
internal actual fun ReaderDeviceControls(
    keepScreenOn: Boolean,
    volumeKeyPaging: Boolean,
    onVolumePage: (direction: Int) -> Unit,
) = Unit
